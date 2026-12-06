package com.carlaunchercp;

import android.app.Activity;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Calls without the full-screen takeover.
 *
 * <p>The unit opens its phone screen over everything as soon as a call rings, answers or a
 * Bluetooth hands-free link is up, and no launcher can keep that activity from starting. What a
 * launcher can do is come back in front of it and keep the keys the driver needs on a small card
 * that floats above every window: who is calling, answer, refuse and a way back to the phone.
 *
 * <p>The card's keys fire the very {@link PendingIntent}s the call notification carries, so the
 * unit's own phone app does the work: nothing is faked, no telephony permission is needed and
 * whatever the unit supports (SIM, Bluetooth, WhatsApp) keeps working. Detection comes from
 * {@link CallWatchService} (notification access) with the audio mode as a permissive fallback,
 * which already tells a call from a voice note recorded over Bluetooth.
 */
public final class CallWatch {

    /** What the unit's call notification offers, read by {@link CallWatchService}. */
    public static final class Call {
        final String caller;
        final PendingIntent answer;
        final PendingIntent decline;
        final PendingIntent open;

        public Call(String caller, PendingIntent answer, PendingIntent decline, PendingIntent open) {
            this.caller = caller;
            this.answer = answer;
            this.decline = decline;
            this.open = open;
        }
    }

    private static CallWatch live;

    private final Activity activity;
    private final ThemePalette theme;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private WindowManager windows;
    private View card;
    private TextView callerView;
    private TextView statusView;
    private TextView answerView;
    private TextView declineView;
    private PendingIntent answerIntent;
    private PendingIntent declineIntent;
    private PendingIntent openIntent;

    private boolean started;
    private boolean showing;
    private boolean restoreScheduled;
    private int restoreTries;

    CallWatch(Activity activity, ThemePalette theme) {
        this.activity = activity;
        this.theme = theme;
    }

    /** True when the unit lets us draw above its own screens and the driver asked for it. */
    static boolean allowed(Context context) {
        if (!new Prefs(context).callWatch()) return false;
        try {
            return Settings.canDrawOverlays(context);
        } catch (Exception e) {
            return false;
        }
    }

    /** Notification access, the only way to know a call is ringing and to get its own keys. */
    static boolean seesNotifications(Context context) {
        try {
            NotificationManager manager =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            return manager != null && manager.isNotificationListenerAccessGranted(
                    new ComponentName(context, CallWatchService.class));
        } catch (Exception e) {
            return false;
        }
    }

    void start() {
        if (started) return;
        if (!allowed(activity)) return;
        started = true;
        live = this;
        handler.postDelayed(modeTick, 2_000L);
    }

    void stop() {
        started = false;
        handler.removeCallbacks(modeTick);
        handler.removeCallbacks(restoreTick);
        restoreScheduled = false;
        restoreTries = 0;
        hideCard();
        if (live == this) live = null;
    }

    // ---------------------------------------------------------- from the service

    static void onCall(Context context, Call call) {
        CallWatch watch = live;
        if (watch != null && call != null) watch.handleCall(call);
    }

    static void onCallEnded(Context context) {
        CallWatch watch = live;
        if (watch != null) watch.handleEnded();
    }

    private void handleCall(Call call) {
        if (!started) return;
        answerIntent = call.answer;
        declineIntent = call.decline;
        openIntent = call.open;
        showCard(call.caller);
        if (!restoreScheduled && (answerIntent != null || declineIntent != null)) {
            restoreScheduled = true;
            restoreTries = 0;
            handler.post(restoreTick);
        }
    }

    private void handleEnded() {
        answerIntent = null;
        declineIntent = null;
        openIntent = null;
        hideCard();
    }

