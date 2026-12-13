package com.carlaunchercp;

import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.widget.Toast;

/**
 * The media notification that is on screen right now, reduced to its package and the line it
 * prints: the track and the artist for a player, the station for the radio.
 *
 * <p>Android only lets an app read the metadata of another app's media session when that app is
 * a notification listener, so this class keeps what {@link NowPlayingService} has just seen.
 * Without the permission nothing is stored and the launcher simply names the audio app instead
 * of the track, which is why the header stays useful either way.</p>
 */
public final class NowPlaying {

    /** One media notification, reduced to what the header shows. */
    public static final class Snapshot {
        public final String packageName;
        public final String title;
        public final String detail;

        Snapshot(String packageName, String title, String detail) {
            this.packageName = packageName;
            this.title = title;
            this.detail = detail;
        }

        public boolean isEmpty() {
            return TextUtils.isEmpty(title) && TextUtils.isEmpty(detail);
        }

        /** "Track · Artist", or whichever of the two the player actually put in the notification. */
        public String line() {
            if (TextUtils.isEmpty(title)) return detail == null ? "" : detail;
            if (TextUtils.isEmpty(detail) || detail.equalsIgnoreCase(title)) return title;
            return title + " · " + detail;
        }
    }

    private static volatile Snapshot current;
    /** Application context the listener hands over, used to read the media sessions. */
    private static volatile Context appContext;

    private NowPlaying() {
    }

    /** Called by {@link NowPlayingService} once the permission is in place. */
    static void attach(Context context) {
        if (context != null) appContext = context.getApplicationContext();
    }

    /** Keeps a media notification posted by another app; anything else is ignored. */
    static void offer(StatusBarNotification sbn) {
        try {
            if (sbn == null) return;
            Notification notification = sbn.getNotification();
            if (!isMedia(notification)) return;
            Bundle extras = notification.extras;
            String title = string(extras, Notification.EXTRA_TITLE);
            String detail = string(extras, Notification.EXTRA_TEXT);
            if (TextUtils.isEmpty(detail)) detail = string(extras, Notification.EXTRA_SUB_TEXT);
            Snapshot snapshot = new Snapshot(sbn.getPackageName(), title, detail);
            if (snapshot.isEmpty()) return;
            current = snapshot;
            // Ricorda quale app stava riproducendo, anche se e' stata aperta fuori dal
            // launcher: e' quella che deve ripartire alla prossima accensione.
            Context context = appContext;
            if (context != null && !snapshot.packageName.equals(context.getPackageName())) {
                new Prefs(context).setLastMediaPackage(snapshot.packageName);
            }
        } catch (Exception ignored) {
            // A malformed notification must never take the launcher down.
        }
    }

    /** The notification is gone: that app is not playing any more. */
    static void remove(String packageName) {
        Snapshot snapshot = current;
        if (snapshot != null && snapshot.packageName.equals(packageName)) current = null;
    }

    /**
     * Last media notification seen, or, when there is none, what the active media session says.
     * The session is what carries the title of the players (and of the FM radio) whose
     * notification only names the app.
     */
    public static Snapshot current() {
        Snapshot snapshot = current;
        if (snapshot != null) return snapshot;
        Context context = appContext;
        return context == null ? null : MediaSessions.read(context);
    }

    private static boolean isMedia(Notification notification) {
        if (notification == null) return false;
        if (Notification.CATEGORY_TRANSPORT.equals(notification.category)) return true;
        // Every player that can be paused from the notification bar attaches its media session.
        return notification.extras != null
                && notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION);
    }

    private static String string(Bundle extras, String key) {
        if (extras == null) return null;
        CharSequence value = extras.getCharSequence(key);
        if (value == null) return null;
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }

    /** True once the driver has granted notification access to the launcher. */
    public static boolean hasAccess(Context context) {
        String enabled = Settings.Secure.getString(context.getContentResolver(),
                "enabled_notification_listeners");
        return enabled != null && enabled.contains(context.getPackageName());
    }

    /** Opens the system switch that lets the launcher read the playing track. */
    public static void requestAccess(Context context) {
        try {
            context.startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            Toast.makeText(context, R.string.now_playing_unavailable, Toast.LENGTH_LONG).show();
        }
    }
}
