package com.carlaunchercp;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Interruttore "Audio telefono nelle casse" delle impostazioni, sezione
 * TELEFONO BLUETOOTH. Attivo di serie, persistente, disattivabile.
 *
 * <p>Problema: con il vivavoce (HFP) disattivato dall'altro interruttore, i
 * vocali WhatsApp arrivano sul canale musica Bluetooth (A2DP) e si sentono
 * nelle casse solo se l'autoradio e' gia' sulla sorgente Bluetooth. Qui si
 * rileva l'inizio della riproduzione A2DP dal telefono, si passa alla
 * sorgente/app Bluetooth audio di sistema e, a fine audio (2,5 secondi di
 * silenzio), si torna al launcher. Se l'utente torna a mano al launcher
 * durante il vocale, non si forza nulla e non si ricommutta finche' quell'audio
 * non finisce.</p>
 *
 * <p>Rilevamento (niente permessi di sistema, niente polling pesante), in
 * ordine di affidabilita':</p>
 * <ol>
 *   <li>broadcast di stato riproduzione del profilo ricevente A2DP_SINK
 *       ({@code android.bluetooth.a2dp-sink.profile.action.PLAYING_STATE_CHANGED},
 *       con ripiego sulla variante A2DP) — e' il segnale esatto "il telefono
 *       sta riproducendo verso l'autoradio"; alcuni firmware pero' lo
 *       consegnano solo alle app di sistema;</li>
 *   <li>sessione media dell'app Bluetooth di sistema (AVRCP controller espone
 *       una MediaSession, di solito di {@code com.android.bluetooth} o dell'app
 *       BT del vendor), letta con l'accesso alle notifiche gia' usato per i
 *       titoli: solo pacchetti chiaramente Bluetooth, mai i player locali;</li>
 *   <li>rete di sicurezza leggera: ogni 3 secondi, solo a schermo acceso e con
 *       la funzione attiva, una lettura {@code isA2dpPlaying} sul proxy
 *       A2DP_SINK via reflection. Una sola chiamata, nessun ciclo stretto:
 *       copre i firmware che non consegnano il broadcast alle app normali.</li>
 * </ol>
 * <p>L'AudioPlaybackCallback di AudioManager e' stato valutato e scartato come
 * innesco: dice che qualcosa ha iniziato a suonare ma non distingue l'audio
 * del telefono da quello locale (radio, player), quindi commuterebbe a vuoto.</p>
 *
 * <p>Cambio sorgente: non esiste un comando standard "vai alla sorgente
 * Bluetooth" per le app normali e nel codice esistente non ci sono riferimenti
 * a MCU/cambio sorgente (CanBusReader legge solo dati). Si apre quindi l'app
 * Bluetooth audio individuata a runtime: prima l'app "Musica BT" configurata
 * nel launcher se e' chiaramente Bluetooth, poi i pacchetti BT noti delle
 * autoradio Android, poi ricerca per nome/pacchetto fra le app avviabili, e
 * infine l'app Musica BT configurata comunque sia. Aprire quell'app e' cio'
 * che sulle autoradio seleziona la sorgente Bluetooth. Se non si trova nulla,
 * o il firmware blocca l'apertura da background, la diagnostica nelle
 * impostazioni lo dice chiaro: nessun falso successo.</p>
 *
 * <p>Anti-conflitto con l'altra app CP (CarPlayer, stessa funzione e stessa
 * logica): una sola app gestisce il passaggio. Chi rileva l'audio manda un
 * broadcast di "claim" e aspetta un attimo prima di commutare: l'app in primo
 * piano commuta subito (attesa 0), le altre aspettano (launcher 700 ms,
 * l'altra app 1400 ms) e rinunciano se nel frattempo arriva il claim
 * dell'altra. Cosi' vince l'app in primo piano; se nessuna delle due lo e'
 * (es. sorgente radio), vince il launcher, che e' anche la schermata a cui si
 * torna. Protocollo identico nelle due app:</p>
 * <ul>
 *   <li>azione: {@code com.cp.btaudio.CLAIM}</li>
 *   <li>extra {@code owner}: package dell'app che rivendica</li>
 *   <li>extra {@code state}: {@code "claim"} oppure {@code "release"}</li>
 *   <li>extra {@code expires_at}: scadenza del claim in
 *       {@code SystemClock.elapsedRealtime()} (30 s, rinnovato ogni 12 s
 *       finche' la commutazione e' attiva)</li>
 *   <li>extra {@code foreground}: true se chi rivendica era in primo piano</li>
 * </ul>
 *
 * <p>Durante una chiamata HFP attiva non si commuta. L'interruttore HFP
 * esistente, la schermata di chiamata e la ripresa all'avvio non sono toccati.</p>
 *
 * <p>Volume: aprendo la sorgente Bluetooth il volume generale cala molto
 * (guadagno di sorgente del firmware / ducking dell'app Bluetooth: questo
 * codice non abbassa mai il volume di sistema). Solo l'app proprietaria del
 * claim alza STREAM_MUSIC all'85% del massimo durante l'audio telefono,
 * salvando il livello precedente (anche su disco, per ripristinarlo se l'app
 * viene chiusa a meta') e ripristinandolo esattamente a fine audio, al
 * ritorno manuale, allo spegnimento dell'interruttore o se parte una
 * chiamata. Nei primi 2,5 secondi, se il firmware riabbassa il volume dopo
 * l'apertura della sorgente, il livello viene riapplicato; dopo, un cambio
 * di volume e' considerato manuale e non viene contrastato ne' annullato al
 * ripristino. La traccia locale la abbassa al 12% e la mette in pausa
 * CarPlayer (anche da seguace); il launcher non ha un player proprio. La
 * diagnostica mostra prima/durante/dopo: se il livello Android risulta
 * alzato ma il suono resta basso, il calo e' nel guadagno MCU/firmware, che
 * un'app normale non puo' comandare.</p>
 *
 * <p>Overlay messaggio vocale: solo il proprietario del claim, se il permesso
 * "sopra le altre app" e' concesso, copre l'app Bluetooth originale con un
 * overlay a schermo intero (titolo dai metadati della sessione media
 * Bluetooth se ci sono, altrimenti testo generico: mai un nome app inventato,
 * WhatsApp/Telegram/altre non sono distinguibili), animazione equalizzatore
 * leggera e tasto grande Torna. Senza permesso il comportamento resta quello
 * di prima: nessuna indicazione, nessun crash; il permesso si concede da
 * Impostazioni &gt; Telefono Bluetooth. L'overlay viene rimosso a fine audio,
 * al ritorno manuale, allo spegnimento dell'interruttore e se parte una
 * chiamata; con vocali consecutivi resta su e aggiorna solo il titolo.</p>
 */
public final class BtAudio {

    /** Avvisato a ogni cambio di stato (le impostazioni aggiornano testi e diagnostica). */
    public interface Listener {
        void onBtAudioStateChanged();
    }

    /** Richiesta permesso Bluetooth: l'app ospite inoltra il risultato a questa classe. */
    static final int REQUEST_BLUETOOTH = 772;

    // Protocollo anti-conflitto con l'altra app CP: identico nelle due app.
    static final String ACTION_CLAIM = "com.cp.btaudio.CLAIM";
    private static final String EXTRA_OWNER = "owner";
    private static final String EXTRA_STATE = "state";
    private static final String EXTRA_EXPIRES_AT = "expires_at";
    private static final String EXTRA_FOREGROUND = "foreground";
    private static final String STATE_CLAIM = "claim";
    private static final String STATE_RELEASE = "release";
    private static final long CLAIM_TTL_MS = 30_000L;
    private static final long CLAIM_RENEW_MS = 12_000L;
    /** Attesa prima di commutare da background: vince l'app in primo piano (0 ms). */
    private static final long CLAIM_WAIT_LAUNCHER_MS = 700L;
    private static final long CLAIM_WAIT_OTHER_MS = 1_400L;

    private static final String PERM_BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT";
    /** Silenzio richiesto a fine audio prima di tornare al launcher. */
    private static final long SILENCE_DEBOUNCE_MS = 2_500L;
    /** Controllo di sicurezza isA2dpPlaying: leggero, solo a schermo acceso. */
    private static final long POLL_MS = 3_000L;
    private static final long VERIFY_MS = 1_800L;
    private static final long PROXY_TIMEOUT_MS = 4_000L;

    private static final String ACTION_A2DP_SINK_PLAYING =
            "android.bluetooth.a2dp-sink.profile.action.PLAYING_STATE_CHANGED";
    private static final String ACTION_A2DP_PLAYING =
            "android.bluetooth.a2dp.profile.action.PLAYING_STATE_CHANGED";
    private static final String ACTION_A2DP_SINK_CONNECTION =
            "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED";
    private static final String ACTION_A2DP_CONNECTION =
            "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED";
    /** BluetoothA2dp.STATE_PLAYING / BluetoothA2dpSink.STATE_PLAYING. */
    private static final int BT_STATE_PLAYING = 10;

    /** Pacchetti app Bluetooth audio noti sulle autoradio Android (con schermata avviabile). */
    private static final String[] KNOWN_BT_PACKAGES = {
            "com.syu.bt",
            "com.syu.bluetooth",
            "com.nwd.bluetooth",
            "com.ts.bluetooth",
            "com.dofun.bluetooth",
            "com.tw.bluetooth",
            "com.autochips.bluetooth",
            "com.zqc.bluetooth",
            "com.hiworld.bluetooth",
            "com.fyt.bluetooth",
            "com.topway.bluetooth",
            "com.junsun.bluetooth",
            "com.car.bluetooth",
            "com.mediatek.bluetooth",
            "com.android.bluetooth"
    };

    private static final String PREFS_FILE = "bt_audio";
    private static final String K_ENABLED = "bt_audio_speakers";
    private static final String K_LAST_EVENT = "bt_audio_last_event";
    private static final String K_LAST_RESULT = "bt_audio_last_result";
    private static final String K_TARGET = "bt_audio_target";
    private static final String K_VOLUME = "bt_audio_volume";
    private static final String K_VOL_SAVED = "bt_audio_vol_saved";
    private static final String K_VOL_APPLIED = "bt_audio_vol_applied";
    private static final String K_VOL_MUTED = "bt_audio_vol_muted";
    /** Livello STREAM_MUSIC durante l'audio telefono: 85% del massimo. */
    private static final int VOLUME_PERCENT = 85;
    private static final long VOLUME_GUARD_MS = 700L;
    private static final long VOLUME_SETTLE_MS = 2_500L;

    private static BtAudio instance;

    private final Context appContext;
    private final SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private Listener listener;
    private WeakReference<Activity> activityRef = new WeakReference<>(null);
    private boolean started;
    private boolean launcherResumed;

    // Stato della commutazione in corso.
    private boolean phonePlaying;
    // Livelli per segnale: la fine di un segnale non deve annullare l'altro
    // (es. sessione AVRCP in pausa mentre il vocale A2DP sta ancora suonando).
    private boolean a2dpPlaying;
    private boolean sessionPlaying;
    private boolean claimPending;
    private boolean switchedByUs;
    private boolean userReturnedManually;
    private boolean suppressUntilStop;
    private boolean wasForegroundAtSwitch;
    private long switchedAtElapsed;
    private int generation;
    private String otherClaimOwner;
    private long otherClaimExpiresAt;

    // Gestione volume durante l'audio telefono (solo proprietario del claim).
    private boolean volumeApplied;
    private int savedVolume = -1;
    private int appliedVolume = -1;
    private int volumeMax;
    private boolean wasMuted;
    private long volumeAppliedAt;
    private boolean manualVolumeAdopted;
    private String volumeDiag;

    // Diagnostica onesta per le impostazioni.
    private String lastEvent;
    private String lastResult;
    private String targetDescription;

    // Proxy A2DP_SINK per il controllo di sicurezza, ottenuto una volta.
    private Object a2dpSinkProxy;
    private boolean a2dpProxyUnavailable;
    private long a2dpProxyRetryAt;

    private View overlayRoot;
    private TextView overlayTitle;
    private TextView overlaySubtitle;
    private EqBarsView overlayEq;
    /** Perche' l'overlay non e' stato mostrato (diagnostica onesta). */
    private String overlayError;
    private final Map<String, MediaController> watchedSessions = new HashMap<>();

    private final Runnable claimRunnable = this::doClaimAndSwitch;
    private final Runnable returnRunnable = () -> finishReturn(false);
    private final Runnable renewRunnable = new Runnable() {
        @Override
        public void run() {
            if (!switchedByUs) return;
            broadcastClaim(STATE_CLAIM);
            handler.postDelayed(this, CLAIM_RENEW_MS);
        }
    };
    private final Runnable volumeGuardRunnable = () -> {
        if (!volumeApplied || manualVolumeAdopted) return;
        AudioManager audio = audioManager();
        if (audio == null) return;
        try {
            int current = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (current == appliedVolume) return;
            long elapsed = SystemClock.elapsedRealtime() - volumeAppliedAt;
            if (elapsed <= VOLUME_SETTLE_MS && current < appliedVolume) {
                // Calo del firmware subito dopo l'apertura sorgente:
                // riapplico il livello una volta, senza inseguirlo oltre.
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, appliedVolume, 0);
                int readback = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                saveVolumeDiag("il volume era calato a " + current + "/" + volumeMax
                        + " aprendo la sorgente Bluetooth, riapplicato "
                        + readback + "/" + volumeMax
                        + " (prima " + savedVolume + "/" + volumeMax + ")");
                appliedVolume = readback;
            } else {
                adoptManualVolume(current);
            }
        } catch (Exception ignored) {
            // Lettura volume rifiutata dal firmware: resta la diagnostica.
        }
    };
    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            pollA2dpPlaying();
            if (preferenceEnabled()) handler.postDelayed(this, POLL_MS);
        }
    };

    /** Broadcast A2DP (inizio/fine riproduzione, collegamento) e claim dell'altra app CP. */
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (ACTION_CLAIM.equals(action)) {
                onOtherClaim(intent);
            } else if (ACTION_A2DP_SINK_PLAYING.equals(action)
                    || ACTION_A2DP_PLAYING.equals(action)) {
                int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                String source = ACTION_A2DP_SINK_PLAYING.equals(action)
                        ? "broadcast A2DP sink" : "broadcast A2DP";
                setPhonePlaying(state == BT_STATE_PLAYING, source, true);
            } else if (ACTION_A2DP_SINK_CONNECTION.equals(action)
                    || ACTION_A2DP_CONNECTION.equals(action)) {
                int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    setPhonePlaying(false, "telefono scollegato", true);
                    setPhonePlaying(false, "telefono scollegato", false);
                } else if (state == BluetoothProfile.STATE_CONNECTED) {
                    handler.postDelayed(BtAudio.this::pollA2dpPlaying, 800L);
                }
            }
        }
    };

    private BtAudio(Context context) {
        appContext = context.getApplicationContext();
        prefs = appContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
        volumeDiag = prefs.getString(K_VOLUME, null);
        lastEvent = prefs.getString(K_LAST_EVENT, null);
        lastResult = prefs.getString(K_LAST_RESULT, null);
        targetDescription = prefs.getString(K_TARGET, null);
    }

    public static synchronized BtAudio get(Context context) {
        if (instance == null) instance = new BtAudio(context);
        return instance;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** Avvia l'ascolto (una volta sola). Chiamato all'avvio dell'app e del launcher. */
    public void start(Activity activity) {
        remember(activity);
        if (started) return;
        started = true;
        restorePendingVolumeOnInit();
        registerReceiver();
        registerSessionListener();
        if (preferenceEnabled()) {
            resolveTarget();
            handler.postDelayed(pollRunnable, 1_500L);
        }
    }

    /** Il launcher e' tornato in primo piano. */
    public void onLauncherResumed(Activity activity) {
        remember(activity);
        launcherResumed = true;
        if (switchedByUs && SystemClock.elapsedRealtime() - switchedAtElapsed > 1_500L) {
            // L'utente e' tornato a mano durante il vocale: non forzare nulla
            // e non ricommutare finche' questo audio non finisce.
            userReturnedManually = true;
            suppressUntilStop = true;
            restorePhoneVolume("ritorno manuale");
            removeOverlay();
            handler.removeCallbacks(returnRunnable);
            saveResult("Sei tornato tu al launcher durante l'audio del telefono: "
                    + "nessun ritorno forzato, nessuna nuova commutazione finché "
                    + "questo audio non finisce.");
            notifyListener();
        }
        // Anche senza ritorno manuale: se l'utente torna dalle impostazioni
        // di sistema (permesso overlay appena concesso), la schermata
        // impostazioni aggiorna lo stato della riga overlay.
        notifyListener();
    }

    public void onLauncherPaused() {
        launcherResumed = false;
    }

    // ------------------------------------------------------------------ stato per le impostazioni

    /** Preferenza persistente dell'interruttore. Attiva di serie. */
    public boolean preferenceEnabled() {
        return prefs.getBoolean(K_ENABLED, true);
    }

    /** Permesso "sopra le altre app" per l'overlay che copre l'app Bluetooth. */
    public boolean overlayPermissionGranted() {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(appContext);
    }

    /** Stato in parole chiare da mostrare sotto l'interruttore. */
    public String statusText() {
        if (!preferenceEnabled()) {
            return "Stato: spento. I vocali si sentono nelle casse solo se sei già "
                    + "sulla sorgente Bluetooth.";
        }
        if (switchedByUs) {
            return "Stato: audio del telefono in corso, sorgente Bluetooth aperta da qui.";
        }
        if (!hasBluetoothPermission()) {
            return "Stato: attivo, ma manca il permesso Bluetooth a questa app: "
                    + "tocca SÌ per concederlo, altrimenti il rilevamento può non funzionare.";
        }
        String target = targetDescription;
        return "Stato: in ascolto dell'audio Bluetooth del telefono."
                + (target == null
                        ? " Sorgente Bluetooth non ancora individuata."
                        : " Sorgente Bluetooth: " + target + ".")
                + (overlayPermissionGranted() ? ""
                        : " Overlay messaggio vocale non concesso: durante il "
                                + "vocale si vedrà l'app Bluetooth originale.");
    }

    /** Ultimo evento, sorgente trovata ed esito, per le impostazioni. Puo' essere null. */
    public String diagnosticText() {
        StringBuilder text = new StringBuilder();
        if (lastEvent != null) text.append("Ultimo evento: ").append(lastEvent);
        if (targetDescription != null) {
            if (text.length() > 0) text.append('\n');
            text.append("Sorgente Bluetooth trovata: ").append(targetDescription);
        }
        if (lastResult != null) {
            if (text.length() > 0) text.append('\n');
            text.append("Esito: ").append(lastResult);
        }
        if (volumeDiag != null) {
            if (text.length() > 0) text.append('\n');
            text.append("Volume: ").append(volumeDiag);
        }
        if (text.length() > 0) {
            text.append("\nSe il livello qui sopra risulta alzato ma il vocale "
                    + "resta basso, il calo è nel guadagno della sorgente "
                    + "Bluetooth dell'autoradio (firmware/MCU), che un'app "
                    + "normale non può comandare: in quel caso alza il volume "
                    + "della sorgente Bluetooth dalle impostazioni audio "
                    + "dell'autoradio, se c'è.");
        }
        return text.length() == 0 ? null : text.toString();
    }

    /** L'utente ha cambiato l'interruttore nelle impostazioni. */
    public void setEnabled(Activity activity, boolean desired) {
        remember(activity);
        if (desired != preferenceEnabled()) {
            // Cambiamento vero dell'utente: timbra e sincronizza con
            // CarPlayer (salva anche il valore).
            SyncCP.recordLocalChange(appContext, SyncCP.KEY_AUDIO, desired);
        } else {
            prefs.edit().putBoolean(K_ENABLED, desired).commit();
        }
        applyEffects(activity, desired, true);
        notifyListener();
    }

    /**
     * Valore arrivato da CarPlayer (preferenza gia' salvata dalla
     * sincronizzazione): stesso effetto immediato del tocco
     * sull'interruttore, ma senza toast ne' richiesta permessi da
     * background, e senza reinviare il valore alla gemella.
     */
    public void applySynced(boolean desired) {
        applyEffects(null, desired, false);
        notifyListener();
    }

    private void applyEffects(Activity activity, boolean desired, boolean fromUser) {
        if (desired) {
            start(activity);
            resolveTarget();
            handler.removeCallbacks(pollRunnable);
            handler.postDelayed(pollRunnable, 500L);
            if (fromUser && !hasBluetoothPermission() && activity != null) {
                try {
                    activity.requestPermissions(
                            new String[]{PERM_BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH);
                } catch (Exception e) {
                    saveResult("Non riesco a chiedere il permesso Bluetooth. Errore: "
                            + describe(e));
                }
            }
            if (fromUser) toast("Audio telefono nelle casse: attivo.");
        } else {
            handler.removeCallbacks(claimRunnable);
            handler.removeCallbacks(returnRunnable);
            handler.removeCallbacks(pollRunnable);
            claimPending = false;
            restorePhoneVolume("interruttore spento");
            if (switchedByUs) {
                finishReturn(true);
            } else {
                broadcastClaim(STATE_RELEASE);
                removeOverlay();
            }
            suppressUntilStop = false;
            if (fromUser) toast("Audio telefono nelle casse: spento.");
        }
    }

    /** L'app ospite inoltra qui onRequestPermissionsResult. True se era nostra. */
    public boolean onRequestPermissionsResult(int requestCode, int[] grantResults) {
        if (requestCode != REQUEST_BLUETOOTH) return false;
        boolean granted = grantResults != null && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (!granted) {
            saveResult("Permesso Bluetooth negato: senza, il rilevamento dell'audio "
                    + "del telefono può non funzionare. Concedilo da Impostazioni > "
                    + "App > questa app > Autorizzazioni.");
        } else {
            a2dpProxyUnavailable = false;
            handler.removeCallbacks(pollRunnable);
            if (preferenceEnabled()) handler.postDelayed(pollRunnable, 500L);
        }
        notifyListener();
        return true;
    }

    // ------------------------------------------------------------------ rilevamento

    private void registerReceiver() {
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(ACTION_CLAIM);
            filter.addAction(ACTION_A2DP_SINK_PLAYING);
            filter.addAction(ACTION_A2DP_PLAYING);
            filter.addAction(ACTION_A2DP_SINK_CONNECTION);
            filter.addAction(ACTION_A2DP_CONNECTION);
            if (Build.VERSION.SDK_INT >= 33) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                appContext.registerReceiver(receiver, filter);
            }
        } catch (Exception e) {
            saveResult("Ricevitore eventi Bluetooth non registrato: " + describe(e)
                    + ". Resta il controllo periodico leggero.");
        }
    }

    /**
     * Sessione media dell'app Bluetooth di sistema (AVRCP): segnale secondario,
     * solo pacchetti chiaramente Bluetooth. Richiede l'accesso alle notifiche
     * gia' usato per i titoli; senza, il sistema rifiuta e resta il resto.
     */
    private void registerSessionListener() {
        try {
            MediaSessionManager manager = (MediaSessionManager)
                    appContext.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (manager == null) return;
            ComponentName listenerComponent =
                    new ComponentName(appContext, NowPlayingService.class);
            manager.addOnActiveSessionsChangedListener(
                    controllers -> watchSessions(controllers), listenerComponent, handler);
            watchSessions(manager.getActiveSessions(listenerComponent));
        } catch (Exception ignored) {
            // Accesso alle notifiche non concesso o firmware che rifiuta:
            // broadcast A2DP e controllo leggero restano attivi.
        }
    }

    private void watchSessions(List<MediaController> controllers) {
        if (controllers == null) return;
        for (MediaController controller : controllers) {
            if (controller == null) continue;
            String pkg = controller.getPackageName();
            if (pkg == null || !isBluetoothPackage(pkg) || watchedSessions.containsKey(pkg)) {
                continue;
            }
            watchedSessions.put(pkg, controller);
            try {
                controller.registerCallback(new MediaController.Callback() {
                    @Override
                    public void onMetadataChanged(MediaMetadata metadata) {
                        // Titolo arrivato/cambiato a vocale in corso (o traccia
                        // successiva): aggiorna solo i testi, l'overlay resta su.
                        if (overlayRoot != null) updateOverlayTexts();
                    }

                    @Override
                    public void onPlaybackStateChanged(PlaybackState state) {
                        if (state == null) return;
                        int value = state.getState();
                        if (value == PlaybackState.STATE_PLAYING
                                || value == PlaybackState.STATE_BUFFERING) {
                            setPhonePlaying(true, "sessione media Bluetooth (" + pkg + ")", false);
                        } else if (value == PlaybackState.STATE_PAUSED
                                || value == PlaybackState.STATE_STOPPED) {
                            setPhonePlaying(false, "sessione media Bluetooth (" + pkg + ")", false);
                        }
                    }
                }, handler);
                PlaybackState state = controller.getPlaybackState();
                if (state != null && state.getState() == PlaybackState.STATE_PLAYING) {
                    setPhonePlaying(true, "sessione media Bluetooth (" + pkg + ")", false);
                }
            } catch (Exception ignored) {
                watchedSessions.remove(pkg);
            }
        }
    }

    private static boolean isBluetoothPackage(String pkg) {
        String lower = pkg.toLowerCase(Locale.ROOT);
        return lower.contains("bluetooth") || lower.endsWith(".bt") || lower.contains(".bt.");
    }

    /**
     * Controllo di sicurezza leggero: una lettura isA2dpPlaying sul proxy
     * A2DP_SINK ogni 3 secondi, solo a schermo acceso. Copre i firmware che
     * non consegnano il broadcast alle app normali.
     */
    private void pollA2dpPlaying() {
        if (volumeApplied || overlayRoot != null) {
            if (callActive()) {
                // Chiamata partita durante il vocale: volume a posto e overlay
                // via, cosi' la schermata di chiamata resta visibile.
                restorePhoneVolume("chiamata in corso");
                removeOverlay();
                saveEvent("chiamata in corso durante l'audio telefono: "
                        + "volume ripristinato, overlay rimosso");
            } else if (volumeApplied) {
                checkManualVolume();
            }
        }
        if (!preferenceEnabled() || !hasBluetoothPermission()) return;
        try {
            PowerManager power = (PowerManager)
                    appContext.getSystemService(Context.POWER_SERVICE);
            if (power != null && !power.isInteractive()) return;
        } catch (Exception ignored) {
            // Senza lettura schermo si controlla comunque: e' una chiamata sola.
        }
        BluetoothAdapter adapter = adapter();
        if (adapter == null || !safeIsEnabled(adapter)) {
            if (phonePlaying) setPhonePlaying(false, "Bluetooth spento", true);
            return;
        }
        acquireA2dpSinkProxy(adapter, proxy -> {
            if (proxy == null) return;
            List<BluetoothDevice> devices = connectedDevices(proxy);
            boolean playing = false;
            for (BluetoothDevice device : devices) {
                Attempt attempt = call(proxy, "isA2dpPlaying", device);
                if (attempt.ok && Boolean.TRUE.equals(attempt.value)) {
                    playing = true;
                    break;
                }
            }
            // Solo i cambi di stato contano: setPhonePlaying ignora i livelli ripetuti.
            setPhonePlaying(playing, "controllo A2DP sink", true);
        });
    }

    private interface ProxyCallback {
        void onProxy(Object proxy);
    }

    private void acquireA2dpSinkProxy(BluetoothAdapter adapter, ProxyCallback callback) {
        if (a2dpSinkProxy != null) {
            callback.onProxy(a2dpSinkProxy);
            return;
        }
        if (a2dpProxyUnavailable
                && SystemClock.elapsedRealtime() < a2dpProxyRetryAt) {
            callback.onProxy(null);
            return;
        }
        acquireProxy(adapter, "A2DP_SINK", 11, (proxy, error) -> {
            if (proxy != null) {
                a2dpSinkProxy = proxy;
                a2dpProxyUnavailable = false;
            } else {
                // Niente ripiego sul profilo A2DP sorgente: li' isA2dpPlaying
                // parla dell'audio in uscita dall'autoradio, non di quello del
                // telefono, e un suo "falso" annullerebbe il broadcast.
                a2dpProxyUnavailable = true;
                a2dpProxyRetryAt = SystemClock.elapsedRealtime() + 60_000L;
                saveResult("Profilo A2DP sink non disponibile a un'app normale ("
                        + error + "): restano broadcast e sessione media "
                        + "Bluetooth, se il firmware li espone.");
                notifyListener();
            }
            callback.onProxy(proxy);
        });
    }

    private interface ProxyResult {
        void onResult(Object proxy, String error);
    }

    private void acquireProxy(BluetoothAdapter adapter, String constantName, int fallbackId,
                              ProxyResult callback) {
        int profileId = profileConstant(constantName, fallbackId);
        final boolean[] done = {false};
        BluetoothProfile.ServiceListener listener = new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (done[0]) return;
                done[0] = true;
                handler.post(() -> callback.onResult(proxy, null));
            }

            @Override
            public void onServiceDisconnected(int profile) {
                a2dpSinkProxy = null;
            }
        };
        boolean started;
        try {
            started = adapter.getProfileProxy(appContext, listener, profileId);
        } catch (Exception e) {
            callback.onResult(null, constantName + ": " + describe(e));
            return;
        }
        if (!started) {
            callback.onResult(null, constantName + ": getProfileProxy false");
            return;
        }
        handler.postDelayed(() -> {
            if (!done[0]) {
                done[0] = true;
                callback.onResult(null, constantName + ": nessuna risposta entro 4 secondi");
            }
        }, PROXY_TIMEOUT_MS);
    }

    // ------------------------------------------------------------------ macchina a stati

    /**
     * Livello "il telefono sta riproducendo via A2DP", da un segnale preciso:
     * {@code a2dpSignal} per broadcast/controllo A2DP sink, altrimenti sessione
     * media Bluetooth. L'audio risulta attivo finche' almeno un segnale lo dice.
     */
    private void setPhonePlaying(boolean playing, String source, boolean a2dpSignal) {
        if (a2dpSignal) a2dpPlaying = playing;
        else sessionPlaying = playing;
        playing = a2dpPlaying || sessionPlaying;
        if (!preferenceEnabled()) {
            phonePlaying = playing;
            return;
        }
        if (playing == phonePlaying) {
            // Livello ripetuto (es. controllo periodico): se stiamo gia' sulla
            // sorgente Bluetooth, annulla un eventuale ritorno in attesa.
            if (playing && switchedByUs) handler.removeCallbacks(returnRunnable);
            return;
        }
        phonePlaying = playing;
        saveEvent((playing ? "inizio audio telefono" : "fine audio telefono")
                + " (" + source + ")");
        if (playing) {
            onPhoneAudioStarted(source);
        } else {
            onPhoneAudioStopped();
        }
        notifyListener();
    }

    private void onPhoneAudioStarted(String source) {
        handler.removeCallbacks(returnRunnable);
        if (switchedByUs) {
            broadcastClaim(STATE_CLAIM);
            // Vocale consecutivo: niente avanti-e-indietro dell'overlay,
            // si aggiorna solo il titolo. Se non era stato mostrato (es.
            // permesso concesso nel frattempo) si prova ora, una volta.
            if (overlayRoot != null) updateOverlayTexts();
            else if (!userReturnedManually) showOverlay();
            return;
        }
        if (claimPending || suppressUntilStop) return;
        if (callActive()) {
            saveResult("Audio telefono rilevato (" + source + ") ma c'è una chiamata "
                    + "in corso: nessuna commutazione.");
            return;
        }
        if (otherClaimActive()) {
            saveResult("Audio telefono rilevato (" + source + "): lo gestisce già "
                    + "l'altra app CP (" + otherClaimOwner + "), qui non commuto.");
            return;
        }
        claimPending = true;
        long wait = launcherResumed ? 0L
                : (appContext.getPackageName().contains("launcher")
                        ? CLAIM_WAIT_LAUNCHER_MS : CLAIM_WAIT_OTHER_MS);
        handler.postDelayed(claimRunnable, wait);
    }

    private void onPhoneAudioStopped() {
        suppressUntilStop = false;
        if (claimPending) {
            // Audio finito prima della commutazione: non aprire nulla.
            handler.removeCallbacks(claimRunnable);
            claimPending = false;
            saveResult("Audio telefono finito prima della commutazione: "
                    + "nessun cambio sorgente.");
            return;
        }
        if (!switchedByUs) return;
        if (userReturnedManually) {
            finishReturn(false);
            return;
        }
        // Debounce: torna solo dopo qualche secondo di silenzio, cosi' due
        // vocali di fila non fanno avanti e indietro.
        handler.removeCallbacks(returnRunnable);
        handler.postDelayed(returnRunnable, SILENCE_DEBOUNCE_MS);
    }

    /** Claim anti-conflitto e apertura della sorgente Bluetooth. */
    private void doClaimAndSwitch() {
        claimPending = false;
        if (!preferenceEnabled() || !phonePlaying || switchedByUs || suppressUntilStop) return;
        if (callActive()) {
            saveResult("Chiamata in corso al momento della commutazione: annullata.");
            notifyListener();
            return;
        }
        if (otherClaimActive()) {
            saveResult("Lo gestisce già l'altra app CP (" + otherClaimOwner
                    + "): qui non commuto.");
            notifyListener();
            return;
        }
        ComponentName target = resolveTarget();
        if (target == null) {
            saveResult("Audio telefono rilevato, ma nessuna app/sorgente Bluetooth "
                    + "trovata su questa autoradio: impossibile commutare da un'app "
                    + "normale. Scegli l'app Musica BT nelle impostazioni qui sotto.");
            notifyListener();
            return;
        }
        broadcastClaim(STATE_CLAIM);
        wasForegroundAtSwitch = launcherResumed;
        userReturnedManually = false;
        applyPhoneVolume();
        boolean launched = launchComponent(target);
        switchedByUs = true;
        switchedAtElapsed = SystemClock.elapsedRealtime();
        generation++;
        final int gen = generation;
        handler.removeCallbacks(renewRunnable);
        handler.postDelayed(renewRunnable, CLAIM_RENEW_MS);
        boolean overlay = showOverlay();
        saveResult("Audio telefono: aperta la sorgente Bluetooth ("
                + describeComponent(target) + ")"
                + (wasForegroundAtSwitch
                        ? " dal launcher." : " da un'altra schermata.")
                + (launched ? "" : " L'apertura ha dato errore.")
                + (overlay
                        ? " Overlay messaggio vocale mostrato sopra l'app Bluetooth."
                        : " Overlay messaggio vocale non mostrato: "
                                + (overlayError != null ? overlayError
                                        : "manca il permesso «sopra le altre app» "
                                                + "(concedilo in Impostazioni > "
                                                + "Telefono Bluetooth > Overlay "
                                                + "messaggio vocale)")
                                + ": si vede l'app Bluetooth originale."));
        notifyListener();
        // Verifica onesta: se eravamo in primo piano e restiamo in primo piano,
        // il firmware ha probabilmente bloccato l'apertura da background.
        handler.postDelayed(() -> {
            if (gen != generation || !switchedByUs) return;
            if (wasForegroundAtSwitch && launcherResumed && !userReturnedManually) {
                saveResult("Commutazione non riuscita: il launcher è rimasto in primo "
                        + "piano, il firmware ha bloccato l'apertura della sorgente "
                        + "Bluetooth (" + describeComponent(target) + ").");
                notifyListener();
            }
        }, VERIFY_MS);
    }

    /** Ritorno al launcher a fine audio, o immediato dal tasto Torna / spegnimento. */
    private void finishReturn(boolean immediate) {
        handler.removeCallbacks(returnRunnable);
        handler.removeCallbacks(renewRunnable);
        restorePhoneVolume(immediate ? "ritorno immediato" : "fine audio");
        boolean wasSwitched = switchedByUs;
        boolean manual = userReturnedManually;
        switchedByUs = false;
        userReturnedManually = false;
        generation++;
        final int gen = generation;
        removeOverlay();
        broadcastClaim(STATE_RELEASE);
        if (!wasSwitched) return;
        if (manual && !immediate) {
            saveResult("Audio telefono finito: eri già tornato tu al launcher, "
                    + "nessun ritorno forzato.");
            notifyListener();
            return;
        }
        if (launcherResumed) {
            saveResult("Audio telefono finito: launcher già in primo piano.");
            notifyListener();
            return;
        }
        boolean launched = false;
        try {
            Intent home = new Intent(appContext, MainActivity.class);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            appContext.startActivity(home);
            launched = true;
        } catch (Exception e) {
            saveResult("Ritorno al launcher non riuscito: " + describe(e));
        }
        if (launched) {
            saveResult("Audio telefono finito: ritorno al launcher richiesto.");
            handler.postDelayed(() -> {
                if (gen != generation) return;
                if (!launcherResumed) {
                    saveResult("Ritorno al launcher bloccato dal firmware (apertura da "
                            + "background non consentita): premi Home sull'autoradio. "
                            + "Con il permesso «sopra le altre app» il ritorno è più "
                            + "affidabile.");
                    notifyListener();
                }
            }, VERIFY_MS);
        }
        notifyListener();
    }

    /** Tasto Torna sulla piccola indicazione: torna subito e non ricommutta. */
    private void returnNowFromOverlay() {
        suppressUntilStop = phonePlaying;
        finishReturn(true);
    }

    // ------------------------------------------------------------------ volume telefono

    private AudioManager audioManager() {
        try {
            return (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Alza STREAM_MUSIC all'85% del massimo (mai abbassarlo sotto il livello
     * scelto dall'utente) per compensare il calo di guadagno della sorgente
     * Bluetooth. Solo il proprietario del claim chiama questa funzione.
     */
    private void applyPhoneVolume() {
        if (volumeApplied) return; // vocali consecutivi: niente oscillazioni
        AudioManager audio = audioManager();
        if (audio == null) return;
        try {
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (max <= 0) return;
            int current = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            int target = Math.max(current, (max * VOLUME_PERCENT + 99) / 100);
            savedVolume = current;
            volumeMax = max;
            try {
                wasMuted = audio.isStreamMute(AudioManager.STREAM_MUSIC);
            } catch (Exception e) {
                wasMuted = false;
            }
            manualVolumeAdopted = false;
            volumeAppliedAt = SystemClock.elapsedRealtime();
            // Salvataggio su disco PRIMA di toccare il volume: se l'app viene
            // chiusa a meta' vocale, al prossimo avvio si ripristina.
            prefs.edit().putInt(K_VOL_SAVED, savedVolume)
                    .putInt(K_VOL_APPLIED, target)
                    .putBoolean(K_VOL_MUTED, wasMuted).commit();
            if (wasMuted) {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_UNMUTE, 0);
            }
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            appliedVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            volumeApplied = true;
            saveVolumeDiag("prima " + savedVolume + "/" + max
                    + ", durante l'audio telefono " + appliedVolume + "/" + max
                    + " (richiesto " + target + "/" + max + ")"
                    + (appliedVolume < target
                            ? ": l'autoradio ha tenuto un livello più basso "
                                    + "di quello richiesto"
                            : ""));
            // Il firmware puo' riabbassare il volume appena la sorgente
            // Bluetooth si apre: riapplico nei primi istanti (vedi guard).
            handler.removeCallbacks(volumeGuardRunnable);
            handler.postDelayed(volumeGuardRunnable, VOLUME_GUARD_MS);
            handler.postDelayed(volumeGuardRunnable, VOLUME_SETTLE_MS);
        } catch (Exception e) {
            volumeApplied = false;
            saveVolumeDiag("gestione volume non riuscita: " + describe(e));
        }
    }

    /** Cambio volume a mano durante il vocale: lo adotto, non lo contrasto. */
    private void checkManualVolume() {
        if (!volumeApplied || manualVolumeAdopted) return;
        if (SystemClock.elapsedRealtime() - volumeAppliedAt <= VOLUME_SETTLE_MS) return;
        AudioManager audio = audioManager();
        if (audio == null) return;
        try {
            int current = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (current != appliedVolume) adoptManualVolume(current);
        } catch (Exception ignored) {
            // Lettura volume rifiutata dal firmware.
        }
    }

    private void adoptManualVolume(int current) {
        manualVolumeAdopted = true;
        savedVolume = current;
        appliedVolume = current;
        prefs.edit().putInt(K_VOL_SAVED, current)
                .putInt(K_VOL_APPLIED, current).commit();
        saveVolumeDiag("volume cambiato a mano durante l'audio telefono: "
                + "lasciato a " + current + "/" + volumeMax
                + ", non viene contrastato né annullato");
        notifyListener();
    }

    /** Ripristina esattamente il volume precedente (se non cambiato a mano). */
    private void restorePhoneVolume(String reason) {
        handler.removeCallbacks(volumeGuardRunnable);
        if (!volumeApplied) return;
        volumeApplied = false;
        AudioManager audio = audioManager();
        try {
            if (audio != null && savedVolume >= 0) {
                int current = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                boolean settled = SystemClock.elapsedRealtime() - volumeAppliedAt
                        > VOLUME_SETTLE_MS;
                if (!manualVolumeAdopted && settled && current != appliedVolume) {
                    saveVolumeDiag("volume lasciato a " + current + "/" + volumeMax
                            + " (cambiato a mano durante l'audio telefono)");
                } else {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, savedVolume, 0);
                    if (wasMuted) {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                                AudioManager.ADJUST_MUTE, 0);
                    }
                    int readback = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                    saveVolumeDiag("volume ripristinato a " + readback + "/" + volumeMax
                            + " (era " + savedVolume + "/" + volumeMax
                            + " prima del vocale, durante " + appliedVolume + "/"
                            + volumeMax + "; " + reason + ")");
                }
            }
        } catch (Exception e) {
            saveVolumeDiag("ripristino volume non riuscito: " + describe(e));
        }
        savedVolume = -1;
        appliedVolume = -1;
        manualVolumeAdopted = false;
        wasMuted = false;
        prefs.edit().remove(K_VOL_SAVED).remove(K_VOL_APPLIED)
                .remove(K_VOL_MUTED).commit();
    }

    /** App chiusa/sospesa a meta' vocale: al riavvio il volume torna a posto. */
    private void restorePendingVolumeOnInit() {
        if (!prefs.contains(K_VOL_SAVED)) return;
        int saved = prefs.getInt(K_VOL_SAVED, -1);
        boolean muted = prefs.getBoolean(K_VOL_MUTED, false);
        prefs.edit().remove(K_VOL_SAVED).remove(K_VOL_APPLIED)
                .remove(K_VOL_MUTED).commit();
        AudioManager audio = audioManager();
        if (audio == null) return;
        try {
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (saved >= 0 && saved <= max) {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0);
                if (muted) {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                            AudioManager.ADJUST_MUTE, 0);
                }
                saveVolumeDiag("volume ripristinato all'avvio a " + saved + "/" + max
                        + " (app chiusa durante un audio telefono)");
            }
        } catch (Exception ignored) {
            // Ripristino rifiutato dal firmware: resta la diagnostica precedente.
        }
    }

    private void saveVolumeDiag(String text) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.ITALY).format(new Date());
        volumeDiag = time + " — " + text;
        prefs.edit().putString(K_VOLUME, volumeDiag).commit();
    }

    // ------------------------------------------------------------------ anti-conflitto

    private void broadcastClaim(String state) {
        try {
            Intent intent = new Intent(ACTION_CLAIM);
            intent.putExtra(EXTRA_OWNER, appContext.getPackageName());
            intent.putExtra(EXTRA_STATE, state);
            intent.putExtra(EXTRA_EXPIRES_AT,
                    SystemClock.elapsedRealtime() + CLAIM_TTL_MS);
            intent.putExtra(EXTRA_FOREGROUND, launcherResumed);
            appContext.sendBroadcast(intent);
        } catch (Exception ignored) {
            // Senza broadcast l'altra app potrebbe commutare anche lei sulla
            // stessa sorgente: fastidioso ma non un loop.
        }
    }

    private void onOtherClaim(Intent intent) {
        String owner = intent.getStringExtra(EXTRA_OWNER);
        if (owner == null || owner.equals(appContext.getPackageName())) return;
        String state = intent.getStringExtra(EXTRA_STATE);
        if (STATE_RELEASE.equals(state)) {
            if (owner.equals(otherClaimOwner)) {
                otherClaimOwner = null;
                otherClaimExpiresAt = 0L;
            }
            return;
        }
        if (!STATE_CLAIM.equals(state)) return;
        otherClaimOwner = owner;
        otherClaimExpiresAt = intent.getLongExtra(EXTRA_EXPIRES_AT,
                SystemClock.elapsedRealtime() + CLAIM_TTL_MS);
        if (claimPending) {
            // L'altra app (in primo piano, o il launcher) ha rivendicato prima.
            handler.removeCallbacks(claimRunnable);
            claimPending = false;
            saveResult("Audio telefono gestito dall'altra app CP (" + owner
                    + "): qui non commuto, niente doppio cambio sorgente.");
            notifyListener();
        }
        // Se abbiamo gia' commutato noi, il primo claim vince: si ignora.
    }

    private boolean otherClaimActive() {
        return otherClaimOwner != null
                && SystemClock.elapsedRealtime() < otherClaimExpiresAt;
    }

    // ------------------------------------------------------------------ sorgente Bluetooth

    /**
     * Individua l'app/sorgente Bluetooth audio a runtime e aggiorna la
     * descrizione per la diagnostica. Ordine: app Musica BT configurata se
     * chiaramente Bluetooth, pacchetti BT noti, ricerca per nome/pacchetto,
     * app Musica BT configurata comunque sia.
     */
    private ComponentName resolveTarget() {
        Prefs launcherPrefs = new Prefs(appContext);
        ComponentName configured = ComponentName.unflattenFromString(
                launcherPrefs.musicTarget() == null ? "" : launcherPrefs.musicTarget());
        if (configured != null && isInstalled(configured)
                && looksBluetooth(configured)) {
            return rememberTarget(configured, "app Musica BT configurata");
        }
        for (String pkg : KNOWN_BT_PACKAGES) {
            if (pkg.equals(appContext.getPackageName())) continue;
            ComponentName found = launcherComponentOf(pkg);
            if (found != null) return rememberTarget(found, "app Bluetooth di sistema");
        }
        ComponentName searched = searchBluetoothApp();
        if (searched != null) return rememberTarget(searched, "app Bluetooth trovata");
        if (configured != null && isInstalled(configured)) {
            return rememberTarget(configured, "app Musica BT configurata");
        }
        targetDescription = null;
        prefs.edit().remove(K_TARGET).commit();
        return null;
    }

    private ComponentName rememberTarget(ComponentName target, String how) {
        targetDescription = describeComponent(target) + " (" + how + ")";
        prefs.edit().putString(K_TARGET, targetDescription).commit();
        return target;
    }

    private String describeComponent(ComponentName component) {
        String label = LauncherActions.appLabel(appContext, component.flattenToString());
        return (label.isEmpty() ? component.getPackageName() : label)
                + " [" + component.getPackageName() + "]";
    }

    private boolean looksBluetooth(ComponentName component) {
        if (isBluetoothPackage(component.getPackageName())) return true;
        String label = LauncherActions.appLabel(appContext, component.flattenToString())
                .toLowerCase(Locale.ROOT);
        return label.contains("bluetooth") || label.contains("musica bt")
                || label.contains("bt music") || label.equals("bt");
    }

    private boolean isInstalled(ComponentName component) {
        try {
            appContext.getPackageManager().getActivityInfo(component, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private ComponentName launcherComponentOf(String pkg) {
        try {
            Intent intent = appContext.getPackageManager().getLaunchIntentForPackage(pkg);
            return intent == null ? null : intent.getComponent();
        } catch (Exception e) {
            return null;
        }
    }

    private ComponentName searchBluetoothApp() {
        try {
            Intent probe = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> launchers =
                    appContext.getPackageManager().queryIntentActivities(probe, 0);
            for (ResolveInfo info : launchers) {
                if (info.activityInfo == null) continue;
                String pkg = info.activityInfo.packageName;
                if (pkg == null || pkg.equals(appContext.getPackageName())
                        || pkg.contains("carplayer") || pkg.contains("carlauncher")
                        || pkg.equals("com.android.settings")) {
                    continue;
                }
                ComponentName component = new ComponentName(pkg, info.activityInfo.name);
                if (looksBluetooth(component)) return component;
            }
        } catch (Exception ignored) {
            // Query bloccata dal firmware: restano pacchetti noti e app configurata.
        }
        return null;
    }

    private boolean launchComponent(ComponentName component) {
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_LAUNCHER);
            intent.setComponent(component);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            appContext.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ overlay messaggio vocale

    /**
     * Overlay a schermo intero che nasconde l'app Bluetooth originale durante
     * l'audio telefono: titolo grande dai metadati della sessione media
     * Bluetooth se disponibili, altrimenti "Messaggio vocale in riproduzione"
     * con sottotitolo "Audio telefono" (l'app di provenienza non e'
     * distinguibile e non viene inventata), equalizzatore animato e tasto
     * grande Torna. Solo il proprietario del claim lo mostra. Se e' gia'
     * visibile aggiorna solo i testi (vocali consecutivi senza oscillazioni).
     * Senza permesso overlay: nessun crash, comportamento di prima.
     */
    private boolean showOverlay() {
        if (overlayRoot != null) {
            updateOverlayTexts();
            return true;
        }
        overlayError = null;
        if (!overlayPermissionGranted()) return false;
        try {
            LinearLayout root = new LinearLayout(appContext);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER);
            // Opaco, stesso colore scuro della vecchia pillola: l'app
            // Bluetooth sotto non si deve vedere.
            root.setBackgroundColor(0xFF1B2432);
            root.setPadding(Ui.dp(appContext, 40), Ui.dp(appContext, 32),
                    Ui.dp(appContext, 40), Ui.dp(appContext, 32));

            overlayTitle = Ui.text(appContext, "", 44f, 0xFFF4F7FB,
                    Ui.displayBold(appContext));
            overlayTitle.setGravity(Gravity.CENTER);
            overlayTitle.setMaxLines(3);
            overlayTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            root.addView(overlayTitle, centeredLp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0));

            overlaySubtitle = Ui.text(appContext, "", 24f, 0xFFBEC8D8,
                    Ui.medium(appContext));
            overlaySubtitle.setGravity(Gravity.CENTER);
            overlaySubtitle.setMaxLines(2);
            overlaySubtitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            root.addView(overlaySubtitle, centeredLp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 8));

            overlayEq = new EqBarsView(appContext);
            root.addView(overlayEq, centeredLp(Ui.dp(appContext, 240),
                    Ui.dp(appContext, 84), 26));

            TextView back = Ui.text(appContext,
                    overlayString(R.string.bt_overlay_return), 24f, 0xFF141C28,
                    Ui.displayBold(appContext));
            back.setGravity(Gravity.CENTER);
            back.setPadding(Ui.dp(appContext, 56), Ui.dp(appContext, 16),
                    Ui.dp(appContext, 56), Ui.dp(appContext, 16));
            back.setBackground(Ui.shape(0xFFF4F7FB, 999f, appContext, 0, 0));
            back.setClickable(true);
            back.setOnClickListener(v -> returnNowFromOverlay());
            root.addView(back, centeredLp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 30));

            updateOverlayTexts();

            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    Build.VERSION.SDK_INT >= 26
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE,
                    // NOT_FOCUSABLE: i tasti volume dell'autoradio restano liberi.
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.CENTER;
            WindowManager windows = (WindowManager)
                    appContext.getSystemService(Context.WINDOW_SERVICE);
            if (windows == null) {
                overlayError = "WindowManager non disponibile";
                clearOverlayRefs();
                return false;
            }
            windows.addView(root, params);
            overlayRoot = root;
            overlayEq.start();
            return true;
        } catch (Exception e) {
            // Diagnostica onesta: il chiamante la mette nell'esito mostrato
            // nelle impostazioni, nessun falso successo.
            overlayError = "il sistema ha rifiutato l'overlay (" + describe(e) + ")";
            // Se addView era gia' riuscito, non lasciare la vista appesa.
            removeOverlay();
            return false;
        }
    }

    private LinearLayout.LayoutParams centeredLp(int width, int height, int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(width, height);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = Ui.dp(appContext, topMarginDp);
        return lp;
    }

    /** Testi dell'overlay dai metadati Bluetooth, o generici se non ci sono. */
    private void updateOverlayTexts() {
        if (overlayTitle == null || overlaySubtitle == null) return;
        String title = null;
        String artist = null;
        // Preferisce la sessione in riproduzione con un titolo; in ripiego
        // qualsiasi sessione Bluetooth con un titolo.
        for (int pass = 0; pass < 2 && title == null; pass++) {
            for (MediaController controller : watchedSessions.values()) {
                if (controller == null) continue;
                try {
                    if (pass == 0) {
                        PlaybackState state = controller.getPlaybackState();
                        if (state == null
                                || (state.getState() != PlaybackState.STATE_PLAYING
                                        && state.getState() != PlaybackState.STATE_BUFFERING)) {
                            continue;
                        }
                    }
                    MediaMetadata metadata = controller.getMetadata();
                    if (metadata == null) continue;
                    String candidate = trimToNull(
                            metadata.getString(MediaMetadata.METADATA_KEY_TITLE));
                    if (candidate == null) continue;
                    title = candidate;
                    artist = trimToNull(
                            metadata.getString(MediaMetadata.METADATA_KEY_ARTIST));
                    break;
                } catch (Exception ignored) {
                    // Sessione morta o metadati rifiutati: si prova la prossima.
                }
            }
        }
        if (title != null) {
            overlayTitle.setText(title);
            overlaySubtitle.setText(artist != null ? artist
                    : overlayString(R.string.bt_overlay_subtitle));
        } else {
            overlayTitle.setText(overlayString(R.string.bt_overlay_generic_title));
            overlaySubtitle.setText(overlayString(R.string.bt_overlay_subtitle));
        }
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** Stringa nella lingua dell'app (activity agganciata), ripiego sul sistema. */
    private String overlayString(int resId) {
        Activity activity = activityRef.get();
        Context context = activity != null ? activity : appContext;
        try {
            return context.getString(resId);
        } catch (Exception e) {
            return appContext.getString(resId);
        }
    }

    private void clearOverlayRefs() {
        if (overlayEq != null) overlayEq.stop();
        overlayRoot = null;
        overlayTitle = null;
        overlaySubtitle = null;
        overlayEq = null;
    }

    /**
     * Rimozione garantita dell'overlay (e stop dell'animazione): chiamata a
     * fine audio/ritorno (finishReturn), ritorno manuale al launcher,
     * interruttore spento e chiamata in corso. Mai appeso.
     */
    private void removeOverlay() {
        if (overlayRoot == null) {
            clearOverlayRefs();
            return;
        }
        View root = overlayRoot;
        clearOverlayRefs();
        try {
            WindowManager windows = (WindowManager)
                    appContext.getSystemService(Context.WINDOW_SERVICE);
            if (windows != null) windows.removeView(root);
        } catch (Exception ignored) {
            // Gia' rimossa dal sistema.
        }
    }

    /**
     * Equalizzatore leggero: 7 barre ridisegnate ogni 120 ms con postDelayed
     * solo mentre l'overlay e' visibile. Niente thread: stop garantito alla
     * rimozione e in onDetachedFromWindow.
     */
    private static final class EqBarsView extends View implements Runnable {
        private static final int BARS = 7;
        private static final long FRAME_MS = 120L;
        private static final int[] COLORS = {
                0xFF8ECBFF, 0xFFB7DCFF, 0xFFF4F7FB, 0xFFFFFFFF,
                0xFFF4F7FB, 0xFFB7DCFF, 0xFF8ECBFF
        };

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float phase;
        private boolean running;

        EqBarsView(Context context) {
            super(context);
        }

        void start() {
            if (running) return;
            running = true;
            removeCallbacks(this);
            post(this);
        }

        void stop() {
            running = false;
            removeCallbacks(this);
        }

        @Override
        public void run() {
            if (!running) return;
            phase += 0.55f;
            invalidate();
            postDelayed(this, FRAME_MS);
        }

        @Override
        protected void onDetachedFromWindow() {
            stop();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) return;
            float slot = width / (float) BARS;
            float barWidth = slot * 0.45f;
            float centerY = height / 2f;
            for (int i = 0; i < BARS; i++) {
                double level = 0.25 + 0.75 * Math.abs(Math.sin(phase + i * 0.9));
                float barHeight = (float) (height * level);
                float left = i * slot + (slot - barWidth) / 2f;
                paint.setColor(COLORS[i]);
                canvas.drawRoundRect(left, centerY - barHeight / 2f,
                        left + barWidth, centerY + barHeight / 2f,
                        barWidth / 2f, barWidth / 2f, paint);
            }
        }
    }

    // ------------------------------------------------------------------ utilita'

    /** Chiamata HFP attiva: modo audio in chiamata o stato telefonico non libero. */
    private boolean callActive() {
        try {
            AudioManager audio = (AudioManager)
                    appContext.getSystemService(Context.AUDIO_SERVICE);
            if (audio != null && audio.getMode() == AudioManager.MODE_IN_CALL) return true;
        } catch (Exception ignored) {
            // Si prova con lo stato telefonico.
        }
        try {
            TelephonyManager telephony = (TelephonyManager)
                    appContext.getSystemService(Context.TELEPHONY_SERVICE);
            return telephony != null
                    && telephony.getCallState() != TelephonyManager.CALL_STATE_IDLE;
        } catch (Exception e) {
            // Senza permesso Telefono o senza telefonia: vale il modo audio.
            return false;
        }
    }

    private void saveEvent(String event) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.ITALY).format(new Date());
        lastEvent = time + " — " + event;
        prefs.edit().putString(K_LAST_EVENT, lastEvent).commit();
    }

    private void saveResult(String result) {
        lastResult = result;
        SharedPreferences.Editor editor = prefs.edit();
        if (result == null) editor.remove(K_LAST_RESULT);
        else editor.putString(K_LAST_RESULT, result);
        editor.commit();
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

    private static int profileConstant(String fieldName, int fallback) {
        try {
            Field field = BluetoothProfile.class.getField(fieldName);
            return field.getInt(null);
        } catch (Exception e) {
            return fallback;
        }
    }

    private List<BluetoothDevice> connectedDevices(Object proxy) {
        Attempt attempt = call(proxy, "getConnectedDevices");
        if (attempt.ok && attempt.value instanceof List) {
            List<BluetoothDevice> result = new ArrayList<>();
            for (Object item : (List<?>) attempt.value) {
                if (item instanceof BluetoothDevice) result.add((BluetoothDevice) item);
            }
            return result;
        }
        return new ArrayList<>();
    }

    private static final class Attempt {
        final boolean ok;
        final Object value;
        final String error;

        Attempt(boolean ok, Object value, String error) {
            this.ok = ok;
            this.value = value;
            this.error = error;
        }
    }

    /** Chiama un metodo (anche nascosto) del proxy profilo: argomenti BluetoothDevice o nessuno. */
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

    private void remember(Activity activity) {
        if (activity != null) activityRef = new WeakReference<>(activity);
    }

    private void notifyListener() {
        Listener current = listener;
        if (current != null) handler.post(current::onBtAudioStateChanged);
    }

    private void toast(String message) {
        handler.post(() -> Toast.makeText(appContext, message, Toast.LENGTH_LONG).show());
    }
}
