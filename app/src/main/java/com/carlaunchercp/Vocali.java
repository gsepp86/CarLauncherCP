package com.carlaunchercp;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Interruttore persistente "Disattiva chiamate (solo musica Bluetooth)" delle
 * impostazioni: scollega solo il profilo vivavoce (HFP) verso il telefono,
 * lasciando attivo l'audio media (A2DP). Cosi' i vocali WhatsApp usano
 * microfono e altoparlante del telefono invece del vivavoce mono
 * dell'autoradio, che dalle impostazioni non permette di disattivare HFP.
 *
 * <p>Niente tasto in home, niente pannello sopra le altre app, niente timer:
 * la scelta resta finche' l'utente non la cambia nelle impostazioni. Se il
 * telefono non e' collegato quando la attiva, la preferenza viene salvata e
 * applicata al collegamento (ricevitore ACL). Viene riapplicata anche
 * all'avvio dell'app se la preferenza locale e' attiva.</p>
 *
 * <p>Anti-conflitto con l'altra app CP (CarPlayer): il vivavoce viene
 * riattivato SOLO quando l'utente spegne questo interruttore (o completa uno
 * spegnimento esplicito rimasto pendente perche' il Bluetooth era spento).
 * Mai perche' la preferenza locale risulta spenta: potrebbe averlo
 * disattivato l'altra app, e le due app non devono combattere.</p>
 *
 * <p>L'autoradio e' il lato ricevente: il profilo giusto e' HEADSET_CLIENT
 * (BluetoothHfpClient), con ripiego su HEADSET se il firmware espone solo
 * quello. Costanti e metodi nascosti (setConnectionPolicy/connect/disconnect)
 * sono raggiunti via reflection, leggendo i valori reali dai campi di
 * BluetoothProfile invece di indovinarli. La sola disconnect non basta: senza
 * policy FORBIDDEN il sistema ricollega subito il vivavoce.</p>
 *
 * <p>Il successo viene dichiarato solo dopo una verifica reale dello stato
 * del profilo (1,8 s dopo il tentativo). Se il firmware blocca le API
 * nascoste, l'interruttore torna indietro, la policy viene rimessa ALLOWED e
 * la diagnostica in italiano resta consultabile nelle impostazioni: nessun
 * popup sulla home, nessun crash, nessun finto successo.</p>
 */
public final class Vocali {

    /** Avvisato a ogni cambio di stato (le impostazioni aggiornano interruttore e testi). */
    public interface Listener {
        void onVocaliStateChanged();
    }

    /** Stato reale del vivavoce, per come risulta dall'ultima lettura. */
    private enum Real {
        UNKNOWN, HFP_CONNECTED, HFP_OFF_A2DP_ON, NO_PHONE, BT_OFF, NO_PERMISSION
    }

    /** Richiesta permesso Bluetooth: l'app ospite inoltra il risultato a questa classe. */
    static final int REQUEST_BLUETOOTH = 771;

    private static final String PERM_BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT";
    private static final long VERIFY_DELAY_MS = 1800L;
    private static final long PROXY_TIMEOUT_MS = 4000L;
    private static final long CONNECT_APPLY_DELAY_MS = 3000L;
    private static final long RETRY_DELAY_MS = 4000L;

    private static final String PREFS_FILE = "vocali";
    private static final String K_HFP_OFF = "hfp_off_persistent";
    private static final String K_PENDING_RESTORE = "hfp_restore_pending";
    private static final String K_ADDRESS = "vocali_device_address";
    private static final String K_NAME = "vocali_device_name";
    private static final String K_DIAGNOSTIC = "hfp_last_diagnostic";
    // Chiavi della vecchia modalita' temporanea (tasto VOCALI + timer 5 minuti).
    private static final String K_OLD_ACTIVE = "vocali_active";
    private static final String K_OLD_DEADLINE = "vocali_deadline";
    private static final String K_OLD_OVERLAY_ASKED = "vocali_overlay_asked";

