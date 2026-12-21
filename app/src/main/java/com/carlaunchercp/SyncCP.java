package com.carlaunchercp;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Sincronizzazione delle impostazioni condivise fra CarLauncherCP e
 * CarPlayer: "Disattiva chiamate (solo musica Bluetooth)" e "Audio
 * telefono nelle casse". Stesso protocollo nelle due app.
 *
 * Come funziona:
 * - Ogni app espone un ContentProvider (autorita' "&lt;package&gt;.sync") che
 *   accetta letture e scritture SOLO dal package dell'app gemella (verifica
 *   dell'UID chiamante: un'altra app non puo' fingere di essere la gemella).
 *   Niente permesso signature: le due app possono avere chiavi di firma
 *   diverse, e un permesso signature definito da entrambe smetterebbe di
 *   funzionare in quel caso.
 * - Quando l'utente cambia un interruttore qui, il nuovo valore (con
 *   timestamp) viene salvato e inviato subito alla gemella con call("set"):
 *   la gemella lo salva e ne applica l'effetto vero.
 * - All'avvio e all'apertura delle impostazioni si rilegge lo stato della
 *   gemella (riconciliazione): se un invio e' andato perso perche' l'altra
 *   app era chiusa/sospesa dall'autoradio, vince comunque il cambiamento
 *   piu' recente (last-write-wins per singola impostazione, niente
 *   rimbalzi: applicare un valore ricevuto non lo reinvia).
 * - Se la gemella non e' installata, o e' una versione vecchia senza
 *   questo protocollo, tutto resta locale come prima: nessun errore,
 *   nessuna attesa. La riga in impostazioni dice in che stato siamo.
 * - Prima sincronizzazione (valori salvati dalle versioni vecchie, senza
 *   timestamp): se le due app sono in disaccordo vince il valore diverso
 *   da quello di serie, perche' e' quello che qualcuno ha scelto apposta.
 *
 * Non sincronizzabile: il permesso di sistema "Visualizza sopra altre app"
 * per l'overlay del vocale. Android lo concede app per app: va concesso
 * una volta in ciascuna, come gia' spiegato nelle impostazioni.
 */
public final class SyncCP {

    public static final String KEY_HFP = "hfpOff";
    public static final String KEY_AUDIO = "audioTelefono";

    private static final String TWIN_PACKAGE = "com.carplayer.app";
    private static final String TWIN_AUTHORITY = "com.carplayer.app.sync";

    // Stato per la riga diagnostica in impostazioni.
    public static final int STATO_SCONOSCIUTO = 0;
    public static final int STATO_SINCRONIZZATO = 1;
    public static final int STATO_GEMELLA_VECCHIA = 2;
    public static final int STATO_GEMELLA_ASSENTE = 3;

    private static volatile int stato = STATO_SCONOSCIUTO;

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Runnable> LISTENERS =
            new CopyOnWriteArrayList<>();
    private static final AtomicBoolean RECONCILING = new AtomicBoolean(false);
    private static volatile long lastReconcileAt = 0L;

    private SyncCP() {
    }

    /** Avvisato (sul thread principale) quando stato o valori cambiano. */
    public static void addListener(Runnable listener) {
        if (!LISTENERS.contains(listener)) LISTENERS.add(listener);
    }

    public static void removeListener(Runnable listener) {
        LISTENERS.remove(listener);
    }

    private static void notifyListeners() {
        UI.post(() -> {
            for (Runnable listener : LISTENERS) {
                try {
                    listener.run();
                } catch (Exception ignored) {
                }
            }
        });
    }

