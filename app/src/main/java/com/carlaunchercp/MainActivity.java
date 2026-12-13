package com.carlaunchercp;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.IntentFilter;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Car-optimised home screen: speed, radio, two music shortcuts, phone, navigation and favourites. */
public class MainActivity extends Activity implements Speedometer.Listener, CanBusReader.Listener {

    /** Icon plates: each shortcut keeps its own colour so the row reads at a glance. */
    private static final int TILE_RADIO = 0xFFFFB020;
    private static final int TILE_BT = 0xFF2F8FFF;
    private static final int TILE_MUSIC = 0xFFB07BFF;
    private static final int TILE_PHONE = 0xFF2ECC71;

    private Prefs prefs;
    private ThemePalette theme;
    private Speedometer speedometer;
    private boolean landscape;

    private SpeedGaugeView gauge;
    private TextView clockView;
    private TextView dateView;
    private EqualizerBarsView clockBars;
    private TextView maxView;
    private LinearLayout nowPlayingBlock;
    private TextView nowPlayingText;
    private GridLayout favoritesGrid;
    private ImageView playPauseIcon;
    private FrameLayout playPauseButton;
    private boolean mediaPlaying = true;
    private TileView radioTile;
    private TileView musicTile;
    private TileView music2Tile;
    private TileView navTile;
    private AudioManager audioManager;
    private SeekBar volumeBar;
    private TextView volumeValue;
    private ImageView volumeIcon;
    private boolean volumeTracking;
    private ContentObserver volumeObserver;
    private BroadcastReceiver volumeReceiver;

    /** Settings.System key of the media stream, watched so the knob keeps the slider in sync. */
    private static final String VOLUME_MUSIC_SETTING = "volume_music";
    /** Hidden framework constants, spelled out because the SDK stubs do not expose them. */
    private static final String VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION";
    private static final String EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE";
    private GridLayout canRow;
    private CanBusReader canBus;
    private CallWatch callWatch;
    private Vocali vocali;
    private TextView vocaliButton;

    private float maxSpeed = 0f;
    private boolean hasFix = false;
    private boolean permissionMissing = false;
    private boolean firstResume = true;
    private boolean resumed = false;
    /** Quando l'activity e' andata in pausa: distingue la sospensione dell'autoradio
     *  (minuti/ore, alla riaccensione la musica deve ripartire) dal ritorno da un'app. */
    private long pausedAtElapsed = 0L;
    private boolean resumeRunning = false;
    private int resumeAttempts = 0;
    private boolean resumeLaunchedApp = false;
    private boolean phoneAccessAsked = false;

    private final Handler clockHandler = new Handler(Looper.getMainLooper());
    private final Runnable clockTick = new Runnable() {
        @Override
        public void run() {
            updateClock();
            clockHandler.postDelayed(this, 10_000L);
        }
    };

    /** Safety net for units that neither broadcast nor expose the volume setting. */
    private final Runnable volumeTick = new Runnable() {
        @Override
        public void run() {
            refreshVolume();
            clockHandler.postDelayed(this, 800L);
        }
    };

    /**
     * Ripresa automatica della riproduzione all'accensione.
     *
     * <p>Prima era un singolo tasto PLAY dopo 3 secondi, una sola volta per vita
     * dell'activity: sulle autoradio che si sospendono invece di spegnersi l'activity
     * resta viva e quel tentativo non si ripeteva mai piu'; in piu' all'avvio freddo la
     * sessione media dell'altra app non esiste ancora, il tasto andava a vuoto, e il
     * ripiego apriva l'app senza poi mandarle il play (l'apertura metteva in pausa il
     * launcher, che annullava i callback). Risultato: non ripartiva mai.</p>
     *
     * <p>Ora: a ogni accensione (primo resume, ritorno dopo una pausa lunga, boot) si
     * prova per circa un minuto, ogni 2 secondi, a mandare play direttamente alla
     * sessione dell'ultima app che stava riproducendo; se dopo qualche secondo quella
     * sessione non esiste ancora, si riapre l'app e si continua a provare finche' non
     * suona. I tentativi non si annullano quando il launcher va in pausa, perche' e'
     * proprio l'apertura del player a metterlo in pausa. Si fermano appena qualcosa
     * suona, se il guidatore preme play/pausa, o a tempo scaduto.</p>
     */
    private static final long RESUME_RETRY_MS = 2_000L;
    private static final int RESUME_MAX_ATTEMPTS = 30;
    /** Dopo quanti tentativi senza sessione si riapre l'ultima app audio. */
    private static final int RESUME_LAUNCH_AFTER = 4;
    /** Pausa oltre la quale il ritorno in primo piano conta come riaccensione. */
    private static final long RESUME_LONG_PAUSE_MS = 45_000L;

    private final Runnable resumePlayback = new Runnable() {
        @Override
        public void run() {
            if (!resumeRunning) return;
            String playingPackage = MediaSessions.playingPackage(MainActivity.this);
            if (playingPackage != null || isPlaying()) {
                if (playingPackage != null) prefs.setLastMediaPackage(playingPackage);
                stopResume();
                return;
            }
            resumeAttempts++;
            if (resumeAttempts > RESUME_MAX_ATTEMPTS) {
                stopResume();
                return;
            }
            boolean sent = MediaSessions.play(MainActivity.this, prefs.lastMediaPackage());
            if (!sent) {
                // Nessuna sessione raggiungibile (o manca l'accesso alle notifiche):
                // il tasto media generico resta l'ultima possibilita', il sistema lo
                // consegna all'app che possedeva la sessione.
                MediaKeys.send(MainActivity.this, MediaKeys.PLAY);
            }
            if (!resumeLaunchedApp && resumeAttempts >= RESUME_LAUNCH_AFTER) {
                resumeLaunchedApp = true;
                launchLastAudioApp();
            }
            clockHandler.postDelayed(this, RESUME_RETRY_MS);
        }
    };

    /** Avvia (o riavvia) i tentativi di ripresa, se l'opzione e' attiva. */
    private void scheduleResume() {
        if (prefs == null || !prefs.resumeMedia() || resumeRunning) return;
        resumeRunning = true;
        resumeAttempts = 0;
        resumeLaunchedApp = false;
        clockHandler.postDelayed(resumePlayback, 1_200L);
    }

    private void stopResume() {
        resumeRunning = false;
        clockHandler.removeCallbacks(resumePlayback);
    }