    private static Vocali instance;

    private final Context appContext;
    private final SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private Listener listener;
    private WeakReference<Activity> activityRef = new WeakReference<>(null);
    private boolean working;
    private Real real = Real.UNKNOWN;
    private String deviceAddress;
    private String deviceName;
    private String lastDiagnostic;
    /** Valore chiesto dall'utente in attesa del permesso Bluetooth, null se nessuno. */
    private Boolean pendingPermissionDesired;

    // Proxy dei profili Bluetooth, ottenuti una volta e riusati per verifica e ripristino.
    private Object hfpProxy;
    private String hfpProxyName;
    private Object a2dpProxy;

    /**
     * Applica la preferenza quando il telefono si collega (o il Bluetooth si
     * accende). E' l'unico automatismo oltre all'avvio dell'app: niente
     * polling, solo eventi di sistema.
     */
    private final BroadcastReceiver connectionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent == null ? null : intent.getAction();
            if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                scheduleConnectionApply();
            } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
                if (preferenceEnabled() && !working) {
                    real = Real.NO_PHONE;
                    notifyListener();
                }
            } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                if (state == BluetoothAdapter.STATE_ON) {
                    scheduleConnectionApply();
                } else if (state == BluetoothAdapter.STATE_OFF && !working) {
                    real = Real.BT_OFF;
                    notifyListener();
                }
            }
        }
    };

    private Vocali(Context context) {
        appContext = context.getApplicationContext();
        prefs = appContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
        deviceAddress = prefs.getString(K_ADDRESS, null);
        deviceName = prefs.getString(K_NAME, null);
        lastDiagnostic = prefs.getString(K_DIAGNOSTIC, null);
        migrateOldTemporaryMode();
        registerConnectionReceiver();
    }

    public static synchronized Vocali get(Context context) {
        if (instance == null) instance = new Vocali(context);
        return instance;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /**
     * Migrazione dalla 1.20.0: se i vocali temporanei erano ancora attivi
     * (scadenza non passata, o ripristino fallito), diventano la nuova
     * preferenza persistente, visibile e spegnibile nelle impostazioni. Se la
     * scadenza era gia' passata si puliscono solo le vecchie chiavi, senza
     * riattivare nulla da soli (anti-conflitto con l'altra app).
     */
    private void migrateOldTemporaryMode() {
        if (!prefs.contains(K_OLD_ACTIVE)) return;
        boolean wasActive = prefs.getBoolean(K_OLD_ACTIVE, false);
        long deadline = prefs.getLong(K_OLD_DEADLINE, 0L);
        SharedPreferences.Editor editor = prefs.edit()
                .remove(K_OLD_ACTIVE)
                .remove(K_OLD_DEADLINE)
                .remove(K_OLD_OVERLAY_ASKED);
        if (wasActive && (deadline == 0L || System.currentTimeMillis() < deadline)
                && !prefs.contains(K_HFP_OFF)) {
            editor.putBoolean(K_HFP_OFF, true);
        }
        editor.commit();
    }

    private void registerConnectionReceiver() {
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
            filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                appContext.registerReceiver(connectionReceiver, filter,
                        Context.RECEIVER_EXPORTED);
            } else {
                appContext.registerReceiver(connectionReceiver, filter);
            }
        } catch (Exception ignored) {
            // Firmware strano: restano applicazione all'avvio e interruttore manuale.
        }
    }

    // ------------------------------------------------------------------ stato per le impostazioni

    /** Preferenza persistente dell'interruttore in questa app. */
    public boolean preferenceEnabled() {
        return prefs.getBoolean(K_HFP_OFF, false);
    }

    public boolean isWorking() {
        return working;
    }

    /** Ultima diagnostica in italiano, consultabile nelle impostazioni. Puo' essere null. */
    public String diagnosticText() {
        return lastDiagnostic;
    }

    /** Stato in parole chiare da mostrare sotto l'interruttore. */
    public String statusText() {
        if (working) {
            return "Stato: operazione in corso…";
        }
        boolean enabled = preferenceEnabled();
        switch (real) {
            case HFP_CONNECTED:
                return "Stato reale: vivavoce collegato"
                        + (deviceName == null ? "." : " (" + deviceName + ").")
                        + (enabled ? " L'impostazione verrà riapplicata." : "");
            case HFP_OFF_A2DP_ON:
                return enabled
                        ? "Stato: chiamate disattivate, solo musica Bluetooth"
                                + (deviceName == null ? "." : " (" + deviceName + ").")
                                + " I vocali usano il microfono del telefono."
                        : "Stato reale: vivavoce scollegato, musica Bluetooth collegata"
                                + (deviceName == null ? "." : " (" + deviceName + ").")
                                + " Potrebbe averlo disattivato un'altra app: "
                                + "spegni qui l'interruttore (NO) per riattivarlo.";
            case NO_PHONE:
                return enabled
                        ? "Stato: in attesa del telefono — l'impostazione verrà "
                                + "applicata al collegamento."
                        : "Stato reale: nessun telefono collegato.";
            case BT_OFF:
                return enabled
                        ? "Stato: in attesa del telefono — Bluetooth spento, "
                                + "l'impostazione verrà applicata al collegamento."
                        : "Stato reale: Bluetooth spento.";
            case NO_PERMISSION:
                return "Stato: permesso Bluetooth non concesso a questa app.";
            default:
                return enabled
                        ? "Stato: impostazione attiva, verifica in corso…"
                        : "Stato reale: verifica in corso…";
        }
    }

    // ------------------------------------------------------------------ azioni

    /**
     * All'avvio dell'app (e al ritorno dopo una lunga sospensione): applica la
     * preferenza se attiva, completa un ripristino esplicito rimasto pendente.
     * Se la preferenza e' spenta non tocca nulla.
     */
    public void applyOnStart(Activity activity) {
        remember(activity);
        if (working) return;
        if (preferenceEnabled()) {
            if (real == Real.HFP_OFF_A2DP_ON) return;
            applyDisconnect(activity, false, 1);
        } else if (prefs.getBoolean(K_PENDING_RESTORE, false)) {
            restoreInternal(activity, false);
        }
    }

    /** L'utente ha cambiato l'interruttore nelle impostazioni. */
    public void setEnabled(Activity activity, boolean desired) {
        remember(activity);
        if (working) {
            toast("Operazione in corso, attendi qualche secondo.");
            return;
        }
        if (!hasBluetoothPermission()) {
            pendingPermissionDesired = desired;
            try {
                activity.requestPermissions(
                        new String[]{PERM_BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH);
            } catch (Exception e) {
                pendingPermissionDesired = null;
                saveDiagnostic("Non riesco a chiedere il permesso Bluetooth.\nErrore: "
                        + describe(e));
                notifyListener();
            }
            return;
        }
        if (desired) {
            applyDisconnect(activity, true, 0);
        } else {
            // Spegnimento esplicito dell'utente: si riattiva anche se la
            // preferenza locale era gia' spenta (es. scollegato dall'altra app).
            restoreInternal(activity, true);
        }
    }

    /** L'app ospite inoltra qui onRequestPermissionsResult. True se era nostra. */
    public boolean onRequestPermissionsResult(int requestCode, int[] grantResults) {
        if (requestCode != REQUEST_BLUETOOTH) return false;
        boolean granted = grantResults != null && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        Activity activity = activity();
        Boolean desired = pendingPermissionDesired;
        pendingPermissionDesired = null;
        if (!granted) {
            real = Real.NO_PERMISSION;
            saveDiagnostic("Permesso Bluetooth negato: senza, l'app non può scollegare "
                    + "né riattivare il vivavoce.\nConcedilo da Impostazioni > App > "
                    + "questa app > Autorizzazioni, poi riprova.");
            notifyListener();
            return true;
        }
        if (desired != null && activity != null) {
            setEnabled(activity, desired);
        }
        return true;
    }

    /** Legge lo stato reale del vivavoce per mostrarlo nelle impostazioni. */
    public void refreshState() {
        if (working) return;
        if (!hasBluetoothPermission()) {
            real = Real.NO_PERMISSION;
            notifyListener();
            return;
        }
        BluetoothAdapter adapter = adapter();
        if (adapter == null || !safeIsEnabled(adapter)) {
            real = Real.BT_OFF;
            notifyListener();
            return;
        }
        acquireHfpProxy(adapter, (proxy, proxyName, error) -> {
            if (proxy == null) {
                real = Real.UNKNOWN;
                notifyListener();
                return;
            }
            List<BluetoothDevice> connected = connectedDevices(proxy);
            if (!connected.isEmpty()) {
                rememberDevice(connected.get(0));
                real = Real.HFP_CONNECTED;
                notifyListener();
                return;
            }
            acquireA2dpProxy(adapter, (a2dp, a2dpName, a2dpError) -> {
                List<BluetoothDevice> media = a2dp == null
                        ? new ArrayList<>() : connectedDevices(a2dp);
                if (!media.isEmpty()) {
                    rememberDevice(media.get(0));
                    real = Real.HFP_OFF_A2DP_ON;
                } else {
                    real = Real.NO_PHONE;
                }
                notifyListener();
            });
        });
    }

    private void scheduleConnectionApply() {
        handler.postDelayed(() -> {
            if (working) return;
            if (preferenceEnabled()) {
                if (real != Real.HFP_OFF_A2DP_ON) applyDisconnect(null, false, 3);
            } else if (prefs.getBoolean(K_PENDING_RESTORE, false)) {
                restoreInternal(null, false);
            }
        }, CONNECT_APPLY_DELAY_MS);
    }

    // ------------------------------------------------------------------ scollegamento HFP

    private void applyDisconnect(Activity activity, boolean userToggle, int retriesLeft) {
        remember(activity);
        if (working) return;
        if (!hasBluetoothPermission()) {
            real = Real.NO_PERMISSION;
            saveDiagnostic("Permesso Bluetooth mancante: l'impostazione non può essere "
                    + "applicata finché non lo concedi a questa app.");
            notifyListener();
            return;
        }
        BluetoothAdapter adapter = adapter();
        if (adapter == null || !safeIsEnabled(adapter)) {
            // Bluetooth spento: come il telefono assente, si salva e si aspetta.
            savePreference(true);
            real = Real.BT_OFF;
            notifyListener();
            if (userToggle) {
                toast("Impostazione salvata: verrà applicata quando il telefono "
                        + "si collega.");
            }
            return;
        }
        working = true;
        notifyListener();
        acquireHfpProxy(adapter, (proxy, proxyName, error) -> {
            if (proxy == null) {
                failDisconnect(userToggle, null, -1, -1,
                        "Profilo vivavoce non disponibile.\n" + error);
                return;
            }
            List<BluetoothDevice> devices = connectedDevices(proxy);
            if (!devices.isEmpty()) {
                disconnectDevice(userToggle, proxy, proxyName, devices.get(0));
            } else {
                checkAlreadyDisconnected(userToggle, retriesLeft, adapter, proxy, proxyName);
            }
        });
    }

    private void disconnectDevice(boolean userToggle, Object proxy, String proxyName,
                                  BluetoothDevice device) {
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
                String warning = policy.ok && !Boolean.FALSE.equals(policy.value)
                        ? null
                        : "Vivavoce scollegato, ma la policy FORBIDDEN non è stata "
                                + "confermata (" + policy.describe() + "): se il sistema "
                                + "lo ricollega, l'impostazione verrà riapplicata "
                                + "all'avvio e al collegamento del telefono.";
                succeedDisconnect(userToggle, device, warning);
            } else {
                // Non lasciare la policy vietata se il vivavoce e' rimasto attivo:
                // altrimenti non si ricollegherebbe piu' da solo.
                call(proxy, "setConnectionPolicy", device,
                        profileConstant("CONNECTION_POLICY_ALLOWED", 100));
                failDisconnect(userToggle, device, before, after,
                        "Il sistema non ha scollegato il vivavoce (" + proxyName + ").\n"
                                + log
                                + "\n\nProbabile blocco delle API nascoste da parte del "
                                + "firmware: serve un permesso di sistema che un'app "
                                + "normale non ha. L'audio media non è stato toccato "
                                + "e la policy è stata rimessa ALLOWED.");
            }
        }, VERIFY_DELAY_MS);
    }

    private void checkAlreadyDisconnected(boolean userToggle, int retriesLeft,
                                          BluetoothAdapter adapter, Object hfpProxy,
                                          String hfpProxyName) {
        acquireA2dpProxy(adapter, (proxy, proxyName, error) -> {
            BluetoothDevice phone = null;
            if (proxy != null) {
                List<BluetoothDevice> devices = connectedDevices(proxy);
                if (!devices.isEmpty()) phone = devices.get(0);
            }
            if (phone != null) {
                // Vivavoce gia' scollegato, audio media collegato: si fissa la
                // policy FORBIDDEN perche' resti scollegato, poi si verifica.
                final BluetoothDevice device = phone;
                Attempt policy = call(hfpProxy, "setConnectionPolicy", device,
                        profileConstant("CONNECTION_POLICY_FORBIDDEN", 101));
                handler.postDelayed(() -> {
                    int after = connectionState(hfpProxy, device);
                    if (after == profileConstant("STATE_DISCONNECTED", 0)) {
                        String warning = policy.ok && !Boolean.FALSE.equals(policy.value)
                                ? null
                                : "Vivavoce già scollegato, ma la policy FORBIDDEN non è "
                                        + "stata confermata (" + policy.describe()
                                        + "): se il sistema lo ricollega, "
                                        + "l'impostazione verrà riapplicata all'avvio "
                                        + "e al collegamento del telefono.";
                        succeedDisconnect(userToggle, device, warning);
                    } else {
                        disconnectDevice(userToggle, hfpProxy, hfpProxyName, device);
                    }
                }, VERIFY_DELAY_MS);
            } else if (retriesLeft > 0) {
                // Il telefono si sta collegando: il vivavoce puo' arrivare dopo
                // l'audio media. Qualche riprova spaziata, poi si resta in attesa.
                working = false;
                real = Real.NO_PHONE;
                notifyListener();
                handler.postDelayed(() -> {
                    if (preferenceEnabled() && !working
                            && real != Real.HFP_OFF_A2DP_ON) {
                        applyDisconnect(null, false, retriesLeft - 1);
                    }
                }, RETRY_DELAY_MS);
            } else {
                // Nessun telefono: preferenza salvata, applicata al collegamento.
                working = false;
                savePreference(true);
                real = Real.NO_PHONE;
                notifyListener();
                if (userToggle) {
                    toast("Impostazione salvata: in attesa del telefono, verrà "
                            + "applicata al collegamento.");
                }
            }
        });
    }

    private void succeedDisconnect(boolean userToggle, BluetoothDevice device, String warning) {
        working = false;
        savePreference(true);
        prefs.edit().putBoolean(K_PENDING_RESTORE, false).commit();
        rememberDevice(device);
        real = Real.HFP_OFF_A2DP_ON;
        saveDiagnostic(warning);
        notifyListener();
        if (userToggle) {
            toast("Chiamate disattivate: solo musica Bluetooth. "
                    + "I vocali usano il microfono del telefono.");
        }
    }

    private void failDisconnect(boolean userToggle, BluetoothDevice device,
                                int before, int after, String detail) {
        working = false;
        if (userToggle) {
            // Bloccato dal sistema: l'interruttore torna indietro.
            savePreference(false);
        }
        // Se era un'applicazione automatica (avvio/collegamento) la preferenza
        // resta attiva e la diagnostica spiega perche' non e' riuscita.
        real = after == profileConstant("STATE_CONNECTED", 2)
                ? Real.HFP_CONNECTED : Real.UNKNOWN;
        StringBuilder text = new StringBuilder();
        if (device != null) text.append("Telefono: ").append(safeName(device)).append('\n');
        if (before >= 0) {
            text.append("Stato vivavoce prima: ").append(stateName(before)).append('\n');
        }
        if (after >= 0) {
            text.append("Stato vivavoce dopo: ").append(stateName(after)).append('\n');
        }
        text.append(detail);
        saveDiagnostic(text.toString());
        notifyListener();
        if (userToggle) {
            toast("Non riuscito: il sistema ha bloccato lo scollegamento. "
                    + "Diagnostica nelle impostazioni, sezione Telefono Bluetooth.");
        }
    }

    // ------------------------------------------------------------------ ripristino HFP

    /**
     * Riattiva il vivavoce. Chiamato solo per spegnimento esplicito
     * dell'interruttore o per completare uno spegnimento esplicito rimasto
     * pendente (Bluetooth spento): mai perche' la preferenza risulta spenta.
     */
    private void restoreInternal(Activity activity, boolean userToggle) {
        remember(activity);
        if (working) return;
        if (!hasBluetoothPermission()) {
            real = Real.NO_PERMISSION;
            saveDiagnostic("Permesso Bluetooth mancante: il vivavoce non può essere "
                    + "riattivato finché non lo concedi a questa app.");
            notifyListener();
            return;
        }
        BluetoothAdapter adapter = adapter();
        if (adapter == null || !safeIsEnabled(adapter)) {
            // Spegnimento esplicito col Bluetooth spento: preferenza spenta
            // subito, policy ALLOWED applicata appena il Bluetooth si accende.
            savePreference(false);
            prefs.edit().putBoolean(K_PENDING_RESTORE, true).commit();
            real = Real.BT_OFF;
            notifyListener();
            if (userToggle) {
                toast("Vivavoce verrà riattivato quando il Bluetooth si accende.");
            }
            return;
        }
        working = true;
        notifyListener();
        acquireHfpProxy(adapter, (proxy, proxyName, error) -> {
            if (proxy == null) {
                failRestore(userToggle, null, -1, -1,
                        "Profilo vivavoce non disponibile.\n" + error);
                return;
            }
            List<BluetoothDevice> connected = connectedDevices(proxy);
            if (!connected.isEmpty()) {
                succeedRestore(userToggle, connected.get(0), true);
                return;
            }
            acquireA2dpProxy(adapter, (a2dp, a2dpName, a2dpError) -> {
                BluetoothDevice phone = null;
                if (a2dp != null) {
                    List<BluetoothDevice> media = connectedDevices(a2dp);
                    if (!media.isEmpty()) phone = media.get(0);
                }
                boolean phonePresent = phone != null;
                if (phone == null) phone = knownDevice(adapter);
                if (phone == null) {
                    // Nessun telefono noto: niente su cui mettere la policy.
                    working = false;
                    savePreference(false);
                    prefs.edit().putBoolean(K_PENDING_RESTORE, false).commit();
                    real = Real.NO_PHONE;
                    saveDiagnostic("Vivavoce consentito, ma nessun telefono noto a cui "
                            + "applicare la policy: se il telefono non si ricollega in "
                            + "vivavoce, collegalo dalle impostazioni Bluetooth "
                            + "dell'autoradio.");
                    notifyListener();
                    if (userToggle) toast("Chiamate riattivate.");
                    return;
                }
                restoreDevice(userToggle, proxy, proxyName, phone, phonePresent);
            });
        });
    }

    private void restoreDevice(boolean userToggle, Object proxy, String proxyName,
                               BluetoothDevice device, boolean phonePresent) {
        int before = connectionState(proxy, device);
        StringBuilder log = new StringBuilder();
        Attempt policy = call(proxy, "setConnectionPolicy", device,
                profileConstant("CONNECTION_POLICY_ALLOWED", 100));
        log.append("Policy ALLOWED: ").append(policy.describe());
        if (!phonePresent) {
            // Telefono assente: la policy ALLOWED e' la parte che conta, il
            // collegamento avverra' quando il telefono torna presente.
            if (policy.ok && !Boolean.FALSE.equals(policy.value)) {
                working = false;
                savePreference(false);
                prefs.edit().putBoolean(K_PENDING_RESTORE, false).commit();
                rememberDevice(device);
                real = Real.NO_PHONE;
                saveDiagnostic(null);
                notifyListener();
                if (userToggle) {
                    toast("Chiamate riattivate: il vivavoce si collegherà "
                            + "quando il telefono è presente.");
                }
            } else {
                failRestore(userToggle, device, before, before,
                        "Il sistema non ha accettato la policy ALLOWED (" + proxyName
                                + ").\n" + log);
            }
            return;
        }
        Attempt connect = call(proxy, "connect", device);
        log.append("\nConnect: ").append(connect.describe());
        handler.postDelayed(() -> verifyRestore(userToggle, proxy, proxyName, device,
                before, log.toString(), true), VERIFY_DELAY_MS);
    }

    private void verifyRestore(boolean userToggle, Object proxy, String proxyName,
                               BluetoothDevice device, int before, String log, boolean retry) {
        int after = connectionState(proxy, device);
        if (after == profileConstant("STATE_CONNECTED", 2)) {
            succeedRestore(userToggle, device, false);
            return;
        }
        if (retry && after == profileConstant("STATE_CONNECTING", 1)) {
            handler.postDelayed(() -> verifyRestore(userToggle, proxy, proxyName, device,
                    before, log, false), 2000L);
            return;
        }
        failRestore(userToggle, device, before, after,
                "Il vivavoce non si è ricollegato (" + proxyName + ").\n" + log
                        + "\n\nLa policy è ALLOWED, quindi il sistema può ricollegarlo "
                        + "da solo; in caso contrario ricollega il telefono dalle "
                        + "impostazioni Bluetooth dell'autoradio, poi riprova a "
                        + "spegnere l'interruttore.");
    }

    private void succeedRestore(boolean userToggle, BluetoothDevice device,
                                boolean alreadyConnected) {
        working = false;
        savePreference(false);
        prefs.edit().putBoolean(K_PENDING_RESTORE, false).commit();
        rememberDevice(device);
        real = Real.HFP_CONNECTED;
        saveDiagnostic(null);
        notifyListener();
        if (userToggle) {
            toast(alreadyConnected ? "Vivavoce già attivo." : "Vivavoce riattivato.");
        }
    }

    private void failRestore(boolean userToggle, BluetoothDevice device,
                             int before, int after, String detail) {
        working = false;
        if (userToggle) {
            // Riattivazione non verificata: l'interruttore torna acceso, cosi'
            // lo stato mostrato resta onesto e l'utente puo' riprovare.
            savePreference(true);
        }
        // Un ripristino pendente fallito non viene ritentato in automatico:
        // potrebbe combattere con l'altra app se nel frattempo l'ha disattivato.
        prefs.edit().putBoolean(K_PENDING_RESTORE, false).commit();
        real = after == profileConstant("STATE_DISCONNECTED", 0)
                ? Real.HFP_OFF_A2DP_ON : Real.UNKNOWN;
        StringBuilder text = new StringBuilder();
        if (device != null) text.append("Telefono: ").append(safeName(device)).append('\n');
        if (before >= 0) {
            text.append("Stato vivavoce prima: ").append(stateName(before)).append('\n');
        }
        if (after >= 0) {
            text.append("Stato vivavoce dopo: ").append(stateName(after)).append('\n');
        }
        text.append(detail);
        saveDiagnostic(text.toString());
        notifyListener();
        if (userToggle) {
            toast("Vivavoce non riattivato: diagnostica nelle impostazioni, "
                    + "sezione Telefono Bluetooth.");
        }
    }

    /** Telefono noto: quello salvato, altrimenti il primo associato. */
    private BluetoothDevice knownDevice(BluetoothAdapter adapter) {
        if (deviceAddress != null) {
            try {
                return adapter.getRemoteDevice(deviceAddress);
            } catch (Exception ignored) {
                // Indirizzo non valido: si passa ai dispositivi associati.
            }
        }
        try {
            java.util.Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null && !bonded.isEmpty()) return bonded.iterator().next();
        } catch (Exception ignored) {
            // Senza permesso o firmware strano: nessun bersaglio.
        }
        return null;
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
            callback.onProxy(a2dpProxy, "A2DP", null);
            return;
        }
        acquireProxy(adapter, "A2DP_SINK", 11, (proxy, name, error) -> {
            if (proxy != null) {
                a2dpProxy = proxy;
                callback.onProxy(proxy, name, null);
            } else {
                acquireProxy(adapter, "A2DP", BluetoothProfile.A2DP,
                        (fallback, fallbackName, fallbackError) -> {
                            if (fallback != null) a2dpProxy = fallback;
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
                if (profile == profileConstant("HEADSET_CLIENT", 16)
                        || profile == BluetoothProfile.HEADSET) {
                    hfpProxy = null;
                    hfpProxyName = null;
                }
                if (profile == profileConstant("A2DP_SINK", 11)
                        || profile == BluetoothProfile.A2DP) {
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

    private List<BluetoothDevice> connectedDevices(Object proxy) {
        Attempt attempt = call(proxy, "getConnectedDevices");
        if (attempt.ok) return deviceList(attempt.value);
        return new ArrayList<>();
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

    // ------------------------------------------------------------------ utilita'

    private void savePreference(boolean enabled) {
        // Scrittura sincrona: l'autoradio puo' spegnersi in qualsiasi momento.
        // Solo cambiamenti veri dell'utente (verificati) si timbrano e si
        // sincronizzano con CarPlayer: le riapplicazioni automatiche dello
        // stesso valore non devono far vincere un valore vecchio.
        if (enabled == preferenceEnabled()) {
            prefs.edit().putBoolean(K_HFP_OFF, enabled).commit();
        } else {
            SyncCP.recordLocalChange(appContext, SyncCP.KEY_HFP, enabled);
        }
    }

    /**
     * Valore arrivato da CarPlayer (preferenza gia' salvata dalla
     * sincronizzazione): se e' attivo applico lo scollegamento; se e'
     * spento non riattivo niente da solo, come sempre: il vivavoce lo ha
     * gia' riattivato l'app dove l'utente ha toccato l'interruttore.
     */
    public void applySynced(boolean enabled) {
        if (enabled) {
            if (!working && real != Real.HFP_OFF_A2DP_ON) {
                applyDisconnect(null, false, 1);
            }
        } else {
            prefs.edit().putBoolean(K_PENDING_RESTORE, false).commit();
        }
        notifyListener();
    }

    private void saveDiagnostic(String diagnostic) {
        lastDiagnostic = diagnostic;
        SharedPreferences.Editor editor = prefs.edit();
        if (diagnostic == null) {
            editor.remove(K_DIAGNOSTIC);
        } else {
            editor.putString(K_DIAGNOSTIC, diagnostic);
        }
        editor.commit();
    }

    private void rememberDevice(BluetoothDevice device) {
        if (device == null) return;
        deviceAddress = safeAddress(device);
        deviceName = safeName(device);
        prefs.edit()
                .putString(K_ADDRESS, deviceAddress)
                .putString(K_NAME, deviceName)
                .commit();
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
        if (current != null) handler.post(current::onVocaliStateChanged);
    }

    private void toast(String message) {
        handler.post(() -> Toast.makeText(appContext, message, Toast.LENGTH_LONG).show());
    }
}