    public static boolean twinInstalled(Context context) {
        try {
            context.getPackageManager().getPackageInfo(TWIN_PACKAGE, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Riga discreta in impostazioni > Telefono Bluetooth. */
    public static String statusText(Context context) {
        if (!twinInstalled(context)) {
            return context.getString(R.string.bt_sync_absent);
        }
        switch (stato) {
            case STATO_SINCRONIZZATO:
                return context.getString(R.string.bt_sync_synced);
            case STATO_GEMELLA_VECCHIA:
                return context.getString(R.string.bt_sync_old);
            default:
                return context.getString(R.string.bt_sync_checking);
        }
    }

    // ------------------------------------------------------------ valori locali

    /**
     * Dove vive ciascuna impostazione in questa app: file preferenze e
     * chiave del valore. Il timestamp sta nello stesso file.
     */
    private static String prefsFile(String key) {
        return KEY_HFP.equals(key) ? "vocali" : "bt_audio";
    }

    private static String valueKey(String key) {
        return KEY_HFP.equals(key) ? "hfp_off_persistent" : "bt_audio_speakers";
    }

    private static boolean defaultValue(String key) {
        return KEY_AUDIO.equals(key);
    }

    private static String tsKey(String key) {
        return "sync_ts_" + key;
    }

    /** Valore locale. */
    public static boolean localValue(Context context, String key) {
        SharedPreferences prefs = context.getSharedPreferences(
                prefsFile(key), Context.MODE_PRIVATE);
        try {
            return prefs.getBoolean(valueKey(key), defaultValue(key));
        } catch (Exception e) {
            return defaultValue(key);
        }
    }

    /** Timestamp locale (0 = salvato prima della sincronizzazione). */
    public static long localTs(Context context, String key) {
        SharedPreferences prefs = context.getSharedPreferences(
                prefsFile(key), Context.MODE_PRIVATE);
        try {
            return prefs.getLong(tsKey(key), 0L);
        } catch (Exception e) {
            return 0L;
        }
    }

    /** Salva valore + timestamp insieme, in modo sincrono. */
    private static void stampLocal(Context context, String key, boolean value, long ts) {
        context.getSharedPreferences(prefsFile(key), Context.MODE_PRIVATE)
                .edit()
                .putBoolean(valueKey(key), value)
                .putLong(tsKey(key), ts)
                .commit();
    }

    /**
     * L'utente ha cambiato l'interruttore in QUESTA app e il cambiamento e'
     * stato confermato: salva valore + timestamp e lo invia alla gemella.
     * Da chiamare solo per cambiamenti veri dell'utente, non per
     * riapplicazioni automatiche dello stesso valore.
     */
    public static void recordLocalChange(Context context, String key, boolean value) {
        long ts = Math.max(System.currentTimeMillis(), localTs(context, key) + 1);
        stampLocal(context, key, value, ts);
        final Context appContext = context.getApplicationContext();
        new Thread(() -> {
            boolean ok = push(appContext, key, value, ts);
            stato = ok ? STATO_SINCRONIZZATO
                    : twinInstalled(appContext)
                            ? STATO_GEMELLA_VECCHIA : STATO_GEMELLA_ASSENTE;
            notifyListeners();
        }).start();
    }

    /**
     * Valore arrivato dalla gemella (o vinto in riconciliazione): lo salva
     * e ne applica l'effetto vero. Non lo reinvia: niente loop.
     */
    public static void applyRemote(Context context, String key, boolean value, long ts) {
        stampLocal(context, key, value, ts);
        if (KEY_AUDIO.equals(key)) {
            BtAudio.get(context).applySynced(value);
        } else {
            Vocali.get(context).applySynced(value);
        }
        notifyListeners();
    }

    // ------------------------------------------------------------ comunicazione

    /** Invio sincrono alla gemella. False se assente/vecchia/bloccata. */
    private static boolean push(Context context, String key, boolean value, long ts) {
        if (!twinInstalled(context)) return false;
        try {
            Bundle extras = new Bundle();
            extras.putBoolean("value", value);
            extras.putLong("ts", ts);
            return context.getContentResolver().call(
                    Uri.parse("content://" + TWIN_AUTHORITY), "set", key, extras) != null;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Riconciliazione: rilegge i valori della gemella e allinea le due app
     * sul cambiamento piu' recente. All'avvio e all'apertura delle
     * impostazioni; gira in background e non blocca mai la schermata.
     */
    public static void reconcileAsync(Context context) {
        reconcileAsync(context, false);
    }

    public static void reconcileAsync(Context context, boolean force) {
        final Context appContext = context.getApplicationContext();
        // Non svegliare il processo della gemella a ogni ritorno in primo
        // piano: al massimo una volta al minuto, salvo apertura impostazioni.
        long now = System.currentTimeMillis();
        if (!force && now - lastReconcileAt < 60_000L) return;
        if (!RECONCILING.compareAndSet(false, true)) return;
        lastReconcileAt = now;
        new Thread(() -> {
            try {
                reconcile(appContext);
            } catch (Exception ignored) {
                // Mai far cadere l'app per la sincronizzazione.
            } finally {
                RECONCILING.set(false);
                notifyListeners();
            }
        }).start();
    }

    private static void reconcile(Context context) {
        if (!twinInstalled(context)) {
            stato = STATO_GEMELLA_ASSENTE;
            return;
        }
        Cursor cursor;
        try {
            cursor = context.getContentResolver().query(
                    Uri.parse("content://" + TWIN_AUTHORITY + "/settings"),
                    null, null, null, null);
        } catch (Exception e) {
            cursor = null;
        }
        if (cursor == null) {
            stato = STATO_GEMELLA_VECCHIA;
            return;
        }
        boolean answered = false;
        try {
            int kIdx = cursor.getColumnIndex("key");
            int vIdx = cursor.getColumnIndex("value");
            int tIdx = cursor.getColumnIndex("ts");
            if (kIdx < 0 || vIdx < 0 || tIdx < 0) {
                stato = STATO_GEMELLA_VECCHIA;
                return;
            }
            while (cursor.moveToNext()) {
                String key = cursor.getString(kIdx);
                if (!KEY_HFP.equals(key) && !KEY_AUDIO.equals(key)) continue;
                boolean twinValue = cursor.getInt(vIdx) != 0;
                long twinTs = cursor.getLong(tIdx);
                if (!validTs(twinTs)) continue;
                answered = true;
                boolean localVal = localValue(context, key);
                long localTs = localTs(context, key);
                if (twinTs > localTs) {
                    applyRemote(context, key, twinValue, twinTs);
                } else if (localTs > twinTs) {
                    push(context, key, localVal, localTs);
                } else if (localVal != twinValue && localTs == 0L) {
                    // Prima sincronizzazione, valori vecchi in disaccordo:
                    // vince quello diverso dal valore di serie, timbrato
                    // in entrambe le app.
                    boolean winner = !defaultValue(key);
                    long ts = System.currentTimeMillis();
                    if (localVal != winner) {
                        applyRemote(context, key, winner, ts);
                    } else {
                        stampLocal(context, key, winner, ts);
                    }
                    push(context, key, winner, ts);
                }
                // Stesso timestamp ma valori diversi (es. permesso negato
                // in una app): si tiene il valore locale finche' l'utente
                // non tocca un interruttore.
            }
        } finally {
            cursor.close();
        }
        stato = answered ? STATO_SINCRONIZZATO : STATO_GEMELLA_VECCHIA;
    }

    /** Timestamp sensato: non negativo e non da un futuro lontano. */
    public static boolean validTs(long ts) {
        return ts >= 0L && ts <= System.currentTimeMillis() + 24L * 60 * 60 * 1000;
    }

    /** Solo l'app gemella (o noi stessi) puo' leggere/scrivere i valori. */
    public static boolean callerAllowed(Context context) {
        int uid = Binder.getCallingUid();
        if (uid == Process.myUid()) return true;
        String[] packages;
        try {
            packages = context.getPackageManager().getPackagesForUid(uid);
        } catch (Exception e) {
            return false;
        }
        if (packages == null) return false;
        for (String pkg : packages) {
            if (TWIN_PACKAGE.equals(pkg)) return true;
        }
        return false;
    }
}
