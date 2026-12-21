package com.carlaunchercp;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.os.Bundle;

/**
 * Asks once, on the first screen, for the notification access that the titles need.
 *
 * <p>Android does not grant that permission from inside an app: it only opens the system screen
 * where the driver flips the switch. The dialog explains it before sending them there, so the
 * header stops showing just the name of the app that is playing. It is shown on the first
 * resume and never again; the same access can be asked for later by tapping the header.</p>
 */
public class LauncherApp extends Application implements Application.ActivityLifecycleCallbacks {

    @Override
    public void onCreate() {
        super.onCreate();
        registerActivityLifecycleCallbacks(this);
        // "Audio telefono nelle casse": l'ascolto parte col processo, cosi'
        // funziona anche se il launcher non e' la schermata in primo piano.
        BtAudio.get(this).start(null);
        // Allinea gli interruttori condivisi con CarPlayer.
        SyncCP.reconcileAsync(this, true);
    }

    @Override
    public void onActivityResumed(Activity activity) {
        if (!(activity instanceof MainActivity) || activity.isFinishing()) return;
        Prefs prefs = new Prefs(this);
        if (prefs.notifPrompted() || NowPlaying.hasAccess(this)) return;
        prefs.setNotifPrompted(true);
        new AlertDialog.Builder(activity)
                .setTitle(R.string.now_playing)
                .setMessage(R.string.now_playing_hint)
                .setPositiveButton(R.string.system_settings,
                        (dialog, which) -> NowPlaying.requestAccess(activity))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
    }

    @Override
    public void onActivityStarted(Activity activity) {
    }

    @Override
    public void onActivityPaused(Activity activity) {
    }

    @Override
    public void onActivityStopped(Activity activity) {
    }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
    }

    @Override
    public void onActivityDestroyed(Activity activity) {
    }
}
