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
import android.content.res.ColorStateList;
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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The call, on a screen of its own that covers everything else.
 *
 * <p>The unit opens its own phone screen over everything as soon as a call rings, answers or a
 * Bluetooth hands-free link is up, and no launcher can keep that activity from starting. What a
 * launcher can do is lay its own full-screen call screen on top of every window: who is calling,
 * a key for the speaker, a big key that hangs up and reopens the music, and the track the call
 * has put on hold at the side. When the launcher was the screen the driver was looking at it
 * also comes back in front of the unit's phone screen, so hanging up lands on the dashboard
 * again instead of on a phone UI.
 *
 * <p>The keys use whatever the unit offers, in this order: the actions carried by the call
 * notification (its own answer and hang-up), the telecom API, and finally the headset key for
 * answering. Three signals decide when a call is on: the call notification, the telephony
 * state and the audio mode ({@code MODE_IN_CALL}); a voice note recorded over Bluetooth uses
 * {@code MODE_IN_COMMUNICATION}, so it never lights the screen up.
 *
 * <p>Some units report the driver's own number as the caller while a voice note is recorded.
 * That number says nothing about a conversation, so it is never printed as if it were a contact.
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
    /** The unit needs a moment to drop the call before the music comes back. */
    private static final long MUSIC_DELAY_MS = 700L;

    private static CallWatch live;

    private final Activity activity;
    private final ThemePalette theme;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private WindowManager windows;
    private View screen;
    private TextView callerView;
    private TextView statusView;
    private LinearLayout actionRow;
    private TextView trackTitleView;
    private TextView trackDetailView;
    private View speakerBox;
    private ImageView speakerIcon;
    private boolean speakerOn;
    private boolean actionsBuilt;
    private boolean actionsRinging;

    private PendingIntent answerIntent;
    private PendingIntent declineIntent;
    private PendingIntent openIntent;
    private String caller;
    private String ownDigits;
    private boolean ownDigitsRead;
    private boolean notifActive;
    private int phoneState = TelephonyManager.CALL_STATE_IDLE;
    private boolean audioCall;
    private boolean answered;
    private boolean closing;
    private boolean hiddenByUser;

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
        hideScreen();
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
        // A notification that still offers an answer key is a new ring, not the call we just
        // picked up: the screen goes back to Rispondi for it.
        if (call.answer != null) {
            answered = false;
            closing = false;
            hiddenByUser = false;
        }
        // Some units post a single notification whose title is the track: a media line is not
        // the caller, so it never replaces the name or number we already have.
        if (!TextUtils.isEmpty(call.caller) && !isTrackTitle(call.caller)) caller = call.caller;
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
                    answered = false;
                    closing = false;
                    hiddenByUser = false;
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
     * task again, but only when the launcher was the screen that got covered. Our own screen
     * stays on top of it anyway; this keeps hanging up landing on the dashboard rather than on
     * the unit's phone app. Retries cover the units that reopen it once more while ringing.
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
                // A firmware that refuses the background start still leaves our screen on top,
                // so the answer and hang-up keys stay reachable over the call screen.
            }
            handler.postDelayed(this, restoreTries == 1 ? 900L : 2_000L);
        }
    };

    /**
     * Calls the unit never announces with a notification still change the audio mode to
     * {@code MODE_IN_CALL}; a voice note recorded over Bluetooth uses
     * {@code MODE_IN_COMMUNICATION}, so this does not light the screen up for a vocal.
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

    // ----------------------------------------------------------------- call state

    private boolean ringing() {
        if (answered) return false;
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
            closing = false;
            hiddenByUser = false;
            answered = false;
            hideScreen();
            return;
        }
        // The driver hung up, or asked for the unit's own phone screen: stay out of the way
        // until the call is over (or a new one rings).
        if (closing || hiddenByUser) {
            hideScreen();
            return;
        }
        showScreen();
    }

    private void showScreen() {
        if (!allowed(activity)) return;
        if (screen == null) buildScreen();
        if (screen == null) return;
        updateContent();
        showing = true;

        if (!restoreScheduled && SystemClock.elapsedRealtime() - lastVisibleAt <= VISIBLE_MS) {
            restoreScheduled = true;
            restoreTries = 0;
            handler.post(restoreTick);
        }
    }

    /** Every line and key the call screen shows, refreshed while the call is up. */
    private void updateContent() {
        if (callerView == null || statusView == null) return;
        boolean ring = ringing();
        callerView.setText(displayCaller());
        statusView.setText(activity.getString(ring
                ? R.string.call_incoming : R.string.call_active));
        updateAudio();
        buildActions(ring);
        if (!ring) {
            updateSpeakerState();
        }
    }

    /** The name of the caller, or nothing at all when the unit is reporting our own number. */
    private String displayCaller() {
        if (TextUtils.isEmpty(caller)) return activity.getString(R.string.call_unknown);
        if (isOwnNumber(caller)) return activity.getString(R.string.call_unknown);
        return caller;
    }

    /** The number the driver owns, read once; null when the unit does not expose it. */
    private String ownDigits() {
        if (ownDigitsRead) return ownDigits;
        ownDigitsRead = true;
        try {
            TelephonyManager telephony =
                    (TelephonyManager) activity.getSystemService(Context.TELEPHONY_SERVICE);
            ownDigits = digitsOf(telephony == null ? null : telephony.getLine1Number());
        } catch (Exception e) {
            ownDigits = null;
        }
        return ownDigits;
    }

    /** A number is only compared when it has enough digits to mean something. */
    private static String digitsOf(String value) {
        if (TextUtils.isEmpty(value)) return null;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= '0' && c <= '9') out.append(c);
        }
        return out.length() < 6 ? null : out.toString();
    }

    /**
     * True when the "caller" is the driver's own line, which is what a voice note looks like on
     * these units. Country prefixes differ between the two strings, so the endings are compared.
     */
    private boolean isOwnNumber(String value) {
        String digits = digitsOf(value);
        if (digits == null) return false;
        String own = ownDigits();
        if (own == null) return false;
        return digits.equals(own) || own.endsWith(digits) || digits.endsWith(own);
    }

    // ------------------------------------------------------------------ the screen

    private void buildScreen() {
        try {
            windows = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
            if (windows == null) return;

            boolean landscape = activity.getResources().getDisplayMetrics().widthPixels
                    > activity.getResources().getDisplayMetrics().heightPixels;
            actionsBuilt = false;

            LinearLayout root = new LinearLayout(activity);
            root.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER);
            root.setPadding(Ui.dp(activity, landscape ? 44 : 28),
                    Ui.dp(activity, landscape ? 26 : 40),
                    Ui.dp(activity, landscape ? 44 : 28),
                    Ui.dp(activity, landscape ? 26 : 40));
            // Opaque and edge to edge: it covers the unit's phone screen completely.
            root.setBackground(Ui.card(activity, 0xFF141A23, 0xFF05080C, 0f,
                    0, 0f, 0));

            // The side card takes its share of the width, not a fixed slab: the keys keep their
            // size on a smaller screen instead of being pushed out of the window.
            int content = activity.getResources().getDisplayMetrics().widthPixels
                    - Ui.dp(activity, landscape ? 88 : 56);
            int cardWidth = Math.min(Ui.dp(activity, 340), Math.round(content * 0.36f));

            LinearLayout call = callBlock(landscape);
            LinearLayout audio = audioCard();
            if (landscape) {
                root.addView(call, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                root.addView(audio, new LinearLayout.LayoutParams(
                        cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                root.addView(call, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
                root.addView(audio, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }

            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            windows.addView(root, lp);
            screen = root;
        } catch (Exception e) {
            // No window token, permission withdrawn, overlay refused: the launcher still works.
            screen = null;
        }
    }

    /** The call itself, in the middle: who it is, then the keys. */
    private LinearLayout callBlock(boolean landscape) {
        LinearLayout block = new LinearLayout(activity);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setGravity(Gravity.CENTER);
        if (landscape) block.setPadding(0, 0, Ui.dp(activity, 34), 0);

        FrameLayout avatar = new FrameLayout(activity);
        avatar.setBackground(Ui.oval(theme.withAlpha(0x22), activity,
                theme.withAlpha(0x66), 2f));
        avatar.addView(Ui.icon(activity, R.drawable.ic_phone, 40f, theme.accent),
                new FrameLayout.LayoutParams(Ui.dp(activity, 40), Ui.dp(activity, 40),
                        Gravity.CENTER));
        block.addView(avatar, new LinearLayout.LayoutParams(
                Ui.dp(activity, 96), Ui.dp(activity, 96)));

        callerView = Ui.text(activity, activity.getString(R.string.call_unknown), 40f,
                0xFFF7FAFF, Ui.displayBold(activity));
        callerView.setSingleLine(true);
        callerView.setEllipsize(TextUtils.TruncateAt.END);
        callerView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams callerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        callerLp.topMargin = Ui.dp(activity, 16);
        block.addView(callerView, callerLp);

        statusView = Ui.text(activity, activity.getString(R.string.call_active), 17f,
                0xFF9AA4B4, Ui.displayBold(activity));
        statusView.setLetterSpacing(0.16f);
        statusView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = Ui.dp(activity, 4);
        block.addView(statusView, statusLp);

        actionRow = new LinearLayout(activity);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsLp.topMargin = Ui.dp(activity, 26);
        actionsLp.gravity = Gravity.CENTER_HORIZONTAL;
        block.addView(actionRow, actionsLp);
        return block;
    }

    /** The held track on the side: what the call stopped, and the sign that it is stopped. */
    private LinearLayout audioCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(activity, 22), Ui.dp(activity, 18),
                Ui.dp(activity, 22), Ui.dp(activity, 18));
        card.setBackground(Ui.card(activity, 0xFF1B222C, 0xFF0D1218, 22f,
                theme.withAlpha(0x55), 1.5f, 0));

        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        PausedAudioView sign = new PausedAudioView(activity);
        sign.setAccent(theme.accent);
        sign.setContentDescription(activity.getString(R.string.call_audio_paused));
        head.addView(sign, new LinearLayout.LayoutParams(
                Ui.dp(activity, 46), Ui.dp(activity, 46)));
        TextView paused = Ui.text(activity, activity.getString(R.string.call_audio_paused),
                14f, theme.accent, Ui.displayBold(activity));
        paused.setLetterSpacing(0.16f);
        LinearLayout.LayoutParams pausedLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pausedLp.leftMargin = Ui.dp(activity, 12);
        head.addView(paused, pausedLp);
        card.addView(head);

        trackTitleView = Ui.text(activity, "", 26f, 0xFFF4F7FB, Ui.displayBold(activity));
        trackTitleView.setMaxLines(2);
        trackTitleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = Ui.dp(activity, 14);
        card.addView(trackTitleView, titleLp);

        trackDetailView = Ui.text(activity, "", 16f, 0xFF9AA4B4, Ui.medium(activity));
        trackDetailView.setSingleLine(true);
        trackDetailView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        detailLp.topMargin = Ui.dp(activity, 2);
        card.addView(trackDetailView, detailLp);

        View line = new View(activity);
        line.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 1));
        lineLp.topMargin = Ui.dp(activity, 16);
        lineLp.bottomMargin = Ui.dp(activity, 12);
        card.addView(line, lineLp);

        TextView live = Ui.text(activity, activity.getString(R.string.call_active), 12f,
                0xFF8A95A5, Ui.displayBold(activity));
        live.setLetterSpacing(0.2f);
        card.addView(live);
        return card;
    }

    /** Answer and refuse while ringing; phone, speaker and the big hang-up while in a call. */
    private void buildActions(boolean ring) {
        if (actionRow == null) return;
        if (actionsBuilt && actionsRinging == ring) return;
        actionsBuilt = true;
        actionsRinging = ring;
        actionRow.removeAllViews();

        if (ring) {
            if (canHangUp()) {
                actionRow.addView(roundAction(R.drawable.ic_close, R.string.call_decline,
                        0xFFE74C3C, 0xFFFFFFFF, 64f, 26f, 12.5f, 0f, this::endCall),
                        actionParams(0));
            }
            actionRow.addView(roundAction(R.drawable.ic_phone, R.string.call_answer,
                    0xFF2ECC71, 0xFF08110B, 96f, 34f, 12.5f, 0f, this::answerCall),
                    actionParams(22));
            actionRow.addView(roundAction(R.drawable.ic_phone, R.string.call_open,
                    0x1FFFFFFF, 0xFFC9D1DC, 64f, 26f, 12.5f, 0f, this::openPhone),
                    actionParams(22));
        } else {
            actionRow.addView(roundAction(R.drawable.ic_phone, R.string.call_open,
                    0x1FFFFFFF, 0xFFC9D1DC, 64f, 26f, 12.5f, 0f, this::openPhone),
                    actionParams(0));
            actionRow.addView(speakerAction(), actionParams(22));
            actionRow.addView(roundAction(R.drawable.ic_phone, R.string.call_end_music,
                    0xFFE74C3C, 0xFFFFFFFF, 108f, 34f, 12f, 135f, this::endCallAndMusic),
                    actionParams(22));
            updateSpeakerState();
        }
    }

    private LinearLayout.LayoutParams actionParams(int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(activity, leftMarginDp);
        return lp;
    }

    /** A round key with its label underneath, big enough to hit from the driver's seat. */
    private LinearLayout roundAction(int iconRes, int labelRes, int fill, int iconTint,
                                     float diameterDp, float iconDp, float labelSp,
                                     float rotation, Runnable onClick) {
        LinearLayout holder = new LinearLayout(activity);
        holder.setOrientation(LinearLayout.VERTICAL);
        holder.setGravity(Gravity.CENTER_HORIZONTAL);

        FrameLayout circle = new FrameLayout(activity);
        circle.setBackground(Ui.oval(fill, activity, 0x33FFFFFF, 1.5f));
        ImageView icon = Ui.icon(activity, iconRes, iconDp, iconTint);
        if (rotation != 0f) icon.setRotation(rotation);
        circle.addView(icon, new FrameLayout.LayoutParams(
                Ui.dp(activity, iconDp), Ui.dp(activity, iconDp), Gravity.CENTER));
        holder.addView(circle, new LinearLayout.LayoutParams(
                Ui.dp(activity, diameterDp), Ui.dp(activity, diameterDp)));

        TextView label = Ui.text(activity, activity.getString(labelRes), labelSp,
                0xFFC9D1DC, Ui.displayBold(activity));
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(2);
        label.setMaxWidth(Ui.dp(activity, 168));
        label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = Ui.dp(activity, 8);
        holder.addView(label, labelLp);

        holder.setClickable(true);
        holder.setFocusable(true);
        holder.setContentDescription(activity.getString(labelRes));
        holder.setOnClickListener(v -> onClick.run());
        Ui.pressScale(holder);
        return holder;
    }

    /** Speaker key; it lights up while the loudspeaker is the one carrying the call. */
    private LinearLayout speakerAction() {
        LinearLayout holder = new LinearLayout(activity);
        holder.setOrientation(LinearLayout.VERTICAL);
        holder.setGravity(Gravity.CENTER_HORIZONTAL);

        FrameLayout circle = new FrameLayout(activity);
        speakerIcon = Ui.icon(activity, R.drawable.ic_volume, 26f, 0);
        circle.addView(speakerIcon, new FrameLayout.LayoutParams(
                Ui.dp(activity, 26), Ui.dp(activity, 26), Gravity.CENTER));
        speakerBox = circle;
        holder.addView(circle, new LinearLayout.LayoutParams(
                Ui.dp(activity, 64), Ui.dp(activity, 64)));

        TextView label = Ui.text(activity, activity.getString(R.string.call_speaker), 12.5f,
                0xFFC9D1DC, Ui.displayBold(activity));
        label.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = Ui.dp(activity, 8);
        holder.addView(label, labelLp);

        holder.setClickable(true);
        holder.setFocusable(true);
        holder.setContentDescription(activity.getString(R.string.call_speaker));
        holder.setOnClickListener(v -> toggleSpeaker());
        Ui.pressScale(holder);
        return holder;
    }

    private void updateSpeakerState() {
        try {
            AudioManager audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
            if (audio != null) speakerOn = audio.isSpeakerphoneOn();
        } catch (Exception ignored) {
            // A unit that hides the flag keeps the last state we set.
        }
        setSpeakerState(speakerOn);
    }

    private void setSpeakerState(boolean on) {
        speakerOn = on;
        if (speakerBox == null || speakerIcon == null) return;
        speakerBox.setBackground(Ui.oval(on ? theme.accent : 0x1FFFFFFF, activity,
                on ? theme.accent : 0x33FFFFFF, 1.5f));
        speakerIcon.setImageTintList(ColorStateList.valueOf(on ? 0xFF08110B : 0xFFECF1F7));
    }

    /** The speaker is the unit's own switch: when it refuses, the driver still has the radio. */
    private void toggleSpeaker() {
        AudioManager audio;
        try {
            audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        } catch (Exception e) {
            audio = null;
        }
        if (audio == null) {
            Toast.makeText(activity, R.string.call_speaker_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            audio.setSpeakerphoneOn(!audio.isSpeakerphoneOn());
            setSpeakerState(audio.isSpeakerphoneOn());
        } catch (Exception e) {
            Toast.makeText(activity, R.string.call_speaker_failed, Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Names the held track in the side card, with the same sources the header uses: the media
     * notification or the live session, and the last audio app when the unit hides the title.
     */
    private void updateAudio() {
        if (trackTitleView == null || trackDetailView == null) return;
        NowPlaying.Snapshot snapshot = NowPlaying.current();
        String title = null;
        String detail = null;
        if (snapshot != null && !snapshot.isEmpty()) {
            title = snapshot.title;
            detail = snapshot.detail;
            if (detail != null && detail.equalsIgnoreCase(title)) detail = null;
        } else {
            String packageName = audioPackage();
            if (packageName != null) title = LauncherActions.packageLabel(activity, packageName);
        }
        trackTitleView.setText(TextUtils.isEmpty(title) ? "" : title);
        boolean hasDetail = !TextUtils.isEmpty(detail);
        trackDetailView.setText(hasDetail ? detail : "");
        trackDetailView.setVisibility(hasDetail ? View.VISIBLE : View.GONE);
    }

    /** Package of the last audio app the launcher opened, for firmwares that hide the title. */
    private String audioPackage() {
        String flattened = new Prefs(activity).lastAudio();
        if (TextUtils.isEmpty(flattened)) return null;
        ComponentName component = ComponentName.unflattenFromString(flattened);
        return component == null ? null : component.getPackageName();
    }

    /** True when the unit put the track title where the caller's name belongs. */
    private boolean isTrackTitle(String value) {
        if (TextUtils.isEmpty(value)) return false;
        NowPlaying.Snapshot snapshot = NowPlaying.current();
        if (snapshot == null) return false;
        String text = value.trim();
        if (snapshot.title != null && text.equalsIgnoreCase(snapshot.title.trim())) return true;
        String line = snapshot.line();
        return !TextUtils.isEmpty(line) && text.equalsIgnoreCase(line.trim());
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

    // -------------------------------------------------------------------- keys

    /**
     * In order: the action the unit's own notification carries, the telecom API, and finally
     * the headset key — the same one the steering-wheel button sends on these units.
     */
    private void answerCall() {
        answered = true;
        if (answerIntent != null) {
            send(answerIntent);
            return;
        }
        try {
            TelecomManager telecom = (TelecomManager) activity.getSystemService(Context.TELECOM_SERVICE);
            if (telecom != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                telecom.acceptRingingCall();
                refresh();
                return;
            }
        } catch (Exception ignored) {
            // No ANSWER_PHONE_CALLS: fall back to the headset key.
        }
        dispatchHeadsetKey();
    }

    private void endCall() {
        closing = true;
        if (declineIntent != null) {
            send(declineIntent);
            hideScreen();
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            closing = false;
            Toast.makeText(activity, R.string.call_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            TelecomManager telecom = (TelecomManager) activity.getSystemService(Context.TELECOM_SERVICE);
            if (telecom == null) throw new IllegalStateException();
            telecom.endCall();
            hideScreen();
        } catch (Exception e) {
            closing = false;
            Toast.makeText(activity, R.string.call_failed, Toast.LENGTH_SHORT).show();
        }
    }

    /** The big key: hang up, then bring the music back up instead of the unit's phone app. */
    private void endCallAndMusic() {
        endCall();
        handler.postDelayed(this::openMusicAfterCall, MUSIC_DELAY_MS);
    }

    private void openMusicAfterCall() {
        if (!started) return;
        String target = new Prefs(activity).lastAudio();
        if (target != null && LauncherActions.launchComponent(activity, target)) return;
        LauncherActions.openMusic(activity, new Prefs(activity));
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
            refresh();
        } catch (Exception e) {
            Toast.makeText(activity, R.string.call_failed, Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * The unit's own phone screen stays available (keypad, contacts): asking for it puts our
     * screen away until this call ends, so there is never one screen hidden behind the other.
     */
    private void openPhone() {
        hiddenByUser = true;
        hideScreen();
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

    private void hideScreen() {
        showing = false;
        actionsBuilt = false;
        handler.removeCallbacks(restoreTick);
        restoreScheduled = false;
        restoreTries = 0;
        if (screen != null && windows != null) {
            try {
                windows.removeView(screen);
            } catch (Exception ignored) {
            }
        }
        screen = null;
        callerView = null;
        statusView = null;
        actionRow = null;
        trackTitleView = null;
        trackDetailView = null;
        speakerBox = null;
        speakerIcon = null;
    }
}