    /**
     * The call screen has just been thrown over the launcher: ask to be the front task again.
     * A couple of retries cover the units that reopen it once more while the ringtone starts.
     */
    private final Runnable restoreTick = new Runnable() {
        @Override
        public void run() {
            if (!started || !showing) {
                restoreScheduled = false;
                return;
            }
            if (restoreTries >= 3) {
                restoreScheduled = false;
                return;
            }
            restoreTries++;
            Intent intent = new Intent(activity, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            try {
                activity.startActivity(intent);
            } catch (Exception ignored) {
                // A firmware that refuses the background start still leaves the card on top,
                // so the answer and refuse keys stay reachable over the call screen.
            }
            handler.postDelayed(this, restoreTries == 1 ? 900L : 2_000L);
        }
    };

    /**
     * Calls the unit never announces with a notification still change the audio mode to
     * {@code MODE_IN_CALL}; a voice note recorded over Bluetooth uses {@code MODE_IN_COMMUNICATION},
     * so this does not light the card up for a WhatsApp vocal.
     */
    private final Runnable modeTick = new Runnable() {
        @Override
        public void run() {
            if (!started) return;
            boolean inCall = false;
            try {
                AudioManager audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
                inCall = audio != null && audio.getMode() == AudioManager.MODE_IN_CALL;
            } catch (Exception ignored) {
                // Some firmwares hide the audio mode: the notification path still works.
            }
            if (inCall) {
                if (!showing) showCard(null);
            } else if (showing && answerIntent == null && declineIntent == null) {
                hideCard();
            }
            handler.postDelayed(this, 2_000L);
        }
    };

    // --------------------------------------------------------------------- card

    private void showCard(String caller) {
        if (!allowed(activity)) return;
        if (card == null) buildCard();
        if (card == null) return;

        if (!TextUtils.isEmpty(caller)) {
            callerView.setText(caller);
        } else if (TextUtils.isEmpty(callerView.getText())) {
            callerView.setText(activity.getString(R.string.call_unknown));
        }
        boolean ringing = answerIntent != null;
        statusView.setText(activity.getString(ringing
                ? R.string.call_incoming : R.string.call_active));
        answerView.setVisibility(answerIntent != null ? View.VISIBLE : View.GONE);
        declineView.setVisibility(declineIntent != null ? View.VISIBLE : View.GONE);
        if (declineIntent != null) {
            declineView.setText(activity.getString(ringing
                    ? R.string.call_decline : R.string.call_end));
        }
        showing = true;
    }

    private void buildCard() {
        try {
            windows = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
            if (windows == null) return;

            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 10),
                    Ui.dp(activity, 14), Ui.dp(activity, 10));
            // Opaque: it sits on top of the unit's own phone screen, not on our backdrop.
            row.setBackground(Ui.card(activity, 0xFF151A21, 0xFF0B0E13, 20f,
                    theme.withAlpha(0x80), 1.5f, 0));

            row.addView(Ui.iconBox(activity, R.drawable.ic_phone, 40f, 22f,
                    theme.withAlpha(0x26), theme.withAlpha(0x66), theme.accent, 12f));

            LinearLayout texts = new LinearLayout(activity);
            texts.setOrientation(LinearLayout.VERTICAL);
            callerView = Ui.text(activity, activity.getString(R.string.call_unknown), 19f,
                    0xFFF4F7FB, Ui.displayBold(activity));
            callerView.setSingleLine(true);
            callerView.setEllipsize(TextUtils.TruncateAt.END);
            callerView.setMaxWidth(Ui.dp(activity, 250));
            statusView = Ui.text(activity, activity.getString(R.string.call_active), 14f,
                    0xFF9AA4B4, Ui.medium(activity));
            texts.addView(callerView);
            texts.addView(statusView);
            LinearLayout.LayoutParams textsLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            textsLp.leftMargin = Ui.dp(activity, 12);
            textsLp.rightMargin = Ui.dp(activity, 14);
            row.addView(texts, textsLp);

            answerView = cardButton(activity.getString(R.string.call_answer),
                    0xFF2ECC71, 0xFF08110B, v -> send(answerIntent, true));
            declineView = cardButton(activity.getString(R.string.call_decline),
                    0xFFE74C3C, 0xFFFFFFFF, v -> send(declineIntent, false));
            TextView openView = cardButton(activity.getString(R.string.call_open),
                    0x1FFFFFFF, 0xFFC9D1DC, v -> openPhone());

            row.addView(answerView, buttonParams(0));
            row.addView(declineView, buttonParams(8));
            row.addView(openView, buttonParams(8));

            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSLUCENT);
            // Along the bottom edge: the clock and the track title keep the top of the screen.
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.y = Ui.dp(activity, 14);
            windows.addView(row, lp);
            card = row;
        } catch (Exception e) {
            // No window token, permission withdrawn, overlay refused: the launcher still works.
            card = null;
        }
    }

    private TextView cardButton(String label, int fill, int textColor,
                                View.OnClickListener onClick) {
        TextView view = Ui.text(activity, label, 15.5f, textColor, Ui.displayBold(activity));
        view.setGravity(Gravity.CENTER);
        view.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 10),
                Ui.dp(activity, 14), Ui.dp(activity, 10));
        view.setBackground(Ui.shape(fill, 999f, activity, 0, 0));
        view.setClickable(true);
        view.setOnClickListener(onClick);
        view.setVisibility(View.GONE);
        return view;
    }

    private LinearLayout.LayoutParams buttonParams(int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(activity, leftMarginDp);
        return lp;
    }

    /** Hands the press to the unit's own notification action, exactly as the shade would. */
    private void send(PendingIntent intent, boolean answered) {
        if (intent == null) return;
        try {
            intent.send();
            if (answered && statusView != null) {
                statusView.setText(activity.getString(R.string.call_active));
            }
            if (answerView != null && answered) answerView.setVisibility(View.GONE);
        } catch (Exception e) {
            Toast.makeText(activity, R.string.call_failed, Toast.LENGTH_SHORT).show();
        }
    }

    /** Back to the unit's phone screen, for whatever key we could not press from here. */
    private void openPhone() {
        if (openIntent != null) {
            try {
                openIntent.send();
                return;
            } catch (Exception ignored) {
                // Fall through to the dialer.
            }
        }
        try {
            LauncherActions.openDialer(activity);
        } catch (Exception ignored) {
        }
    }

    private void hideCard() {
        showing = false;
        handler.removeCallbacks(restoreTick);
        restoreScheduled = false;
        restoreTries = 0;
        if (card != null && windows != null) {
            try {
                windows.removeView(card);
            } catch (Exception ignored) {
            }
        }
        card = null;
        callerView = null;
        statusView = null;
        answerView = null;
        declineView = null;
    }
}
