package com.carlaunchercp;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Feeds {@link NowPlaying} with the media notifications, so the header can print the track or
 * the station the radio is tuned to. The service does nothing but read; the launcher never asks
 * to control another app's playback.
 */
public class NowPlayingService extends NotificationListenerService {

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        // lets the header read the media session when the notification prints only the app name
        NowPlaying.attach(this);
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null) return;
            for (StatusBarNotification sbn : active) NowPlaying.offer(sbn);
        } catch (Exception ignored) {
            // Some firmwares refuse the call right after the connection: posted ones still arrive.
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        NowPlaying.offer(sbn);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn != null) NowPlaying.remove(sbn.getPackageName());
    }
}
