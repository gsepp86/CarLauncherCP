package com.carlaunchercp;

import android.app.Notification;
import android.app.PendingIntent;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import java.util.Locale;

/**
 * Reads the notifications the unit's phone app posts for a call, so {@link CallWatch} knows who
 * is calling and can press the same answer and refuse keys the notification shade offers.
 *
 * <p>A radio with a Bluetooth hands-free link has no local call state at all, and the
 * notification already carries the actions the firmware itself supports. Calls the unit keeps
 * out of the shade are picked up by {@link CallWatch} from the telephony state and the audio
 * mode instead.
 */
public class CallWatchService extends NotificationListenerService {

    private String callKey;

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        Notification notification = sbn.getNotification();
        if (notification == null) return;
        if (!new Prefs(this).callWatch()) return;
        if (!isCall(notification)) return;

        String caller = value(notification, Notification.EXTRA_TITLE);
        if (TextUtils.isEmpty(caller)) caller = value(notification, Notification.EXTRA_TEXT);
        if (TextUtils.isEmpty(caller)) caller = value(notification, Notification.EXTRA_CONVERSATION_TITLE);

        PendingIntent answer = null;
        PendingIntent decline = null;
        Notification.Action[] actions = notification.actions;
        if (actions != null) {
            for (Notification.Action action : actions) {
                if (action == null || action.actionIntent == null) continue;
                String label = action.title == null ? ""
                        : action.title.toString().toLowerCase(Locale.ROOT);
                if (answer == null && isAnswer(label)) {
                    answer = action.actionIntent;
                } else if (decline == null && isDecline(label)) {
                    decline = action.actionIntent;
                }
            }
        }
        // No keys at all is fine: the banner falls back to the telecom API and the headset key.
        callKey = sbn.getKey();
        CallWatch.onCall(this, new CallWatch.Call(caller, answer, decline,
                notification.contentIntent));
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) return;
        if (sbn.getKey() == null || !sbn.getKey().equals(callKey)) return;
        callKey = null;
        CallWatch.onCallEnded(this);
    }

    /**
     * A call notification is the one that declares the call category, or that pops a full-screen
     * intent with call keys in it. Alarms also go full screen, so they stay out.
     */
    private boolean isCall(Notification notification) {
        String category = notification.category;
        if (Notification.CATEGORY_CALL.equals(category)) return true;
        if (Notification.CATEGORY_ALARM.equals(category)) return false;
        if (notification.fullScreenIntent == null) return false;
        Notification.Action[] actions = notification.actions;
        if (actions == null) return false;
        for (Notification.Action action : actions) {
            if (action == null || action.title == null) continue;
            String label = action.title.toString().toLowerCase(Locale.ROOT);
            if (isAnswer(label) || isDecline(label)) return true;
        }
        return false;
    }

    private boolean isAnswer(String label) {
        return label.contains("rispond") || label.contains("answer")
                || label.contains("accett") || label.contains("accept")
                || label.contains("pick up") || label.contains("picking");
    }

    private boolean isDecline(String label) {
        return label.contains("rifiut") || label.contains("declin")
                || label.contains("reject") || label.contains("riagganc")
                || label.contains("hang") || label.contains("end call")
                || label.contains("ignora") || label.contains("dismiss");
    }

    private String value(Notification notification, String key) {
        if (notification.extras == null) return null;
        CharSequence text = notification.extras.getCharSequence(key);
        return text == null ? null : text.toString();
    }
}
