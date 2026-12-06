package com.carlaunchercp;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Calls in a banner, the way Maps does it, instead of a full-screen phone.
 *
 * <p>The unit opens its own phone screen over everything as soon as a call rings, answers or a
 * Bluetooth hands-free link is up, and no launcher can keep that activity from starting. What a
 * launcher can do is lay a slim banner on top of every window with who is calling, answer and
 * hang up — and, when the launcher was the screen the driver was looking at, come back in front
 * of the phone screen so the dashboard stays there. When another app was in front (navigation,
 * for instance) nothing is stolen: the banner simply floats over it.
 *
 * <p>The keys use whatever the unit offers, in this order: the actions carried by the call
 * notification (its own answer and hang-up), the telecom API, and finally the headset key for
 * answering. Three signals decide when a call is on: the call notification, the telephony
 * state and the audio mode ({@code MODE_IN_CALL}); a voice note recorded over Bluetooth uses
 * {@code MODE_IN_COMMUNICATION}, so it never lights the banner up.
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

    /** A launcher that was on screen this recently is the one the call covered. */
    private static final long VISIBLE_MS = 2_500L;

    private static CallWatch live;

    private final Activity activity;
    private final ThemePalette theme;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private WindowManager windows;
    private View banner;
    private TextView callerView;
    private TextView statusView;
    private TextView answerView;
    private TextView declineView;

    private PendingIntent answerIntent;
    private PendingIntent declineIntent;
    private PendingIntent openIntent;
    private String caller;
    private boolean notifActive;
    private int phoneState = TelephonyManager.CALL_STATE_IDLE;
    private boolean audioCall;

    private BroadcastReceiver phoneReceiver;
    private boolean started;
    private boolean showing;
    private boolean restoreScheduled;
    private int restoreTries;
    private long lastVisibleAt;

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

    /** Remembers that the launcher is the screen in front, so a call covered it and not Maps. */
    static void launcherShown() {
        CallWatch watch = live;
        if (watch != null) watch.lastVisibleAt = SystemClock.elapsedRealtime();
    }

    void start() {
        if (!allowed(activity)) return;
        if (!started) {
            started = true;
            live = this;
            handler.postDelayed(modeTick, 1_500L);
        }
        // Idempotent: picks the receiver up once the driver grants the phone permission.
        registerPhone();
    }

    void stop() {
        started = false;
        handler.removeCallbacks(modeTick);
        handler.removeCallbacks(restoreTick);
        restoreScheduled = false;
        restoreTries = 0;
        unregisterPhone();
        hideBanner();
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
        notifActive = true;
        answerIntent = call.answer;
        declineIntent = call.decline;
        openIntent = call.open;
        if (!TextUtils.isEmpty(call.caller)) caller = call.caller;
        refresh();
    }

    private void handleEnded() {
        notifActive = false;
        answerIntent = null;
        declineIntent = null;
        openIntent = null;
        refresh();
    }

    /** The unit broadcasts its own call state: the second signal, with the caller's number. */
    private void registerPhone() {
        if (phoneReceiver != null) return;
        try {
            if (activity.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                    != PackageManager.PERMISSION_GRANTED) return;
        } catch (Exception e) {
            return;
        }
        phoneReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
                int value = TelephonyManager.CALL_STATE_IDLE;
                if (TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
                    value = TelephonyManager.CALL_STATE_RINGING;
                } else if (TelephonyManager.EXTRA_STATE_OFFHOOK.equals(state)) {
                    value = TelephonyManager.CALL_STATE_OFFHOOK;
                }
                if (value == TelephonyManager.CALL_STATE_RINGING) {
                    String number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
                    if (!TextUtils.isEmpty(number)) caller = number;
                }
                phoneState = value;
                refresh();
            }
        };
        try {
            IntentFilter filter = new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                activity.registerReceiver(phoneReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                activity.registerReceiver(phoneReceiver, filter);
            }
        } catch (Exception e) {
            phoneReceiver = null;
        }
    }

    private void unregisterPhone() {
        if (phoneReceiver == null) return;
        try {
            activity.unregisterReceiver(phoneReceiver);
        } catch (Exception ignored) {
            // Already gone with the activity.
        }
        phoneReceiver = null;
    }

    /**
     * The unit's own phone screen has just been thrown over the launcher: ask to be the front
     * task again, but only when the launcher was the screen that got covered. Retries cover the
     * units that reopen it once more while the ringtone starts.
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
                // A firmware that refuses the background start still leaves the banner on top,
                // so the answer and hang-up keys stay reachable over the call screen.
            }
            handler.postDelayed(this, restoreTries == 1 ? 900L : 2_000L);
        }
    };

    /**
     * Calls the unit never announces with a notification still change the audio mode to
     * {@code MODE_IN_CALL}; a voice note recorded over Bluetooth uses
     * {@code MODE_IN_COMMUNICATION}, so this does not light the banner up for a WhatsApp vocal.
     */
    private final Runnable modeTick = new Runnable() {
        @Override
        public void run() {
            if (!started) return;
            boolean value = false;
            try {
                AudioManager audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
                value = audio != null && audio.getMode() == AudioManager.MODE_IN_CALL;
            } catch (Exception ignored) {
                // Some firmwares hide the audio mode: the other two signals still work.
            }
            if (value != audioCall) audioCall = value;
            refresh();
            handler.postDelayed(this, 2_000L);
        }
    };

    // ------------------------------------------------------------------- banner

    private boolean ringing() {
        return phoneState == TelephonyManager.CALL_STATE_RINGING || answerIntent != null;
    }

    private boolean anyCall() {
        return notifActive
                || phoneState != TelephonyManager.CALL_STATE_IDLE
                || audioCall;
    }

    private void refresh() {
        if (!started) return;
        if (!anyCall()) {
            hideBanner();
            return;
        }
        showBanner();
    }

    private void showBanner() {
        if (!allowed(activity)) return;
        if (banner == null) buildBanner();
        if (banner == null) return;

        boolean ring = ringing();
        callerView.setText(TextUtils.isEmpty(caller)
                ? activity.getString(R.string.call_unknown) : caller);
        statusView.setText(activity.getString(ring
                ? R.string.call_incoming : R.string.call_active));
        answerView.setVisibility(ring ? View.VISIBLE : View.GONE);
        declineView.setVisibility(canHangUp() ? View.VISIBLE : View.GONE);
        declineView.setText(activity.getString(ring
                ? R.string.call_decline : R.string.call_end));
        showing = true;

        if (!restoreScheduled && SystemClock.elapsedRealtime() - lastVisibleAt <= VISIBLE_MS) {
            restoreScheduled = true;
            restoreTries = 0;
            handler.post(restoreTick);
        }
    }

    private boolean canHangUp() {
        if (declineIntent != null) return true;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false;
        try {
            return activity.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Exception e) {
            return false;
        }
    }

    /** Slim strip along the top edge: who is calling, answer, hang up, back to the phone. */
    private void buildBanner() {
        try {
            windows = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
            if (windows == null) return;

            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 9),
                    Ui.dp(activity, 14), Ui.dp(activity, 9));
            // Opaque: it sits on top of the unit's own phone screen or on whatever app is open.
            row.setBackground(Ui.card(activity, 0xFF161C24, 0xFF0B0E13, 18f,
                    theme.withAlpha(0x80), 1.5f, 0));

            row.addView(Ui.iconBox(activity, R.drawable.ic_phone, 38f, 21f,
                    theme.withAlpha(0x26), theme.withAlpha(0x66), theme.accent, 11f));

            LinearLayout texts = new LinearLayout(activity);
            texts.setOrientation(LinearLayout.VERTICAL);
            callerView = Ui.text(activity, activity.getString(R.string.call_unknown), 18.5f,
                    0xFFF4F7FB, Ui.displayBold(activity));
            callerView.setSingleLine(true);
            callerView.setEllipsize(TextUtils.TruncateAt.END);
            statusView = Ui.text(activity, activity.getString(R.string.call_active), 13.5f,
                    0xFF9AA4B4, Ui.medium(activity));
            texts.addView(callerView);
            texts.addView(statusView);
            LinearLayout.LayoutParams textsLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            textsLp.leftMargin = Ui.dp(activity, 12);
            textsLp.rightMargin = Ui.dp(activity, 12);
            row.addView(texts, textsLp);

            answerView = bannerButton(activity.getString(R.string.call_answer),
                    0xFF2ECC71, 0xFF08110B, v -> answerCall());
            declineView = bannerButton(activity.getString(R.string.call_decline),
                    0xFFE74C3C, 0xFFFFFFFF, v -> endCall());
            TextView openView = bannerButton(activity.getString(R.string.call_open),
                    0x1FFFFFFF, 0xFFC9D1DC, v -> openPhone());

            row.addView(answerView, buttonParams(0));
            row.addView(declineView, buttonParams(8));
            row.addView(openView, buttonParams(8));

            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            int width = Math.min(activity.getResources().getDisplayMetrics().widthPixels
                    - Ui.dp(activity, 24), Ui.dp(activity, 900));
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    width,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = Ui.dp(activity, 8);
            windows.addView(row, lp);
            banner = row;
        } catch (Exception e) {
            // No window token, permission withdrawn, overlay refused: the launcher still works.
            banner = null;
        }
    }

    private TextView bannerButton(String label, int fill, int textColor,
                                  View.OnClickListener onClick) {
        TextView view = Ui.text(activity, label, 15f, textColor, Ui.displayBold(activity));
        view.setGravity(Gravity.CENTER);
        view.setPadding(Ui.dp(activity, 13), Ui.dp(activity, 9),
                Ui.dp(activity, 13), Ui.dp(activity, 9));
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

    // -------------------------------------------------------------------- keys

    /**
     * In order: the action the unit's own notification carries, the telecom API, and finally
     * the headset key — the same one the steering-wheel button sends on these units.
     */
    private void answerCall() {
        if (answerIntent != null) {
            send(answerIntent);
            return;
        }
        try {
            TelecomManager telecom = (TelecomManager) activity.getSystemService(Context.TELECOM_SERVICE);
            if (telecom != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                telecom.acceptRingingCall();
                if (answerView != null) answerView.setVisibility(View.GONE);
                if (statusView != null) {
                    statusView.setText(activity.getString(R.string.call_active));
                }
                return;
            }
        } catch (Exception ignored) {
            // No ANSWER_PHONE_CALLS: fall back to the headset key.
        }
        dispatchHeadsetKey();
    }

    private void endCall() {
        if (declineIntent != null) {
            send(declineIntent);
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            Toast.makeText(activity, R.string.call_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            TelecomManager telecom = (TelecomManager) activity.getSystemService(Context.TELECOM_SERVICE);
            if (telecom == null) throw new IllegalStateException();
            telecom.endCall();
        } catch (Exception e) {
            Toast.makeText(activity, R.string.call_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void dispatchHeadsetKey() {
        try {
            AudioManager audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
            if (audio == null) return;
            long now = SystemClock.uptimeMillis();
            audio.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_HEADSETHOOK, 0));
            audio.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP,
                    KeyEvent.KEYCODE_HEADSETHOOK, 0));
        } catch (Exception e) {
            Toast.makeText(activity, R.string.call_failed, Toast.LENGTH_SHORT).show();
        }
    }

    /** Hands the press to the unit's own notification action, exactly as the shade would. */
    private void send(PendingIntent intent) {
        if (intent == null) return;
        try {
            intent.send();
            if (answerView != null) answerView.setVisibility(View.GONE);
            if (statusView != null) statusView.setText(activity.getString(R.string.call_active));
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

    private void hideBanner() {
        showing = false;
        handler.removeCallbacks(restoreTick);
        restoreScheduled = false;
        restoreTries = 0;
        if (banner != null && windows != null) {
            try {
                windows.removeView(banner);
            } catch (Exception ignored) {
            }
        }
        banner = null;
        callerView = null;
        statusView = null;
        answerView = null;
        declineView = null;
    }
}