    /** Riapre l'ultima app audio conosciuta, in modo che ricrei la sua sessione. */
    private void launchLastAudioApp() {
        String target = prefs.lastAudio();
        if (target != null && LauncherActions.launchComponent(this, target)) return;
        if (LauncherActions.launchPackage(this, prefs.lastMediaPackage())) return;
        // Mai aperta nessuna app audio dal launcher: prova con quelle configurate.
        if (prefs.musicTarget() != null
                && LauncherActions.launchComponent(this, prefs.musicTarget())) return;
        if (prefs.radioTarget() != null) {
            LauncherActions.launchComponent(this, prefs.radioTarget());
        }
    }

    /** Level bars only dance while something is actually playing. */
    private final Runnable audioTick = new Runnable() {
        @Override
        public void run() {
            boolean playing = audioManager != null && audioManager.isMusicActive();
            if (playing) {
                String playingPackage = MediaSessions.playingPackage(MainActivity.this);
                if (playingPackage != null) prefs.setLastMediaPackage(playingPackage);
            }
            if (clockBars != null) clockBars.setRunning(playing);
            refreshNowPlaying(playing);
            clockHandler.postDelayed(this, 1_500L);
        }
    };

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.wrap(newBase, new Prefs(newBase).language()));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        theme = ThemePalette.byId(prefs.themeId());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        vocali = Vocali.get(this);
        vocali.setListener(this::refreshVocaliButton);
        buildUi();
        // Ripristino vivavoce rimasto pendente da una chiusura precedente.
        vocali.checkPendingOnStart(this);
        refreshVocaliButton();
        speedometer = new Speedometer(this, this, prefs);
        canBus = new CanBusReader(this, this);
        callWatch = new CallWatch(this, theme);
        callWatch.start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        speedometer.start();
        refreshFavorites();
        clockTick.run();
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        audioTick.run();
        registerVolumeObserver();
        refreshVolume();
        volumeTick.run();
        canBus.start();
        // Re-checks the setting and its permissions: the driver may have just granted them.
        if (callWatch != null) callWatch.start();
        CallWatch.launcherShown();
        if (vocali != null) vocali.onAppResume(this);
        askPhoneAccess();
        applyImmersive();
        resumed = true;
        // Ripresa a ogni accensione: al primo avvio e quando si torna dopo una pausa
        // lunga (l'autoradio era sospesa a auto spenta). Il ritorno rapido da un'app
        // non deve far ripartire la musica se il guidatore l'aveva messa in pausa.
        long pausedFor = pausedAtElapsed == 0L ? 0L
                : SystemClock.elapsedRealtime() - pausedAtElapsed;
        if (firstResume || pausedFor >= RESUME_LONG_PAUSE_MS) scheduleResume();
        firstResume = false;
    }

    @Override
    protected void onPause() {
        super.onPause();
        speedometer.stop();
        clockHandler.removeCallbacks(clockTick);
        clockHandler.removeCallbacks(audioTick);
        clockHandler.removeCallbacks(volumeTick);
        // I tentativi di ripresa NON si annullano qui: aprire il player mette in pausa
        // il launcher, ed e' proprio dopo quell'apertura che serve mandare il play.
        pausedAtElapsed = SystemClock.elapsedRealtime();
        resumed = false;
        if (clockBars != null) clockBars.setRunning(false);
        unregisterVolumeObserver();
        canBus.stop();
    }

    @Override
    protected void onDestroy() {
        stopResume();
        if (vocali != null) vocali.onAppDestroy(this);
        super.onDestroy();
        // The call screen is anchored to this activity's windows.
        if (callWatch != null) callWatch.stop();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // Arrivo dal ricevitore di boot: e' un'accensione, la traccia deve ripartire.
        if (intent != null && intent.getBooleanExtra(BootReceiver.EXTRA_AUTO_RESUME, false)) {
            scheduleResume();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersive();
    }

    @Override
    public void onBackPressed() {
        // Home screen: back does nothing, as on every car launcher.
    }

    private void applyImmersive() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    /**
     * The call screen can answer and hang up through the unit's own notification, but for the
     * calls it never announces it needs the phone state. Asked once per launch, right after the
     * option has been turned on, and never again if the driver says no.
     */
    private void askPhoneAccess() {
        if (phoneAccessAsked || !prefs.callWatch()) return;
        phoneAccessAsked = true;
        try {
            if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                    == PackageManager.PERMISSION_GRANTED) {
                return;
            }
            requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE,
                    Manifest.permission.ANSWER_PHONE_CALLS}, 42);
        } catch (Exception ignored) {
            // Firmware without telephony: the notification path still feeds the call screen.
        }
    }

    // ------------------------------------------------------------------ layout

    private void buildUi() {
        landscape = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        int tileCell = tileCellSize(landscape);

        FrameLayout rootFrame = new FrameLayout(this);
        CarBackgroundView backdrop = new CarBackgroundView(this);
        backdrop.setTheme(theme);
        rootFrame.addView(backdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));


        // Slim animated band along the bottom edge: the body stops just above it.
        int stripHeight = Ui.dp(this, landscape ? 48 : 62);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(this, 22), Ui.dp(this, 6), Ui.dp(this, 22), stripHeight + Ui.dp(this, 8));
        content.addView(buildHeader(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);

        LinearLayout.LayoutParams speedLp = landscape
                ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.32f)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 360));
        body.addView(buildSpeedCard(), speedLp);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.addView(buildTiles(landscape, tileCell), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                landscape ? tileCell : ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams favoritesLp = landscape
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        favoritesLp.topMargin = Ui.dp(this, 10);
        right.addView(buildFavoritesCard(landscape), favoritesLp);

        LinearLayout.LayoutParams rightLp = landscape
                ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.68f)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        if (landscape) rightLp.leftMargin = Ui.dp(this, 18);
        body.addView(right, rightLp);

        LinearLayout.LayoutParams bodyLp = landscape
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = Ui.dp(this, 10);
        content.addView(body, bodyLp);

        View contentRoot = content;
        if (!landscape) {
            ScrollView scroll = new ScrollView(this);
            scroll.setFillViewport(true);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.addView(content, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            contentRoot = scroll;
        }
        rootFrame.addView(contentRoot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        rootFrame.addView(buildBottomStrip(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, stripHeight, Gravity.BOTTOM));
        setContentView(rootFrame);

        content.setAlpha(0f);
        content.setTranslationY(Ui.dp(this, 10));
        content.animate().alpha(1f).translationY(0f).setDuration(320).start();
        updateClock();
    }

    /** Height of a shortcut tile: taller than it is wide, so the five keys dominate the panel. */
    private int tileCellSize(boolean landscape) {
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int gap = Ui.dp(this, landscape ? 12 : 10);
        if (landscape) {
            int rightWidth = Math.round((screenWidth - Ui.dp(this, 44) - Ui.dp(this, 18)) * 0.68f);
            int width = (rightWidth - gap * 4) / 5;
            int cell = Math.round(width * 1.34f);
            return Math.max(Ui.dp(this, 132), Math.min(cell, Ui.dp(this, 196)));
        }
        int cell = (screenWidth - Ui.dp(this, 44) - gap) / 2;
        return Math.max(Ui.dp(this, 110), cell);
    }

    private View buildHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        clockView = Ui.text(this, "--:--", landscape ? 68f : 56f, 0xFFFFFFFF, Ui.displayBold(this));
        clockView.setLetterSpacing(0.01f);
        clockView.setShadowLayer(Ui.dp(this, 10), 0f, Ui.dp(this, 2), 0xB3000000);

        dateView = Ui.text(this, "", landscape ? 25f : 20f, 0xFFF0F4FA, Ui.display(this));
        dateView.setLetterSpacing(0.02f);
        dateView.setShadowLayer(Ui.dp(this, 8), 0f, Ui.dp(this, 2), 0xB3000000);

        clockBars = new EqualizerBarsView(this);
        clockBars.setAccent(theme.accent);
        clockBars.setRunning(false);
        LinearLayout.LayoutParams barsLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 42), Ui.dp(this, 32));
        barsLp.leftMargin = Ui.dp(this, 14);

        LinearLayout clockBlock = new LinearLayout(this);
        clockBlock.setOrientation(LinearLayout.VERTICAL);
        if (landscape) {
            LinearLayout clockRow = new LinearLayout(this);
            clockRow.setOrientation(LinearLayout.HORIZONTAL);
            clockRow.setGravity(Gravity.CENTER_VERTICAL);
            clockRow.addView(clockView);
            LinearLayout.LayoutParams dateLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dateLp.leftMargin = Ui.dp(this, 16);
            clockRow.addView(dateView, dateLp);
            clockRow.addView(clockBars, barsLp);
            clockBlock.addView(clockRow);
        } else {
            clockBlock.addView(clockView);
            LinearLayout dateRow = new LinearLayout(this);
            dateRow.setOrientation(LinearLayout.HORIZONTAL);
            dateRow.setGravity(Gravity.CENTER_VERTICAL);
            dateRow.addView(dateView);
            dateRow.addView(clockBars, barsLp);
            LinearLayout.LayoutParams dateRowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dateRowLp.topMargin = Ui.dp(this, 2);
            clockBlock.addView(dateRow, dateRowLp);
        }
        header.addView(clockBlock);

        // The space the transport keys used to take now names what is on air: the track the
        // player reports, the station of the radio, or the app that owns the sound.
        nowPlayingBlock = new LinearLayout(this);
        nowPlayingBlock.setOrientation(LinearLayout.VERTICAL);
        nowPlayingBlock.setGravity(Gravity.CENTER_VERTICAL);
        nowPlayingBlock.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 12), 0);
        nowPlayingBlock.setVisibility(View.INVISIBLE);

        TextView nowPlayingLabel = Ui.text(this, getString(R.string.now_playing),
                landscape ? 14f : 12f, theme.accent, Ui.displayBold(this));
        nowPlayingLabel.setLetterSpacing(0.2f);
        nowPlayingBlock.addView(nowPlayingLabel);

        nowPlayingText = Ui.text(this, "", landscape ? 32f : 23f, 0xFFFFFFFF, Ui.displayBold(this));
        nowPlayingText.setSingleLine(true);
        nowPlayingText.setEllipsize(TextUtils.TruncateAt.END);
        nowPlayingText.setShadowLayer(Ui.dp(this, 8), 0f, Ui.dp(this, 2), 0xB3000000);
        nowPlayingBlock.addView(nowPlayingText);

        nowPlayingBlock.setClickable(true);
        nowPlayingBlock.setOnClickListener(v -> onNowPlayingTap());
        header.addView(nowPlayingBlock, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // The mute and power-off keys are gone: this firmware crashes the launcher on the
        // system mute call and does not let apps power the unit off. In their place sits a
        // key to the Android settings, which the firmware otherwise hides. Mute is still one
        // swipe away on the volume slider (level 0 shows MUTED) and power has its own key on
        // the unit.
        // Tasto VOCALI: scollega solo il vivavoce (HFP) cosi' i vocali WhatsApp
        // usano il microfono del telefono; l'audio media resta collegato.
        vocaliButton = buildVocaliButton();
        LinearLayout.LayoutParams vocaliLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 54));
        vocaliLp.rightMargin = Ui.dp(this, 12);
        header.addView(vocaliButton, vocaliLp);

        View settingsButton = roundButton(R.drawable.ic_settings, 0, v -> openSystemSettings());
        LinearLayout.LayoutParams settingsLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 54), Ui.dp(this, 54));
        settingsLp.rightMargin = Ui.dp(this, 12);
        header.addView(settingsButton, settingsLp);

        View themeButton = roundButton(R.drawable.ic_palette, 0, v ->
                ThemePanel.show(this, theme, palette -> {
                    prefs.setThemeId(palette.id);
                    recreate();
                }));
        LinearLayout.LayoutParams themeLp = new LinearLayout.LayoutParams(Ui.dp(this, 54), Ui.dp(this, 54));
        themeLp.rightMargin = Ui.dp(this, 10);
        header.addView(themeButton, themeLp);

        View appsButton = roundButton(R.drawable.ic_apps_grid, 0, v ->
                AllAppsDialog.show(this, theme, getString(R.string.app_picker_title)));
        header.addView(appsButton, new LinearLayout.LayoutParams(Ui.dp(this, 54), Ui.dp(this, 54)));

        // Thin accent streaks rising behind the header. The band hugs the header itself, so on
        // screen the top stays a slim bar and the body keeps the height.
        FrameLayout headerZoneBox = new FrameLayout(this);
        SmokeView headerSmoke = new SmokeView(this);
        headerSmoke.setTheme(theme);
        headerZoneBox.addView(headerSmoke, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, landscape ? 82 : 100), Gravity.TOP));

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        headerZoneBox.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));
        // Measure the header row and size the streak band to it, so no empty band sits below.
        column.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int band = bottom - top + Ui.dp(this, 4);
            ViewGroup.LayoutParams lp = headerSmoke.getLayoutParams();
            if (lp.height != band) {
                lp.height = band;
                headerSmoke.setLayoutParams(lp);
            }
        });
        return headerZoneBox;
    }

    /** Same streaks as the header, in a slim band along the bottom edge of the screen. */
    private View buildBottomStrip() {
        SmokeView bodySmoke = new SmokeView(this);
        bodySmoke.setTheme(theme);
        bodySmoke.setAnchorBottom(true);
        FrameLayout strip = new FrameLayout(this);
        strip.setAlpha(0.92f);
        strip.addView(bodySmoke, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return strip;
    }

    /**
     * Back, play/pause and next: keys for whichever app owns the media session. They sit under
     * the speed readout and share its width, so each one is a wide target the driver can hit
     * without aiming.
     */
    private View buildTransport() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int height = Ui.dp(this, landscape ? 78 : 70);

        row.addView(mediaButton(R.drawable.ic_media_prev, R.string.media_previous,
                MediaKeys.PREVIOUS, false), transportParams(height, 0));
        row.addView(mediaButton(R.drawable.ic_media_pause, R.string.media_pause,
                MediaKeys.PLAY_PAUSE, true), transportParams(height, 10));
        row.addView(mediaButton(R.drawable.ic_media_next, R.string.media_next,
                MediaKeys.NEXT, false), transportParams(height, 10));
        return row;
    }

    private LinearLayout.LayoutParams transportParams(int height, int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, height, 1f);
        lp.leftMargin = Ui.dp(this, leftMarginDp);
        return lp;
    }

    private FrameLayout mediaButton(int iconRes, int descriptionRes, final int keyCode,
                                    boolean primary) {
        FrameLayout box = new FrameLayout(this);
        box.setBackground(primary
                ? Ui.card(this, Ui.mix(theme.accent, 0xFFFFFFFF, 0.30f), Ui.darken(theme.accent, 0.10f),
                999f, 0xFFFFFFFF, 2.5f, theme.withAlpha(0x80))
                : Ui.card(this, 0x38FFFFFF, 0x24FFFFFF, 999f, 0xB3FFFFFF, 2f, theme.withAlpha(0x55)));
        ImageView icon = Ui.icon(this, iconRes, primary ? 42f : 36f, 0xFFFFFFFF);
        int iconSize = Ui.dp(this, primary ? 42 : 36);
        box.addView(icon, new FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER));
        box.setContentDescription(getString(descriptionRes));
        box.setClickable(true);
        box.setFocusable(true);
        box.setOnClickListener(v -> {
            // Il guidatore ha preso in mano la riproduzione: niente ripresa automatica
            // che gli vada contro.
            if (primary) stopResume();
            MediaKeys.send(this, keyCode);
            if (primary) togglePlayPause();
        });
        Ui.pressScale(box);
        if (primary) {
            playPauseIcon = icon;
            playPauseButton = box;
        }
        return box;
    }

    // --------------------------------------------------------------- now playing

    /**
     * Names what is on air in the space the transport keys left free beside the clock: the track
     * and the artist the player reports, or the station of the radio, and when neither can be
     * read the app that owns the sound. The same reading lights the shortcut of that app.
     */
    private void refreshNowPlaying(boolean playing) {
        NowPlaying.Snapshot snapshot = NowPlaying.current();
        String packageName = playing && snapshot != null ? snapshot.packageName : null;
        if (playing && packageName == null) packageName = packageOf(prefs.lastAudio());

        if (nowPlayingText != null) {
            String line = null;
            if (playing && snapshot != null && !snapshot.isEmpty()) {
                line = snapshot.line();
            } else if (playing && packageName != null) {
                line = LauncherActions.packageLabel(this, packageName);
            }
            boolean show = playing && !TextUtils.isEmpty(line);
            nowPlayingText.setText(show ? line : "");
            if (nowPlayingBlock != null) {
                nowPlayingBlock.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
            }
        }
        highlightRunning(packageName);
    }

    /** Lit plate on the shortcut that is playing; every other key stays dark. */
    private void highlightRunning(String packageName) {
        boolean known = packageName != null && !packageName.isEmpty();
        if (radioTile != null) {
            radioTile.setRunning(known && packageName.equals(packageOf(prefs.radioTarget())));
        }
        if (musicTile != null) {
            musicTile.setRunning(known && packageName.equals(packageOf(prefs.musicTarget())));
        }
        if (music2Tile != null) {
            music2Tile.setRunning(known && packageName.equals(packageOf(prefs.musicTarget2())));
        }
    }

    /** Track titles need notification access: the first tap asks for it, later ones open the app. */
    private void onNowPlayingTap() {
        if (!NowPlaying.hasAccess(this)) {
            Toast.makeText(this, R.string.now_playing_hint, Toast.LENGTH_LONG).show();
            NowPlaying.requestAccess(this);
            return;
        }
        String target = prefs.lastAudio();
        if (target != null) LauncherActions.launchComponent(this, target);
    }

    /** Flips the glyph after a press; the player itself stays the source of truth. */
    private void togglePlayPause() {
        mediaPlaying = !mediaPlaying;
        if (playPauseIcon != null) {
            playPauseIcon.setImageResource(mediaPlaying
                    ? R.drawable.ic_media_pause : R.drawable.ic_media_play);
        }
        if (playPauseButton != null) {
            playPauseButton.setContentDescription(getString(mediaPlaying
                    ? R.string.media_pause : R.string.media_play));
        }
    }

    /**
     * Tasto grande VOCALI nell'intestazione: alto contrasto come il resto del
     * restyling, verde pieno quando i vocali sono attivi (con conto alla
     * rovescia del ripristino automatico). Tocco: attiva/riattiva vivavoce.
     * Pressione lunga: stato dettagliato e diagnostica.
     */
    private TextView buildVocaliButton() {
        TextView button = Ui.text(this, "VOCALI", landscape ? 25f : 22f,
                0xFFF7FAFF, Ui.displayBold(this));
        button.setGravity(Gravity.CENTER);
        button.setLetterSpacing(0.06f);
        button.setPadding(Ui.dp(this, 22), 0, Ui.dp(this, 22), 0);
        button.setMinWidth(Ui.dp(this, landscape ? 168 : 150));
        button.setClickable(true);
        button.setOnClickListener(v -> vocali.tap(this));
        button.setOnLongClickListener(v -> {
            vocali.showDetails(this);
            return true;
        });
        Ui.pressScale(button);
        return button;
    }

    private void refreshVocaliButton() {
        if (vocaliButton == null || vocali == null) return;
        vocaliButton.setText(vocali.buttonLabel());
        if (vocali.isVocaliActive()) {
            vocaliButton.setTextColor(0xFF06130B);
            vocaliButton.setBackground(Ui.card(this, 0xFF2ECC71, 0xFF1DB954, 999f,
                    0xFF7DFFB0, 2f, 0x33000000));
        } else {
            vocaliButton.setTextColor(0xFFF7FAFF);
            vocaliButton.setBackground(Ui.card(this, Ui.CARD_TOP, Ui.CARD_BOTTOM, 999f,
                    theme.accent, 2f, theme.withAlpha(0x55)));
        }
        vocaliButton.setContentDescription(vocali.statusText());
    }

    private View roundButton(int iconRes, int tint, View.OnClickListener listener) {
        FrameLayout box = new FrameLayout(this);
        box.setBackground(Ui.card(this, 0x2EFFFFFF, 0x1CFFFFFF, 999f, 0x66FFFFFF, 1.5f,
                theme.withAlpha(0x55)));
        box.addView(Ui.icon(this, iconRes, 30f, tint),
                new FrameLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 30), Gravity.CENTER));
        box.setClickable(true);
        box.setOnClickListener(listener);
        Ui.pressScale(box);
        return box;
    }

    private View buildSpeedCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 18);
        card.setPadding(pad, pad, pad, Ui.dp(this, 8));
        card.setBackground(Ui.card(this, Ui.CARD_TOP, Ui.CARD_BOTTOM, 28f, Ui.CARD_STROKE, 1.5f, 0));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView label = Ui.text(this, getString(R.string.speed_label), 17f, 0xFFE4EAF3,
                Ui.displayBold(this));
        label.setLetterSpacing(0.18f);
        head.addView(label, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        maxView = Ui.text(this, getString(R.string.speed_max, 0), 16f, theme.accent,
                Ui.displayBold(this));
        maxView.setLetterSpacing(0.1f);
        head.addView(maxView);

        card.addView(head);

        gauge = new SpeedGaugeView(this);
        gauge.setTheme(theme);
        card.addView(gauge, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Everything the car bus sends, in two compact columns right under the speed readout.
        canRow = new GridLayout(this);
        canRow.setColumnCount(2);
        canRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams canLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        canLp.topMargin = Ui.dp(this, 2);
        canLp.bottomMargin = Ui.dp(this, 6);
        card.addView(canRow, canLp);

        // Transport keys under the speed readout, where the hand falls without looking up.
        LinearLayout.LayoutParams transportLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        transportLp.topMargin = Ui.dp(this, 8);
        card.addView(buildTransport(), transportLp);
        return card;
    }

    private View buildTiles(boolean landscape, int cell) {
        radioTile = makeTile(R.drawable.ic_radio, R.string.tile_radio, TILE_RADIO);
        radioTile.setOnClickListener(v -> openRadio());
        radioTile.setOnLongClickListener(v -> {
            chooseRadioApp();
            return true;
        });

        musicTile = makeTile(R.drawable.ic_bluetooth, R.string.tile_music, TILE_BT);
        musicTile.setOnClickListener(v -> openMusic());
        musicTile.setOnLongClickListener(v -> {
            chooseMusicApp();
            return true;
        });

        music2Tile = makeTile(R.drawable.ic_music, R.string.tile_music_2, TILE_MUSIC);
        music2Tile.setOnClickListener(v -> openMusic2());
        music2Tile.setOnLongClickListener(v -> {
            chooseMusic2App();
            return true;
        });

        TileView phoneTile = makeTile(R.drawable.ic_phone, R.string.tile_phone, TILE_PHONE);
        phoneTile.setOnClickListener(v -> LauncherActions.openDialer(this));

        navTile = makeTile(R.drawable.ic_navigation, R.string.tile_nav, theme.accent);
        navTile.setOnClickListener(v -> openNavigation());
        navTile.setOnLongClickListener(v -> {
            chooseNavApp();
            return true;
        });

        if (landscape) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            TileView[] tiles = {radioTile, musicTile, music2Tile, phoneTile, navTile};
            for (int i = 0; i < tiles.length; i++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, cell, 1f);
                if (i > 0) lp.leftMargin = Ui.dp(this, 12);
                row.addView(tiles[i], lp);
            }
            return row;
        }

        LinearLayout stack = new LinearLayout(this);
        stack.setOrientation(LinearLayout.VERTICAL);
        stack.addView(tilePair(radioTile, musicTile, cell, 0));
        stack.addView(tilePair(music2Tile, phoneTile, cell, Ui.dp(this, 10)));
        stack.addView(tilePair(navTile, null, cell, Ui.dp(this, 10)));
        return stack;
    }

    private TileView makeTile(int iconRes, int titleRes, int accentColor) {
        TileView tile = new TileView(this, theme, accentColor);
        tile.setData(iconRes, getString(titleRes));
        return tile;
    }

    private View tilePair(TileView left, TileView right, int cell, int topMargin) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(left, new LinearLayout.LayoutParams(0, cell, 1f));
        LinearLayout.LayoutParams secondLp = new LinearLayout.LayoutParams(0, cell, 1f);
        secondLp.leftMargin = Ui.dp(this, 10);
        row.addView(right != null ? right : new View(this), secondLp);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, cell);
        rowLp.topMargin = topMargin;
        row.setLayoutParams(rowLp);
        return row;
    }

    private View buildFavoritesCard(boolean landscape) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 14);
        card.setPadding(pad, pad, pad, Ui.dp(this, 10));
        card.setBackground(Ui.card(this, Ui.CARD_TOP, Ui.CARD_BOTTOM, 28f, Ui.CARD_STROKE, 1.5f, 0));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView label = Ui.text(this, getString(R.string.favorites_title), 25f, 0xFFF4F7FB,
                Ui.displayBold(this));
        label.setLetterSpacing(0.18f);
        head.addView(label, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView edit = Ui.text(this, getString(R.string.favorites_edit), 19f, theme.accent,
                Ui.displayBold(this));
        edit.setPadding(Ui.dp(this, 10), Ui.dp(this, 2), 0, Ui.dp(this, 2));
        edit.setClickable(true);
        edit.setOnClickListener(v -> addFavorite());
        head.addView(edit);

        card.addView(head);

        favoritesGrid = new GridLayout(this);
        favoritesGrid.setColumnCount(landscape ? 3 : 6);
        LinearLayout.LayoutParams gridLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                landscape ? 0 : ViewGroup.LayoutParams.WRAP_CONTENT,
                landscape ? 1f : 0f);
        gridLp.topMargin = Ui.dp(this, 4);
        card.addView(favoritesGrid, gridLp);

        // Music volume, right under the highlighted apps, so the cabin level is one touch away.
        LinearLayout.LayoutParams volumeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        volumeLp.topMargin = Ui.dp(this, 4);
        card.addView(buildVolumeRow(), volumeLp);

        return card;
    }

    /** Speaker glyph, slider and the level number the system itself uses, plus the power keys. */
    private View buildVolumeRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(this, 2), 0, 0);

        volumeIcon = Ui.icon(this, R.drawable.ic_volume, 24f, theme.accent);
        row.addView(volumeIcon, new LinearLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24)));

        volumeBar = new SeekBar(this);
        volumeBar.setMax(1);
        volumeBar.setProgress(0);
        volumeBar.setProgressTintList(ColorStateList.valueOf(theme.accent));
        volumeBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x66FFFFFF));
        volumeBar.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        volumeBar.setContentDescription(getString(R.string.volume));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1f);
        barLp.leftMargin = Ui.dp(this, 8);
        barLp.rightMargin = Ui.dp(this, 4);
        row.addView(volumeBar, barLp);

        volumeValue = Ui.text(this, "--", 18f, 0xFFF4F7FB, Ui.displayBold(this));
        volumeValue.setGravity(Gravity.END);
        volumeValue.setMinWidth(Ui.dp(this, 34));
        row.addView(volumeValue);

        volumeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) applyVolume(progress);
                showVolumeLevel(progress, seekBar.getMax(), progress == 0);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                volumeTracking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                volumeTracking = false;
                refreshVolume();
            }
        });

        return row;
    }

    /** Shows the step number exactly as the system numbers it (e.g. 10 of 30). */
    private void showVolumeLevel(int level, int max, boolean muted) {
        if (volumeValue == null) return;
        volumeValue.setText(muted ? getString(R.string.mute_short) : String.valueOf(level));
        volumeValue.setTextColor(muted ? 0xFFBCC6D6 : 0xFFF4F7FB);
        if (volumeIcon != null) {
            volumeIcon.setImageTintList(ColorStateList.valueOf(
                    muted ? 0xFFC9D2E0 : theme.accent));
        }
    }

    /** Reads the current media level into the slider, without pushing it back to the system. */
    private void refreshVolume() {
        if (volumeBar == null || volumeTracking) return;
        AudioManager manager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (manager == null) return;
        int max = Math.max(1, manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        int level = Math.max(0, Math.min(max, manager.getStreamVolume(AudioManager.STREAM_MUSIC)));
        if (volumeBar.getMax() != max) volumeBar.setMax(max);
        if (volumeBar.getProgress() != level) volumeBar.setProgress(level);
        // Units that ignore the mute request still drop the level to zero: both count as mute.
        boolean muted = manager.isStreamMute(AudioManager.STREAM_MUSIC) || level == 0;
        showVolumeLevel(level, max, muted);
    }

    private void applyVolume(int level) {
        AudioManager manager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (manager == null) return;
        // A slider move always means "I want to hear this level", so drop a previous mute.
        if (manager.isStreamMute(AudioManager.STREAM_MUSIC)) {
            manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
        }
        manager.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0);
        refreshVolume();
    }

    /**
     * The knob on the car unit changes the level behind our back: watch the system volume
     * setting and the volume broadcast so the slider follows in real time.
     */
    private void registerVolumeObserver() {
        if (volumeObserver == null) {
            volumeObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override
                public void onChange(boolean selfChange) {
                    refreshVolume();
                }
            };
        }
        try {
            getContentResolver().registerContentObserver(
                    android.provider.Settings.System.getUriFor(VOLUME_MUSIC_SETTING),
                    false, volumeObserver);
        } catch (Exception ignored) {
            // Some units do not expose the setting: the broadcast below still covers the knob.
        }

        if (volumeReceiver == null) {
            volumeReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null) return;
                    if (VOLUME_CHANGED_ACTION.equals(intent.getAction())) {
                        int stream = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1);
                        if (stream == AudioManager.STREAM_MUSIC) refreshVolume();
                    } else if (AudioManager.RINGER_MODE_CHANGED_ACTION.equals(intent.getAction())) {
                        refreshVolume();
                    }
                }
            };
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction(VOLUME_CHANGED_ACTION);
        filter.addAction(AudioManager.RINGER_MODE_CHANGED_ACTION);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(volumeReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(volumeReceiver, filter);
            }
        } catch (Exception ignored) {
            // Receiver already registered or blocked by the unit.
        }
    }

    private void unregisterVolumeObserver() {
        if (volumeObserver != null) {
            try {
                getContentResolver().unregisterContentObserver(volumeObserver);
            } catch (Exception ignored) {
            }
        }
        if (volumeReceiver != null) {
            try {
                unregisterReceiver(volumeReceiver);
            } catch (Exception ignored) {
            }
        }
    }

    // --------------------------------------------------------------- settings

    /**
     * Opens the head unit's own Android settings. These firmwares hide the settings launcher,
     * so a couple of intents are tried before giving up and telling the driver that the unit
     * does not export one.
     */
    private void openSystemSettings() {
        String[] actions = {
                android.provider.Settings.ACTION_SETTINGS,
                "android.settings.SETTINGS",
                "com.android.settings.SETTINGS"
        };
        for (String action : actions) {
            try {
                Intent intent = new Intent(action);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
                return;
            } catch (Exception ignored) {
                // Try the next intent: some firmwares only export their own settings screen.
            }
        }
        Toast.makeText(this, R.string.settings_unavailable, Toast.LENGTH_LONG).show();
    }

    // ------------------------------------------------------------- favourites

    private void refreshFavorites() {
        if (favoritesGrid == null) return;
        favoritesGrid.removeAllViews();
        List<String> favorites = prefs.favorites();
        int maxColumns = landscape ? 3 : 6;
        // A full wide row already holds three apps. The "+" key would drop them into two short
        // rows, so it steps aside (the "Edit" key in the header still adds the next one) and the
        // three keep the whole row: bigger cells, bigger icons and names.
        boolean rowFull = landscape && !favorites.isEmpty() && favorites.size() % maxColumns == 0;
        boolean showAdd = favorites.size() < Prefs.MAX_FAVORITES && !rowFull;
        int cells = favorites.size() + (showAdd ? 1 : 0);
        int columns = Math.max(1, Math.min(maxColumns, cells));
        boolean roomy = landscape && cells <= maxColumns;
        favoritesGrid.setColumnCount(columns);

        for (String flattened : favorites) {
            favoritesGrid.addView(landscape ? wideAppCell(flattened, roomy) : appColumnCell(flattened),
                    gridCellParams());
        }
        if (showAdd) {
            favoritesGrid.addView(addCell(roomy), gridCellParams());
        }
        int remainder = cells % columns;
        if (remainder != 0) {
            for (int i = 0; i < columns - remainder; i++) {
                favoritesGrid.addView(new View(this), gridCellParams());
            }
        }
    }

    private GridLayout.LayoutParams gridCellParams() {
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = 0;
        lp.height = landscape ? 0 : ViewGroup.LayoutParams.WRAP_CONTENT;
        lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1, 1f);
        if (landscape) lp.rowSpec = GridLayout.spec(GridLayout.UNDEFINED, 1, 1f);
        lp.setMargins(Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3));
        return lp;
    }

    /**
     * Landscape cell: icon and name on one line, like a dashboard shortcut. A row on its own
     * (up to three apps) has the card's full height, so the icon and the name grow with it.
     */
    private View wideAppCell(final String flattened, boolean roomy) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.HORIZONTAL);
        cell.setGravity(Gravity.CENTER_VERTICAL);
        cell.setPadding(Ui.dp(this, roomy ? 14 : 10), 0, Ui.dp(this, roomy ? 14 : 10), 0);
        cell.setBackground(Ui.card(this, 0x2BFFFFFF, 0x1AFFFFFF, 16f, theme.withAlpha(0x8C), 1.5f,
                theme.withAlpha(0x33)));

        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        try {
            icon.setImageDrawable(getPackageManager()
                    .getApplicationIcon(packageOf(flattened)));
        } catch (Exception e) {
            icon.setImageResource(R.drawable.ic_apps_grid);
        }
        int iconSize = Ui.dp(this, roomy ? 58 : 46);
        cell.addView(icon, new LinearLayout.LayoutParams(iconSize, iconSize));

        TextView label = Ui.text(this, LauncherActions.appLabel(this, flattened), roomy ? 26f : 23f,
                0xFFF7FAFF, Ui.display(this));
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        labelLp.leftMargin = Ui.dp(this, roomy ? 14 : 12);
        cell.addView(label, labelLp);

        cell.setClickable(true);
        cell.setOnClickListener(v -> LauncherActions.launchComponent(this, flattened));
        cell.setOnLongClickListener(v -> {
            showFavoriteMenu(flattened);
            return true;
        });
        Ui.pressScale(cell);
        return cell;
    }

    /** Portrait cell: icon above the name. */
    private View appColumnCell(final String flattened) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);

        int boxSize = Ui.dp(this, 78);
        FrameLayout box = new FrameLayout(this);
        box.setBackground(Ui.shape(theme.withAlpha(0x38), 18f, this, theme.withAlpha(0xA6), 2f));
        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        try {
            icon.setImageDrawable(getPackageManager().getApplicationIcon(packageOf(flattened)));
        } catch (Exception e) {
            icon.setImageResource(R.drawable.ic_apps_grid);
        }
        box.addView(icon, new FrameLayout.LayoutParams(Ui.dp(this, 54), Ui.dp(this, 54), Gravity.CENTER));
        cell.addView(box, new LinearLayout.LayoutParams(boxSize, boxSize));

        TextView label = Ui.text(this, LauncherActions.appLabel(this, flattened), 17f,
                0xFFD9E0EC, Ui.medium(this));
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = Ui.dp(this, 6);
        cell.addView(label, labelLp);

        cell.setClickable(true);
        cell.setOnClickListener(v -> LauncherActions.launchComponent(this, flattened));
        cell.setOnLongClickListener(v -> {
            showFavoriteMenu(flattened);
            return true;
        });
        Ui.pressScale(cell);
        return cell;
    }

    private View addCell(boolean roomy) {
        String add = getString(R.string.favorites_add);
        if (landscape) {
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.HORIZONTAL);
            cell.setGravity(Gravity.CENTER_VERTICAL);
            cell.setPadding(Ui.dp(this, roomy ? 14 : 10), 0, Ui.dp(this, roomy ? 14 : 10), 0);
            cell.setBackground(Ui.card(this, theme.withAlpha(0x33), theme.withAlpha(0x21), 16f,
                    theme.withAlpha(0x99), 1.5f, theme.withAlpha(0x40)));
            int addIcon = Ui.dp(this, roomy ? 30 : 26);
            cell.addView(Ui.icon(this, R.drawable.ic_add, roomy ? 30f : 26f, theme.accent),
                    new LinearLayout.LayoutParams(addIcon, addIcon));
            TextView label = Ui.text(this, add, roomy ? 26f : 23f, theme.accent,
                    Ui.medium(this));
            LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            labelLp.leftMargin = Ui.dp(this, roomy ? 14 : 12);
            cell.addView(label, labelLp);
            cell.setClickable(true);
            cell.setOnClickListener(v -> addFavorite());
            Ui.pressScale(cell);
            return cell;
        }

        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);

        int boxSize = Ui.dp(this, 66);
        FrameLayout box = new FrameLayout(this);
        box.setBackground(Ui.shape(theme.withAlpha(0x33), 16f, this, theme.withAlpha(0x99), 1.5f));
        box.addView(Ui.icon(this, R.drawable.ic_add, 30f, theme.accent),
                new FrameLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 30), Gravity.CENTER));
        cell.addView(box, new LinearLayout.LayoutParams(boxSize, boxSize));

        TextView label = Ui.text(this, add, 17f, theme.accent, Ui.display(this));
        label.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = Ui.dp(this, 6);
        cell.addView(label, labelLp);

        cell.setClickable(true);
        cell.setOnClickListener(v -> addFavorite());
        Ui.pressScale(cell);
        return cell;
    }

    private void addFavorite() {
        AppPickerDialog.show(this, theme, getString(R.string.add_favorite_title), component -> {
            prefs.addFavorite(component.flattenToString());
            refreshFavorites();
        });
    }

    private void showFavoriteMenu(final String flattened) {
        final int index = prefs.favorites().indexOf(flattened);
        new AlertDialog.Builder(this)
                .setTitle(Ui.caps(LauncherActions.appLabel(this, flattened)))
                .setItems(new String[]{Ui.caps(getString(R.string.replace_app)),
                                Ui.caps(getString(R.string.remove_favorite))},
                        (dialog, which) -> {
                            if (which == 0) {
                                AppPickerDialog.show(this, theme, getString(R.string.choose_app), component -> {
                                    prefs.replaceFavorite(index, component.flattenToString());
                                    refreshFavorites();
                                });
                            } else {
                                prefs.removeFavorite(index);
                                refreshFavorites();
                            }
                        })
                .show();
    }

    private String packageOf(String flattened) {
        ComponentName component = ComponentName.unflattenFromString(flattened == null ? "" : flattened);
        return component == null ? "" : component.getPackageName();
    }

    // ------------------------------------------------------------------ actions

    private boolean isPlaying() {
        try {
            return audioManager != null && audioManager.isMusicActive();
        } catch (Exception e) {
            return false;
        }
    }

    private void openRadio() {
        if (LauncherActions.openRadio(this, prefs)) {
            prefs.setLastAudio(prefs.radioTarget());
            return;
        }
        chooseRadioApp();
    }

    private void chooseRadioApp() {
        AppPickerDialog.show(this, theme, getString(R.string.choose_radio), component -> {
            prefs.setRadioTarget(component.flattenToString());
            prefs.setLastAudio(component.flattenToString());
        });
    }

    private void openMusic() {
        if (LauncherActions.openMusic(this, prefs)) {
            prefs.setLastAudio(prefs.musicTarget());
            return;
        }
        chooseMusicApp();
    }

    private void chooseMusicApp() {
        AppPickerDialog.show(this, theme, getString(R.string.choose_music), component -> {
            prefs.setMusicTarget(component.flattenToString());
            prefs.setLastAudio(component.flattenToString());
            LauncherActions.launchComponent(this, component.flattenToString());
        });
    }

    private void openMusic2() {
        String saved = prefs.musicTarget2();
        if (saved != null && LauncherActions.launchComponent(this, saved)) {
            prefs.setLastAudio(saved);
            return;
        }
        chooseMusic2App();
    }

    private void chooseMusic2App() {
        AppPickerDialog.show(this, theme, getString(R.string.choose_music_2), component -> {
            prefs.setMusicTarget2(component.flattenToString());
            prefs.setLastAudio(component.flattenToString());
            LauncherActions.launchComponent(this, component.flattenToString());
        });
    }

    private void openNavigation() {
        if (LauncherActions.openNavigation(this, prefs)) {
            return;
        }
        chooseNavApp();
    }

    private void chooseNavApp() {
        AppPickerDialog.show(this, theme, getString(R.string.choose_nav), component -> {
            prefs.setNavTarget(component.flattenToString());
            LauncherActions.launchComponent(this, component.flattenToString());
        });
    }

    @Override
    public void onSpeed(final float kmh, final boolean fix) {
        runOnUiThread(() -> {
            gauge.setHasFix(fix);
            gauge.setValue(fix ? kmh : 0f);
            if (fix != hasFix) {
                hasFix = fix;
            }
            if (fix && kmh > maxSpeed) {
                maxSpeed = kmh;
                maxView.setText(getString(R.string.speed_max, Math.round(maxSpeed)));
            }
        });
    }

    @Override
    public void onGpsPermissionMissing() {
        runOnUiThread(() -> {
            permissionMissing = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED;
            gauge.setHasFix(false);
            gauge.setDimmed(permissionMissing);
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (vocali != null && vocali.onRequestPermissionsResult(requestCode, grantResults)) {
            return;
        }
        if (requestCode != 41) return;
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        permissionMissing = !granted;
        gauge.setDimmed(!granted);
        if (granted) speedometer.start();
    }

    // ----------------------------------------------------------------- CAN / OBD

    @Override
    public void onCanData(CanBusReader.Data data) {
        runOnUiThread(() -> showCanData(data));
    }

    /** Everything the bus reports, in two columns under the gauge; hidden when it is empty. */
    private void showCanData(CanBusReader.Data data) {
        if (canRow == null) return;
        canRow.removeAllViews();
        if (data == null || data.isEmpty()) {
            canRow.setVisibility(View.GONE);
            return;
        }
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        NumberFormat numbers = NumberFormat.getIntegerInstance(locale);

        if (data.tripKm != null) {
            addCanCell(getString(R.string.can_trip),
                    getString(R.string.can_km, numbers.format(Math.round(data.tripKm))));
        }
        if (data.totalKm != null) {
            addCanCell(getString(R.string.can_total),
                    getString(R.string.can_km, numbers.format(Math.round(data.totalKm))));
        }
        if (data.petrolPercent != null || data.petrolLiters != null) {
            addCanCell(getString(R.string.can_petrol),
                    canAmount(data.petrolPercent, data.petrolLiters, numbers));
        }
        if (data.methanePercent != null || data.methaneLiters != null) {
            addCanCell(getString(R.string.can_methane),
                    canAmount(data.methanePercent, data.methaneLiters, numbers));
        }
        if (data.rangeKm != null) {
            addCanCell(getString(R.string.can_range),
                    getString(R.string.can_km, numbers.format(Math.round(data.rangeKm))));
        }
        if (data.consumption != null) {
            addCanCell(getString(R.string.can_consumption),
                    getString(R.string.can_consumption_value,
                            String.format(locale, "%.1f", data.consumption)));
        }
        if (data.rpm != null) {
            addCanCell(getString(R.string.can_rpm),
                    getString(R.string.can_rpm_value, numbers.format(Math.round(data.rpm))));
        }
        if (data.coolantC != null) {
            addCanCell(getString(R.string.can_coolant),
                    getString(R.string.can_temp_value, String.valueOf(Math.round(data.coolantC))));
        }
        if (data.outsideC != null) {
            addCanCell(getString(R.string.can_outside),
                    getString(R.string.can_temp_value, String.valueOf(Math.round(data.outsideC))));
        }
        if (data.batteryVolts != null) {
            addCanCell(getString(R.string.can_battery),
                    getString(R.string.can_volts_value,
                            String.format(locale, "%.1f", data.batteryVolts)));
        }
        canRow.setVisibility(View.VISIBLE);
    }

    /** Four rows of two: more than eight readings would starve the gauge. */
    private void addCanCell(String label, String value) {
        if (canRow.getChildCount() >= 8) return;
        canRow.addView(canColumn(label, value), canCellParams());
    }

    private String canAmount(Float percent, Float liters, NumberFormat numbers) {
        if (percent != null) return Math.round(percent) + "%";
        if (liters != null) return getString(R.string.can_liters, numbers.format(Math.round(liters)));
        return "--";
    }

    private LinearLayout canColumn(String label, String value) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);

        TextView head = Ui.text(this, label, 10.5f, 0xFFD9E0EC, Ui.displayBold(this));
        head.setLetterSpacing(0.12f);
        head.setSingleLine(true);
        column.addView(head);

        TextView reading = Ui.text(this, value, 16f, 0xFFFFFFFF, Ui.displayBold(this));
        reading.setSingleLine(true);
        reading.setEllipsize(TextUtils.TruncateAt.END);
        column.addView(reading);
        return column;
    }

    private GridLayout.LayoutParams canCellParams() {
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = 0;
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1, 1f);
        lp.setMargins(0, 0, Ui.dp(this, 8), Ui.dp(this, 3));
        return lp;
    }

    // -------------------------------------------------------------------- clock

    private void updateClock() {
        Date now = new Date();
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        clockView.setText(new SimpleDateFormat("HH:mm", locale).format(now));
        dateView.setText(new SimpleDateFormat("EEEE d MMMM", locale).format(now));
    }
}
