package com.carlaunchercp;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Tasto VOCALI: scollega temporaneamente solo il profilo vivavoce (HFP) verso il
 * telefono collegato, lasciando attivo l'audio media (A2DP). Cosi' i vocali
 * WhatsApp usano microfono e altoparlante del telefono invece del vivavoce
 * mono dell'autoradio, che dalle impostazioni non permette di disattivare HFP.
 *
 * <p>L'autoradio e' il lato ricevente: il profilo giusto e' HEADSET_CLIENT
 * (BluetoothHfpClient), con ripiego su HEADSET se il firmware espone solo quello.
 * Costanti e metodi nascosti (setConnectionPolicy/connect/disconnect) sono
 * raggiunti via reflection, leggendo i valori reali dai campi di
 * BluetoothProfile invece di indovinarli. La sola disconnect non basta: senza
 * policy FORBIDDEN il sistema ricollega subito il vivavoce.</p>
 *
 * <p>Il successo viene dichiarato solo dopo una verifica reale dello stato del
 * profilo (1,8 s dopo il tentativo). Se il firmware blocca le API nascoste,
 * l'utente vede una diagnostica in italiano con dispositivo, stato prima/dopo
 * ed errore, senza crash e senza finti successi.</p>
 *
 * <p>Componente autonomo e identico nelle due app CP (launcher e player):
 * nessuna dipendenza da classi dell'app ospite, testi in italiano nel codice,
 * preferenze proprie. L'app ospite deve solo: mostrare un tasto grande con
 * {@link #buttonLabel()}, chiamare {@link #tap(Activity)} al tocco,
 * {@link #showDetails(Activity)} alla pressione lunga, inoltrare
 * onRequestPermissionsResult, e chiamare checkPendingOnStart/onAppResume/
 * onAppDestroy nei momenti omonimi. Nel manifest servono BLUETOOTH_CONNECT
 * (runtime da Android 12), BLUETOOTH/BLUETOOTH_ADMIN con maxSdkVersion 30 e
 * SYSTEM_ALERT_WINDOW per il pannello sopra le altre app (facoltativo: senza,
 * stato e ripristino restano gestibili in-app).</p>
 */
public final class Vocali {

    /** Avvisato a ogni cambio di stato e ogni secondo mentre i vocali sono attivi. */
    public interface Listener {
        void onVocaliStateChanged();
    }

    private enum State { VIVAVOCE, LAVORO, VOCALI }

    /** Richiesta permesso Bluetooth: l'app ospite inoltra il risultato a questa classe. */
    static final int REQUEST_BLUETOOTH = 771;

    private static final String PERM_BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT";
    private static final long AUTO_RESTORE_MS = 5L * 60L * 1000L;
    private static final long VERIFY_DELAY_MS = 1800L;
    private static final long PROXY_TIMEOUT_MS = 4000L;

    private static final String PREFS_FILE = "vocali";
    private static final String K_ACTIVE = "vocali_active";
    private static final String K_DEADLINE = "vocali_deadline";
    private static final String K_ADDRESS = "vocali_device_address";
    private static final String K_NAME = "vocali_device_name";
    private static final String K_OVERLAY_ASKED = "vocali_overlay_asked";

    // Alto contrasto coerente col restyling delle app CP: pannello scuro,
    // bordo e tasto verdi ben visibili di giorno, nessun effetto pesante.
    private static final int PANEL_FILL = 0xF211151D;
    private static final int PANEL_STROKE = 0xFF2ECC71;
    private static final int TEXT_PRIMARY = 0xFFF7FAFF;
    private static final int TEXT_SECONDARY = 0xFFD9E0EC;
    private static final int KEY_FILL = 0xFF1DB954;
    private static final int KEY_TEXT = 0xFF06130B;

    private static Vocali instance;

    private final Context appContext;
    private final SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private Listener listener;
    private WeakReference<Activity> activityRef = new WeakReference<>(null);
    private State state = State.VIVAVOCE;
    private boolean restoring;
    private String deviceAddress;
    private String deviceName;
    private long deadlineMs;
    private String lastDiagnostic;
    private boolean pendingPermissionRestore;
    private boolean pendingPermissionAction;

    // Proxy dei profili Bluetooth, ottenuti una volta e riusati per verifica e ripristino.
    private Object hfpProxy;
    private String hfpProxyName;
    private Object a2dpProxy;
    private String a2dpProxyName;

    private View overlayView;
    private TextView overlayStatus;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (state != State.VOCALI) return;
            if (deadlineMs > 0 && System.currentTimeMillis() >= deadlineMs) {
                restoreInternal(activity(), true);
                return;
            }
            updateOverlayText();
            notifyListener();
            handler.postDelayed(this, 1000L);
        }
    };

    private Vocali(Context context) {
        appContext = context.getApplicationContext();
        prefs = appContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
    }

    public static synchronized Vocali get(Context context) {
        if (instance == null) instance = new Vocali(context);
        return instance;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** True quando il vivavoce risulta scollegato e i vocali usano il telefono. */
    public boolean isVocaliActive() {
        return state == State.VOCALI;
    }

    public boolean isWorking() {
        return state == State.LAVORO;
    }

    /** Testo del tasto grande in-app, aggiornato a ogni cambio di stato. */
    public String buttonLabel() {
        switch (state) {
            case LAVORO:
                return restoring ? "RIPRISTINO…" : "VOCALI…";
            case VOCALI:
                return deadlineMs > 0
                        ? "VOCALI ATTIVI " + remainingText()
                        : "VOCALI ATTIVI";
            default:
                return "VOCALI";
        }
    }

    /** Stato in parole chiare, per pannello e diagnostica. */
    public String statusText() {
        switch (state) {
            case LAVORO:
                return restoring ? "Riattivazione vivavoce in corso…"
                        : "Scollegamento vivavoce in corso…";
            case VOCALI:
                return "Vocali attivi: microfono telefono";
            default:
                return "Vivavoce attivo";
        }
    }

    // ------------------------------------------------------------------ ciclo di vita app ospite

    /**
     * All'avvio dell'app: se un ripristino era rimasto pendente (app chiusa o
     * autoradio spenta coi vocali attivi) lo completa o riprogramma la scadenza.
     */
    public void checkPendingOnStart(Activity activity) {
        remember(activity);
        if (state == State.LAVORO) return;
        if (!prefs.getBoolean(K_ACTIVE, false)) return;
        deviceAddress = prefs.getString(K_ADDRESS, null);
        deviceName = prefs.getString(K_NAME, null);
        deadlineMs = prefs.getLong(K_DEADLINE, 0L);
        state = State.VOCALI;
        notifyListener();
        if (deadlineMs > 0 && System.currentTimeMillis() >= deadlineMs) {
            restoreInternal(activity, true);
        } else {
            startTick();
            showOverlayIfAllowed();
        }
    }

    /** A ogni ritorno in primo piano: scadenza passata in sospensione, pannello, tasto. */
    public void onAppResume(Activity activity) {
        remember(activity);
        if (state != State.VOCALI) {
            notifyListener();
            return;
        }
        if (deadlineMs > 0 && System.currentTimeMillis() >= deadlineMs) {
            restoreInternal(activity, true);
        } else {
            startTick();
            showOverlayIfAllowed();
            notifyListener();
        }
    }

    /** Chiusura vera dell'app (non ricreazione): prova a riattivare il vivavoce. */
    public void onAppDestroy(Activity activity) {
        if (activity != null && activity.isFinishing() && state == State.VOCALI) {
            restoreInternal(null, true);
        }
    }

    // ------------------------------------------------------------------ azioni utente

    /** Tocco sul tasto VOCALI: attiva i vocali oppure riattiva il vivavoce. */
    public void tap(Activity activity) {
        remember(activity);
        if (state == State.LAVORO) {
            toast("Operazione in corso, attendi qualche secondo.");
            return;
        }
        boolean restore = state == State.VOCALI;
        if (!hasBluetoothPermission()) {
            pendingPermissionAction = true;
            pendingPermissionRestore = restore;
            try {
                activity.requestPermissions(
                        new String[]{PERM_BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH);
            } catch (Exception e) {
                pendingPermissionAction = false;
                showDiagnostic(activity, "Permesso Bluetooth",
                        "Non riesco a chiedere il permesso Bluetooth.\nErrore: "
                                + describe(e));
            }
            return;
        }
        if (restore) {
            restoreInternal(activity, false);
        } else {
            disconnectInternal(activity);
        }
    }

    /** L'app ospite inoltra qui onRequestPermissionsResult. True se era nostra. */
    public boolean onRequestPermissionsResult(int requestCode, int[] grantResults) {
        if (requestCode != REQUEST_BLUETOOTH) return false;
        boolean granted = grantResults != null && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        Activity activity = activity();
        if (!granted) {
            pendingPermissionAction = false;
            showDiagnostic(activity, "Permesso Bluetooth negato",
                    "Senza il permesso Bluetooth l'app non può scollegare né "
                            + "riattivare il vivavoce.\n\nConcedilo da Impostazioni > "
                            + "App > questa app > Autorizzazioni, poi riprova.");
            return true;
        }
        if (pendingPermissionAction) {
            pendingPermissionAction = false;
            if (pendingPermissionRestore) {
                restoreInternal(activity, false);
            } else {
                disconnectInternal(activity);
            }
        }
        return true;
    }

    /** Pressione lunga sul tasto: stato dettagliato, ultima diagnostica, permesso pannello. */
    public void showDetails(Activity activity) {
        remember(activity);
        StringBuilder text = new StringBuilder();
        text.append(statusText());
        if (deviceName != null) text.append("\nTelefono: ").append(deviceName);
        if (state == State.VOCALI && deadlineMs > 0) {
            text.append("\nRipristino automatico tra ").append(remainingText());
        }
        text.append("\nPannello sopra le altre app: ")
                .append(canDrawOverlay() ? "consentito" : "non consentito");
        if (lastDiagnostic != null) {
            text.append("\n\nUltima diagnostica:\n").append(lastDiagnostic);
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle("Vocali e vivavoce")
                .setMessage(text.toString())
                .setPositiveButton("Chiudi", null);
        if (!canDrawOverlay()) {
            builder.setNeutralButton("Consenti pannello",
                    (dialog, which) -> openOverlaySettings(activity));
        }
        if (state == State.VOCALI) {
            builder.setNegativeButton("Riattiva vivavoce",
                    (dialog, which) -> tap(activity));
        }
        builder.show();
    }

    // ------------------------------------------------------------------ scollegamento HFP

    private void disconnectInternal(Activity activity) {
        remember(activity);
        BluetoothAdapter adapter = adapter();
        if (adapter == null || !safeIsEnabled(adapter)) {
            showDiagnostic(activity, "Bluetooth non disponibile",
                    "Il Bluetooth dell'autoradio è spento o assente: collega prima "
                            + "il telefono, poi tocca VOCALI.");
            return;
        }
        state = State.LAVORO;
        restoring = false;
        notifyListener();
        acquireHfpProxy(adapter, new ProxyCallback() {
            @Override
            public void onProxy(Object proxy, String proxyName, String error) {
                if (proxy == null) {
                    failDisconnect(activity, null, -1, -1,
                            "Profilo vivavoce non disponibile.\n" + error);
                    return;
                }
                Attempt connected = call(proxy, "getConnectedDevices");
                if (!connected.ok) {
                    failDisconnect(activity, null, -1, -1,
                            "Non riesco a leggere i dispositivi vivavoce collegati ("
                                    + proxyName + ").\nErrore: " + connected.error);
                    return;
                }
                List<BluetoothDevice> devices = deviceList(connected.value);
                if (!devices.isEmpty()) {
                    disconnectDevice(activity, adapter, proxy, proxyName, devices.get(0));
                } else {
                    // Nessun vivavoce collegato: se l'audio media e' collegato, i
                    // vocali sono gia' attivi (es. scollegati dall'altra app CP).
                    checkAlreadyDisconnected(activity, adapter, proxy, proxyName);
                }
            }
        });
    }

    private void disconnectDevice(Activity activity, BluetoothAdapter adapter, Object proxy,
                                  String proxyName, BluetoothDevice device) {
        int before = connectionState(proxy, device);
        StringBuilder log = new StringBuilder();
        Attempt policy = call(proxy, "setConnectionPolicy", device,
                profileConstant("CONNECTION_POLICY_FORBIDDEN", 101));
        log.append("Policy FORBIDDEN: ").append(policy.describe());
        Attempt disconnect = call(proxy, "disconnect", device);
        log.append("\nDisconnect: ").append(disconnect.describe());
        handler.postDelayed(() -> {
            int after = connectionState(proxy, device);
            if (after == profileConstant("STATE_DISCONNECTED", 0)) {
                activateVocali(activity, device, false);
            } else {
                // Non lasciare la policy vietata se il vivavoce e' rimasto attivo:
                // altrimenti non si ricollegherebbe piu' da solo.
                call(proxy, "setConnectionPolicy", device,
                        profileConstant("CONNECTION_POLICY_ALLOWED", 100));
                failDisconnect(activity, device, before, after,
                        "Il sistema non ha scollegato il vivavoce (" + proxyName + ").\n"
                                + log
                                + "\n\nProbabile blocco delle API nascoste da parte del "
                                + "firmware: serve un permesso di sistema che un'app "
                                + "normale non ha. L'audio media non è stato toccato.");
            }
        }, VERIFY_DELAY_MS);
    }

    private void checkAlreadyDisconnected(Activity activity, BluetoothAdapter adapter,
                                          Object hfpProxy, String hfpProxyName) {
        acquireA2dpProxy(adapter, new ProxyCallback() {
            @Override
            public void onProxy(Object proxy, String proxyName, String error) {
                BluetoothDevice phone = null;
                if (proxy != null) {
                    Attempt connected = call(proxy, "getConnectedDevices");
                    if (connected.ok) {
                        List<BluetoothDevice> devices = deviceList(connected.value);
                        if (!devices.isEmpty()) phone = devices.get(0);
                    }
                }
                if (phone != null) {
                    // Vivavoce gia' scollegato ma audio media collegato: stato
                    // vocali attivo, con riattivazione offerta, niente errore.
                    activateVocali(activity, phone, true);
                } else {
                    failDisconnect(activity, null, -1, -1,
                            "Nessun telefono collegato: né in vivavoce (" + hfpProxyName
                                    + ") né in audio media (A2DP).\n"
                                    + "Controlla che il telefono sia collegato "
                                    + "all'autoradio, poi riprova.");
                }
            }
        });
    }

    private void activateVocali(Activity activity, BluetoothDevice device, boolean alreadyOff) {
        deviceAddress = safeAddress(device);
        deviceName = safeName(device);
        deadlineMs = System.currentTimeMillis() + AUTO_RESTORE_MS;
        state = State.VOCALI;
        restoring = false;
        prefs.edit()
                .putBoolean(K_ACTIVE, true)
                .putLong(K_DEADLINE, deadlineMs)
                .putString(K_ADDRESS, deviceAddress)
                .putString(K_NAME, deviceName)
                .commit();
        lastDiagnostic = null;
        startTick();
        notifyListener();
        toast(alreadyOff
                ? "Vocali già attivi: vivavoce già scollegato, audio media collegato."
                : "Vocali attivi: microfono telefono. Vivavoce riattivato tra 5 minuti.");
        if (!showOverlayIfAllowed()) {
            askOverlayPermission(activity);
        }
    }

    private void failDisconnect(Activity activity, BluetoothDevice device,
                                int before, int after, String detail) {
        state = State.VIVAVOCE;
        restoring = false;
        notifyListener();
        StringBuilder text = new StringBuilder();
        if (device != null) text.append("Telefono: ").append(safeName(device)).append('\n');
        if (before >= 0) {
            text.append("Stato vivavoce prima: ").append(stateName(before)).append('\n');
        }
        if (after >= 0) {
            text.append("Stato vivavoce dopo: ").append(stateName(after)).append('\n');
        }
        text.append(detail);
        lastDiagnostic = text.toString();
        showDiagnostic(activity, "Vocali non attivati", lastDiagnostic);
    }

    // ------------------------------------------------------------------ ripristino HFP

    private void restoreInternal(Activity activity, boolean automatic) {
        remember(activity);
        if (state == State.LAVORO) return;
        BluetoothAdapter adapter = adapter();
        if (adapter == null || !safeIsEnabled(adapter)) {
            lastDiagnostic = "Ripristino vivavoce rimandato: Bluetooth spento o assente. "
                    + "Riproverò alla prossima apertura dell'app.";
            toast("Vivavoce non riattivato: Bluetooth spento.");
            deadlineMs = 0L;
            prefs.edit().putLong(K_DEADLINE, 0L).commit();
            notifyListener();
            return;
        }
        state = State.LAVORO;
        restoring = true;
        handler.removeCallbacks(tick);
        notifyListener();
        acquireHfpProxy(adapter, new ProxyCallback() {
            @Override
            public void onProxy(Object proxy, String proxyName, String error) {
                if (proxy == null) {
                    failRestore(activity, null, -1, -1,
                            "Profilo vivavoce non disponibile.\n" + error);
                    return;
                }
                BluetoothDevice device = restoreTarget(adapter, proxy);
                if (device == null) {
                    // Nessun telefono noto ne' collegato: niente da riattivare.
                    clearVocali();
                    toast("Vivavoce: nessun telefono da ricollegare.");
                    return;
                }
                int before = connectionState(proxy, device);
                if (before == profileConstant("STATE_CONNECTED", 2)) {
                    clearVocali();
                    toast("Vivavoce attivo.");
                    return;
                }
                StringBuilder log = new StringBuilder();
                Attempt policy = call(proxy, "setConnectionPolicy", device,
                        profileConstant("CONNECTION_POLICY_ALLOWED", 100));
                log.append("Policy ALLOWED: ").append(policy.describe());
                Attempt connect = call(proxy, "connect", device);
                log.append("\nConnect: ").append(connect.describe());
                handler.postDelayed(() -> verifyRestore(activity, proxy, proxyName, device,
                        before, log.toString(), true), VERIFY_DELAY_MS);
            }
        });
    }

    private void verifyRestore(Activity activity, Object proxy, String proxyName,
                               BluetoothDevice device, int before, String log, boolean retry) {
        int after = connectionState(proxy, device);
        if (after == profileConstant("STATE_CONNECTED", 2)) {
            clearVocali();
            toast("Vivavoce attivo.");
            return;
        }
        if (retry && after == profileConstant("STATE_CONNECTING", 1)) {
            handler.postDelayed(() -> verifyRestore(activity, proxy, proxyName, device,
                    before, log, false), 2000L);
            return;
        }
        failRestore(activity, device, before, after,
                "Il vivavoce non si è ricollegato (" + proxyName + ").\n" + log
                        + "\n\nTocca di nuovo «Riattiva vivavoce» per riprovare; "
                        + "se il firmware blocca le API nascoste, ricollega il "
                        + "telefono dalle impostazioni Bluetooth dell'autoradio.");
    }

    /** Telefono da ricollegare: quello salvato, altrimenti uno collegato o associato. */
    private BluetoothDevice restoreTarget(BluetoothAdapter adapter, Object hfpProxy) {
        if (deviceAddress != null) {
            try {
                return adapter.getRemoteDevice(deviceAddress);
            } catch (Exception ignored) {
                // Indirizzo non valido: si passa ai dispositivi noti.
            }
        }
        Attempt connected = call(hfpProxy, "getConnectedDevices");
        if (connected.ok) {
            List<BluetoothDevice> devices = deviceList(connected.value);
            if (!devices.isEmpty()) return devices.get(0);
        }
        try {
            java.util.Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null && !bonded.isEmpty()) return bonded.iterator().next();
        } catch (Exception ignored) {
            // Senza permesso o firmware strano: nessun bersaglio.
        }
        return null;
    }

    private void failRestore(Activity activity, BluetoothDevice device,
                             int before, int after, String detail) {
        // Resta in stato vocali (il vivavoce e' ancora scollegato) ma senza
        // scadenza: niente loop automatici, riprova l'utente col tasto/pannello.
        // Lo stato pendente resta salvato: alla prossima apertura si riprova.
        state = State.VOCALI;
        restoring = false;
        deadlineMs = 0L;
        prefs.edit().putBoolean(K_ACTIVE, true).putLong(K_DEADLINE, 0L).commit();
        notifyListener();
        showOverlayIfAllowed();
        StringBuilder text = new StringBuilder();
        if (device != null) text.append("Telefono: ").append(safeName(device)).append('\n');
        if (before >= 0) {
            text.append("Stato vivavoce prima: ").append(stateName(before)).append('\n');
        }
        if (after >= 0) {
            text.append("Stato vivavoce dopo: ").append(stateName(after)).append('\n');
        }
        text.append(detail);
        lastDiagnostic = text.toString();
        showDiagnostic(activity, "Vivavoce non riattivato", lastDiagnostic);
    }

    private void clearVocali() {
        state = State.VIVAVOCE;
        restoring = false;
        deadlineMs = 0L;
        deviceAddress = null;
        deviceName = null;
        handler.removeCallbacks(tick);
        prefs.edit()
                .putBoolean(K_ACTIVE, false)
                .putLong(K_DEADLINE, 0L)
                .remove(K_ADDRESS)
                .remove(K_NAME)
                .commit();
        hideOverlay();
        notifyListener();
    }

    // ------------------------------------------------------------------ proxy profili Bluetooth

    private interface ProxyCallback {
        void onProxy(Object proxy, String proxyName, String error);
    }

    /** HEADSET_CLIENT (lato autoradio), con ripiego su HEADSET se non esposto. */
    private void acquireHfpProxy(BluetoothAdapter adapter, ProxyCallback callback) {
        if (hfpProxy != null) {
            callback.onProxy(hfpProxy, hfpProxyName, null);
            return;
        }
        acquireProxy(adapter, "HEADSET_CLIENT", 16, (proxy, name, error) -> {
            if (proxy != null) {
                hfpProxy = proxy;
                hfpProxyName = name;
                callback.onProxy(proxy, name, null);
            } else {
                acquireProxy(adapter, "HEADSET", BluetoothProfile.HEADSET,
                        (fallback, fallbackName, fallbackError) -> {
                            if (fallback != null) {
                                hfpProxy = fallback;
                                hfpProxyName = fallbackName;
                                callback.onProxy(fallback, fallbackName, null);
                            } else {
                                callback.onProxy(null, null,
                                        "HEADSET_CLIENT: " + error
                                                + "\nHEADSET: " + fallbackError);
                            }
                        });
            }
        });
    }

    /** A2DP_SINK (audio media ricevuto), con ripiego su A2DP. Solo lettura stato. */
    private void acquireA2dpProxy(BluetoothAdapter adapter, ProxyCallback callback) {
        if (a2dpProxy != null) {
            callback.onProxy(a2dpProxy, a2dpProxyName, null);
            return;
        }
        acquireProxy(adapter, "A2DP_SINK", 11, (proxy, name, error) -> {
            if (proxy != null) {
                a2dpProxy = proxy;
                a2dpProxyName = name;
                callback.onProxy(proxy, name, null);
            } else {
                acquireProxy(adapter, "A2DP", BluetoothProfile.A2DP,
                        (fallback, fallbackName, fallbackError) -> {
                            if (fallback != null) {
                                a2dpProxy = fallback;
                                a2dpProxyName = fallbackName;
                            }
                            callback.onProxy(fallback, fallbackName, fallbackError);
                        });
            }
        });
    }

    private void acquireProxy(BluetoothAdapter adapter, String constantName, int fallbackId,
                              ProxyCallback callback) {
        int profileId = profileConstant(constantName, fallbackId);
        final boolean[] done = {false};
        BluetoothProfile.ServiceListener listener = new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (done[0]) return;
                done[0] = true;
                handler.post(() -> callback.onProxy(proxy,
                        constantName + " (" + proxy.getClass().getSimpleName() + ")", null));
            }

            @Override
            public void onServiceDisconnected(int profile) {
                if (hfpProxy != null && profile == profileConstant("HEADSET_CLIENT", 16)) {
                    hfpProxy = null;
                }
                if (a2dpProxy != null && profile == profileConstant("A2DP_SINK", 11)) {
                    a2dpProxy = null;
                }
            }
        };
        boolean started;
        try {
            started = adapter.getProfileProxy(appContext, listener, profileId);
        } catch (Exception e) {
            callback.onProxy(null, constantName, describe(e));
            return;
        }
        if (!started) {
            callback.onProxy(null, constantName,
                    "getProfileProxy ha restituito false (profilo non supportato?)");
            return;
        }
        handler.postDelayed(() -> {
            if (!done[0]) {
                done[0] = true;
                callback.onProxy(null, constantName,
                        "nessuna risposta dal servizio Bluetooth entro 4 secondi");
            }
        }, PROXY_TIMEOUT_MS);
    }

    /** Valore reale della costante BluetoothProfile, letto via reflection. */
    private static int profileConstant(String fieldName, int fallback) {
        try {
            Field field = BluetoothProfile.class.getField(fieldName);
            return field.getInt(null);
        } catch (Exception e) {
            return fallback;
        }
    }

    private int connectionState(Object proxy, BluetoothDevice device) {
        Attempt attempt = call(proxy, "getConnectionState", device);
        if (attempt.ok && attempt.value instanceof Integer) {
            return (Integer) attempt.value;
        }
        return -1;
    }

    private static String stateName(int state) {
        switch (state) {
            case 0:
                return "scollegato";
            case 1:
                return "in collegamento";
            case 2:
                return "collegato";
            case 3:
                return "in scollegamento";
            default:
                return "sconosciuto (" + state + ")";
        }
    }

    // ------------------------------------------------------------------ reflection

    private static final class Attempt {
        final boolean ok;
        final Object value;
        final String error;

        Attempt(boolean ok, Object value, String error) {
            this.ok = ok;
            this.value = value;
            this.error = error;
        }

        String describe() {
            if (!ok) return "errore " + error;
            if (value instanceof Boolean) return (Boolean) value ? "ok" : "rifiutato (false)";
            return "ok";
        }
    }

    /**
     * Chiama un metodo (anche nascosto) del proxy profilo. Gli argomenti sono
     * BluetoothDevice e/o int, gli unici che servono qui.
     */
    private static Attempt call(Object proxy, String methodName, Object... args) {
        try {
            Method method = null;
            for (Method candidate : proxy.getClass().getMethods()) {
                if (!candidate.getName().equals(methodName)) continue;
                Class<?>[] types = candidate.getParameterTypes();
                if (types.length != args.length) continue;
                boolean matches = true;
                for (int i = 0; i < types.length; i++) {
                    if (args[i] instanceof BluetoothDevice
                            && types[i] != BluetoothDevice.class) matches = false;
                    if (args[i] instanceof Integer
                            && types[i] != int.class && types[i] != Integer.class) matches = false;
                }
                if (matches) {
                    method = candidate;
                    break;
                }
            }
            if (method == null) {
                return new Attempt(false, null,
                        "NoSuchMethodException: " + methodName + " non esposto da "
                                + proxy.getClass().getSimpleName());
            }
            return new Attempt(true, method.invoke(proxy, args), null);
        } catch (InvocationTargetException e) {
            return new Attempt(false, null, describe(e.getCause()));
        } catch (Exception e) {
            return new Attempt(false, null, describe(e));
        }
    }

    private static String describe(Throwable e) {
        if (e == null) return "errore sconosciuto";
        String message = e.getMessage();
        return e.getClass().getSimpleName()
                + (message == null || message.isEmpty() ? "" : ": " + message);
    }

    @SuppressWarnings("unchecked")
    private static List<BluetoothDevice> deviceList(Object value) {
        if (value instanceof List) return (List<BluetoothDevice>) value;
        return new ArrayList<>();
    }

    // ------------------------------------------------------------------ pannello sopra le altre app

    private boolean canDrawOverlay() {
        try {
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                    || Settings.canDrawOverlays(appContext);
        } catch (Exception e) {
            return false;
        }
    }

    /** Mostra il pannello compatto in alto. False se manca il permesso o fallisce. */
    private boolean showOverlayIfAllowed() {
        if (state != State.VOCALI) return false;
        if (overlayView != null) {
            updateOverlayText();
            return true;
        }
        if (!canDrawOverlay()) return false;
        try {
            LinearLayout panel = new LinearLayout(appContext);
            panel.setOrientation(LinearLayout.HORIZONTAL);
            panel.setGravity(Gravity.CENTER_VERTICAL);
            panel.setPadding(dp(16), dp(10), dp(10), dp(10));
            GradientDrawable background = new GradientDrawable();
            background.setShape(GradientDrawable.RECTANGLE);
            background.setColor(PANEL_FILL);
            background.setCornerRadius(dp(18));
            background.setStroke(Math.max(1, dp(2)), PANEL_STROKE);
            panel.setBackground(background);

            overlayStatus = new TextView(appContext);
            overlayStatus.setTextColor(TEXT_PRIMARY);
            overlayStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
            overlayStatus.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            overlayStatus.setIncludeFontPadding(false);
            LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            statusLp.rightMargin = dp(16);
            panel.addView(overlayStatus, statusLp);

            TextView restoreKey = new TextView(appContext);
            restoreKey.setText("Riattiva vivavoce");
            restoreKey.setTextColor(KEY_TEXT);
            restoreKey.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
            restoreKey.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            restoreKey.setGravity(Gravity.CENTER);
            restoreKey.setPadding(dp(20), dp(14), dp(20), dp(14));
            GradientDrawable keyBackground = new GradientDrawable();
            keyBackground.setShape(GradientDrawable.RECTANGLE);
            keyBackground.setColor(KEY_FILL);
            keyBackground.setCornerRadius(dp(14));
            restoreKey.setBackground(keyBackground);
            restoreKey.setOnClickListener(v -> {
                if (hasBluetoothPermission()) {
                    restoreInternal(activity(), false);
                } else {
                    toast("Apri l'app e tocca VOCALI ATTIVI per riattivare il vivavoce "
                            + "(serve il permesso Bluetooth).");
                }
            });
            panel.addView(restoreKey, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));

            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = dp(12);
            WindowManager windows = (WindowManager)
                    appContext.getSystemService(Context.WINDOW_SERVICE);
            if (windows == null) return false;
            windows.addView(panel, lp);
            overlayView = panel;
            updateOverlayText();
            return true;
        } catch (Exception e) {
            overlayView = null;
            overlayStatus = null;
            lastDiagnostic = "Pannello sopra le altre app non mostrato: " + describe(e)
                    + "\nStato e ripristino restano gestibili dal tasto VOCALI in-app.";
            return false;
        }
    }

    private void updateOverlayText() {
        if (overlayStatus == null) return;
        String text = "Vocali attivi: microfono telefono";
        if (deadlineMs > 0) {
            text += "\nVivavoce tra " + remainingText();
        }
        if (!text.equals(overlayStatus.getText().toString())) {
            overlayStatus.setText(text);
        }
    }

    private void hideOverlay() {
        if (overlayView == null) return;
        try {
            WindowManager windows = (WindowManager)
                    appContext.getSystemService(Context.WINDOW_SERVICE);
            if (windows != null) windows.removeViewImmediate(overlayView);
        } catch (Exception ignored) {
            // Gia' rimosso o permesso revocato: niente da fare.
        }
        overlayView = null;
        overlayStatus = null;
    }

    /** Richiesta chiara del permesso pannello, una sola volta, senza bloccare i vocali. */
    private void askOverlayPermission(Activity activity) {
        if (prefs.getBoolean(K_OVERLAY_ASKED, false)) {
            toast("Vocali attivi. Per riattivare il vivavoce tocca VOCALI ATTIVI nell'app.");
            return;
        }
        prefs.edit().putBoolean(K_OVERLAY_ASKED, true).commit();
        if (activity == null || activity.isFinishing()) {
            toast("Vocali attivi. Per riattivare il vivavoce tocca VOCALI ATTIVI nell'app.");
            return;
        }
        new AlertDialog.Builder(activity)
                .setTitle("Vocali attivi: microfono telefono")
                .setMessage("Il vivavoce è scollegato e si riattiva da solo tra 5 minuti, "
                        + "oppure toccando VOCALI ATTIVI in questa app.\n\n"
                        + "Vuoi anche un pannello sopra le altre app (per esempio sopra "
                        + "WhatsApp) con stato e tasto «Riattiva vivavoce»? Serve il "
                        + "permesso «visualizza sopra le altre app».")
                .setPositiveButton("Consenti pannello",
                        (dialog, which) -> openOverlaySettings(activity))
                .setNegativeButton("Non ora", null)
                .show();
    }

    private void openOverlaySettings(Activity activity) {
        try {
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + appContext.getPackageName())));
        } catch (Exception e) {
            try {
                activity.startActivity(
                        new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            } catch (Exception ignored) {
                toast("Impostazioni pannello non disponibili su questa autoradio.");
            }
        }
    }

    // ------------------------------------------------------------------ utilita'

    private void startTick() {
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 1000L);
    }

    private String remainingText() {
        long remaining = Math.max(0L, deadlineMs - System.currentTimeMillis());
        long seconds = (remaining + 999L) / 1000L;
        return String.format(Locale.ITALY, "%d:%02d", seconds / 60L, seconds % 60L);
    }

    private boolean hasBluetoothPermission() {
        if (Build.VERSION.SDK_INT < 31) return true;
        try {
            return appContext.checkSelfPermission(PERM_BLUETOOTH_CONNECT)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Exception e) {
            return false;
        }
    }

    private BluetoothAdapter adapter() {
        try {
            BluetoothManager manager = (BluetoothManager)
                    appContext.getSystemService(Context.BLUETOOTH_SERVICE);
            return manager == null ? null : manager.getAdapter();
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean safeIsEnabled(BluetoothAdapter adapter) {
        try {
            return adapter.isEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    private static String safeName(BluetoothDevice device) {
        try {
            String name = device.getName();
            if (name != null && !name.isEmpty()) return name;
        } catch (Exception ignored) {
            // Senza permesso il nome non si legge: resta l'indirizzo.
        }
        String address = safeAddress(device);
        return address == null ? "telefono sconosciuto" : address;
    }

    private static String safeAddress(BluetoothDevice device) {
        try {
            return device.getAddress();
        } catch (Exception e) {
            return null;
        }
    }

    private void remember(Activity activity) {
        if (activity != null) activityRef = new WeakReference<>(activity);
    }

    private Activity activity() {
        Activity activity = activityRef.get();
        return activity == null || activity.isFinishing() ? null : activity;
    }

    private void notifyListener() {
        Listener current = listener;
        if (current != null) current.onVocaliStateChanged();
    }

    private void toast(String message) {
        handler.post(() -> Toast.makeText(appContext, message, Toast.LENGTH_LONG).show());
    }

    private void showDiagnostic(Activity activity, String title, String message) {
        Activity target = activity != null && !activity.isFinishing() ? activity : activity();
        if (target == null) {
            toast(title + ": " + message);
            return;
        }
        handler.post(() -> {
            if (target.isFinishing()) {
                toast(title + ": " + message);
                return;
            }
            new AlertDialog.Builder(target)
                    .setTitle(title)
                    .setMessage(message)
                    .setPositiveButton("Ho capito", null)
                    .show();
        });
    }

    private int dp(float value) {
        return Math.round(value * appContext.getResources().getDisplayMetrics().density);
    }
}
