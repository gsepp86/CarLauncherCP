package com.carlaunchercp;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Settings sheet: colour swatches, language and the apps bound to the tiles. */
public final class ThemePanel {

    public interface Listener {
        void onThemeSelected(ThemePalette palette);
    }

    private ThemePanel() {
    }

    public static void show(final Activity activity, final ThemePalette current,
                            final Listener listener) {
        final Prefs prefs = new Prefs(activity);
        final Dialog dialog = new Dialog(activity, R.style.CardDialog);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(activity, 22), Ui.dp(activity, 18), Ui.dp(activity, 22), Ui.dp(activity, 16));
        root.setBackground(Ui.card(activity, Ui.CARD_TOP, Ui.CARD_BOTTOM, 28f,
                current.withAlpha(0x99), 1.5f, 0));

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleBlock = new LinearLayout(activity);
        titleBlock.setOrientation(LinearLayout.VERTICAL);
        TextView title = Ui.text(activity, activity.getString(R.string.theme_title), 26f,
                0xFFF4F7FB, Ui.displayBold(activity));
        TextView subtitle = Ui.text(activity, activity.getString(R.string.theme_sub), 15f,
                0xFFBEC8D8, Ui.medium(activity));
        titleBlock.addView(title);
        titleBlock.addView(subtitle);
        header.addView(titleBlock, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView close = Ui.icon(activity, R.drawable.ic_close, 22f, 0xFFC4CDDC);
        LinearLayout closeBox = new LinearLayout(activity);
        closeBox.setBackground(Ui.shape(0x2EFFFFFF, 999f, activity, 0x59FFFFFF, 1.5f));
        closeBox.setGravity(Gravity.CENTER);
        closeBox.addView(close);
        closeBox.setClickable(true);
        closeBox.setOnClickListener(v -> dialog.dismiss());
        header.addView(closeBox, new LinearLayout.LayoutParams(Ui.dp(activity, 46), Ui.dp(activity, 46)));
        root.addView(header);

        GridLayout grid = new GridLayout(activity);
        grid.setColumnCount(5);
        LinearLayout.LayoutParams gridLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gridLp.topMargin = Ui.dp(activity, 4);
        root.addView(grid, gridLp);

        for (final ThemePalette palette : ThemePalette.ALL) {
            boolean selected = palette.id.equals(current.id);
            LinearLayout cell = new LinearLayout(activity);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 2));

            LinearLayout halo = new LinearLayout(activity);
            halo.setGravity(Gravity.CENTER);
            halo.setBackground(Ui.oval(selected ? palette.withAlpha(0x40) : 0x00000000, activity,
                    selected ? palette.accent : 0x00000000, selected ? 2.5f : 0f));
            View swatch = new View(activity);
            swatch.setBackground(Ui.oval(palette.accent, activity, 0, 0));
            halo.addView(swatch, new LinearLayout.LayoutParams(Ui.dp(activity, 26), Ui.dp(activity, 26)));
            cell.addView(halo, new LinearLayout.LayoutParams(Ui.dp(activity, 46), Ui.dp(activity, 46)));

            TextView label = Ui.text(activity, palette.label(activity), 13.5f,
                    selected ? 0xFFFFFFFF : 0xFFD3DBE8, selected ? Ui.displayBold(activity) : Ui.display(activity));
            label.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            labelLp.topMargin = Ui.dp(activity, 3);
            cell.addView(label, labelLp);

            cell.setClickable(true);
            cell.setOnClickListener(v -> {
                listener.onThemeSelected(palette);
                dialog.dismiss();
            });

            GridLayout.LayoutParams cellLp = new GridLayout.LayoutParams();
            cellLp.width = 0;
            cellLp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            cellLp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            cellLp.setMargins(Ui.dp(activity, 2), 0, Ui.dp(activity, 2), 0);
            grid.addView(cell, cellLp);
        }

        root.addView(divider(activity));

        boolean english = LocaleHelper.EN.equals(prefs.language());
        LinearLayout languageRow = new LinearLayout(activity);
        languageRow.setOrientation(LinearLayout.HORIZONTAL);
        languageRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView languageTitle = Ui.text(activity, activity.getString(R.string.language_title), 18f,
                0xFFE6EBF4, Ui.medium(activity));
        languageRow.addView(languageTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        languageRow.addView(pill(activity, current, activity.getString(R.string.language_italian),
                !english, () -> applyLanguage(activity, prefs, dialog, LocaleHelper.IT)));
        LinearLayout.LayoutParams englishLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        englishLp.leftMargin = Ui.dp(activity, 8);
        languageRow.addView(pill(activity, current, activity.getString(R.string.language_english),
                english, () -> applyLanguage(activity, prefs, dialog, LocaleHelper.EN)), englishLp);
        root.addView(languageRow);

        root.addView(divider(activity));

        // Startup behaviour: a silent boot, or pick up where the radio left off.
        LinearLayout resumeRow = new LinearLayout(activity);
        resumeRow.setOrientation(LinearLayout.HORIZONTAL);
        resumeRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView resumeTitle = Ui.text(activity, activity.getString(R.string.resume_title), 18f,
                0xFFE6EBF4, Ui.medium(activity));
        resumeRow.addView(resumeTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView resumeOn = pill(activity, current,
                activity.getString(R.string.resume_on), prefs.resumeMedia(), null);
        final TextView resumeOff = pill(activity, current,
                activity.getString(R.string.resume_off), !prefs.resumeMedia(), null);
        resumeOn.setOnClickListener(v -> {
            prefs.setResumeMedia(true);
            stylePill(resumeOn, current, true);
            stylePill(resumeOff, current, false);
        });
        LinearLayout.LayoutParams resumeOffLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resumeOffLp.leftMargin = Ui.dp(activity, 8);
        resumeRow.addView(resumeOn);
        resumeRow.addView(resumeOff, resumeOffLp);
        root.addView(resumeRow);

        TextView resumeHint = Ui.text(activity, activity.getString(R.string.resume_hint),
                13.5f, 0xFFB8C1D1, Ui.medium(activity));
        root.addView(resumeHint);

        root.addView(divider(activity));

        // Calls: the unit throws its phone screen over everything. With this on the launcher
        // comes back in front and its own full-screen call screen covers the unit's phone UI.
        LinearLayout callRow = new LinearLayout(activity);
        callRow.setOrientation(LinearLayout.HORIZONTAL);
        callRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView callTitle = Ui.text(activity, activity.getString(R.string.call_title), 18f,
                0xFFE6EBF4, Ui.medium(activity));
        callRow.addView(callTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView callOn = pill(activity, current,
                activity.getString(R.string.resume_on), prefs.callWatch(), null);
        final TextView callOff = pill(activity, current,
                activity.getString(R.string.resume_off), !prefs.callWatch(), null);
        callOn.setOnClickListener(v -> {
            prefs.setCallWatch(true);
            stylePill(callOn, current, true);
            stylePill(callOff, current, false);
            requestCallAccess(activity);
        });
        callOff.setOnClickListener(v -> {
            prefs.setCallWatch(false);
            stylePill(callOn, current, false);
            stylePill(callOff, current, true);
        });
        callRow.addView(callOn);
        LinearLayout.LayoutParams callOffLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        callOffLp.leftMargin = Ui.dp(activity, 8);
        callRow.addView(callOff, callOffLp);
        root.addView(callRow);

        TextView callHint = Ui.text(activity, activity.getString(R.string.call_hint),
                13.5f, 0xFFB8C1D1, Ui.medium(activity));
        root.addView(callHint);

        root.addView(divider(activity));

        // Telefono Bluetooth: interruttore persistente che scollega solo il
        // vivavoce (HFP), lasciando la musica Bluetooth. Niente tasto in home
        // e niente timer: resta finche' l'utente non lo spegne qui.
        TextView btSection = Ui.text(activity, activity.getString(R.string.bt_phone_section),
                14f, 0xFFBEC8D8, Ui.displayBold(activity));
        btSection.setLetterSpacing(0.2f);
        LinearLayout.LayoutParams btSectionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btSectionLp.topMargin = Ui.dp(activity, 4);
        root.addView(btSection, btSectionLp);

        final Vocali vocali = Vocali.get(activity);
        LinearLayout btRow = new LinearLayout(activity);
        btRow.setOrientation(LinearLayout.HORIZONTAL);
        btRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView btTitle = Ui.text(activity, activity.getString(R.string.bt_hfp_off_title),
                18f, 0xFFE6EBF4, Ui.medium(activity));
        btRow.addView(btTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView btOn = pill(activity, current,
                activity.getString(R.string.resume_on), vocali.preferenceEnabled(), null);
        final TextView btOff = pill(activity, current,
                activity.getString(R.string.resume_off), !vocali.preferenceEnabled(), null);
        btOn.setOnClickListener(v -> vocali.setEnabled(activity, true));
        btOff.setOnClickListener(v -> vocali.setEnabled(activity, false));
        LinearLayout.LayoutParams btOffLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btOffLp.leftMargin = Ui.dp(activity, 8);
        btRow.addView(btOn);
        btRow.addView(btOff, btOffLp);
        root.addView(btRow);

        TextView btHint = Ui.text(activity, activity.getString(R.string.bt_hfp_off_hint),
                13.5f, 0xFFB8C1D1, Ui.medium(activity));
        root.addView(btHint);

        final TextView btStatus = Ui.text(activity, vocali.statusText(),
                14.5f, 0xFFE6EBF4, Ui.medium(activity));
        LinearLayout.LayoutParams btStatusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btStatusLp.topMargin = Ui.dp(activity, 6);
        root.addView(btStatus, btStatusLp);

        final TextView btDiagnostic = Ui.text(activity, "",
                13.5f, 0xFFFFC46B, Ui.medium(activity));
        LinearLayout.LayoutParams btDiagnosticLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btDiagnosticLp.topMargin = Ui.dp(activity, 6);
        btDiagnostic.setVisibility(View.GONE);
        root.addView(btDiagnostic, btDiagnosticLp);

        // Interruttore, stato reale e diagnostica si aggiornano sul posto,
        // anche quando l'operazione finisce o il sistema la blocca.
        final Runnable refreshBt = () -> {
            boolean enabled = vocali.preferenceEnabled();
            stylePill(btOn, current, enabled);
            stylePill(btOff, current, !enabled);
            btStatus.setText(vocali.statusText());
            String diagnostic = vocali.diagnosticText();
            if (diagnostic == null || diagnostic.isEmpty()) {
                btDiagnostic.setVisibility(View.GONE);
            } else {
                btDiagnostic.setText(activity.getString(R.string.bt_diagnostic_label)
                        + "\n" + diagnostic);
                btDiagnostic.setVisibility(View.VISIBLE);
            }
        };
        vocali.setListener(refreshBt::run);
        refreshBt.run();
        vocali.refreshState();

        // Audio telefono nelle casse: quando il telefono riproduce un vocale
        // o audio Bluetooth, l'autoradio passa da sola alla sorgente
        // Bluetooth e poi torna indietro. Attivo di serie, stessa sezione e
        // stesse pillole SÌ/NO dell'interruttore qui sopra.
        final BtAudio btAudio = BtAudio.get(activity);
        LinearLayout btAudioRow = new LinearLayout(activity);
        btAudioRow.setOrientation(LinearLayout.HORIZONTAL);
        btAudioRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams btAudioRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btAudioRowLp.topMargin = Ui.dp(activity, 14);
        TextView btAudioTitle = Ui.text(activity, activity.getString(R.string.bt_audio_title),
                18f, 0xFFE6EBF4, Ui.medium(activity));
        btAudioRow.addView(btAudioTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView btAudioOn = pill(activity, current,
                activity.getString(R.string.resume_on), btAudio.preferenceEnabled(), null);
        final TextView btAudioOff = pill(activity, current,
                activity.getString(R.string.resume_off), !btAudio.preferenceEnabled(), null);
        btAudioOn.setOnClickListener(v -> btAudio.setEnabled(activity, true));
        btAudioOff.setOnClickListener(v -> btAudio.setEnabled(activity, false));
        LinearLayout.LayoutParams btAudioOffLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btAudioOffLp.leftMargin = Ui.dp(activity, 8);
        btAudioRow.addView(btAudioOn);
        btAudioRow.addView(btAudioOff, btAudioOffLp);
        root.addView(btAudioRow, btAudioRowLp);

        TextView btAudioHint = Ui.text(activity, activity.getString(R.string.bt_audio_hint),
                13.5f, 0xFFB8C1D1, Ui.medium(activity));
        root.addView(btAudioHint);

        // Overlay messaggio vocale: copre l'app Bluetooth originale durante
        // il vocale. Serve il permesso "sopra le altre app": qui si vede se
        // e' concesso e si apre la schermata di sistema per concederlo.
        LinearLayout overlayRow = new LinearLayout(activity);
        overlayRow.setOrientation(LinearLayout.HORIZONTAL);
        overlayRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams overlayRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        overlayRowLp.topMargin = Ui.dp(activity, 12);
        TextView overlayTitle = Ui.text(activity,
                activity.getString(R.string.bt_overlay_settings_title),
                18f, 0xFFE6EBF4, Ui.medium(activity));
        overlayRow.addView(overlayTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView overlayButton = pill(activity, current, "", false, null);
        overlayButton.setOnClickListener(v -> {
            try {
                activity.startActivity(new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName())));
            } catch (Exception e) {
                Toast.makeText(activity, R.string.bt_overlay_settings_unavailable,
                        Toast.LENGTH_LONG).show();
            }
        });
        overlayRow.addView(overlayButton);
        root.addView(overlayRow, overlayRowLp);

        final TextView overlayStatus = Ui.text(activity, "",
                13.5f, 0xFFB8C1D1, Ui.medium(activity));
        root.addView(overlayStatus);

        final TextView btAudioStatus = Ui.text(activity, btAudio.statusText(),
                14.5f, 0xFFE6EBF4, Ui.medium(activity));
        LinearLayout.LayoutParams btAudioStatusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btAudioStatusLp.topMargin = Ui.dp(activity, 6);
        root.addView(btAudioStatus, btAudioStatusLp);

        final TextView btAudioDiagnostic = Ui.text(activity, "",
                13.5f, 0xFFFFC46B, Ui.medium(activity));
        LinearLayout.LayoutParams btAudioDiagnosticLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btAudioDiagnosticLp.topMargin = Ui.dp(activity, 6);
        btAudioDiagnostic.setVisibility(View.GONE);
        root.addView(btAudioDiagnostic, btAudioDiagnosticLp);

        final Runnable refreshBtAudio = () -> {
            boolean enabled = btAudio.preferenceEnabled();
            stylePill(btAudioOn, current, enabled);
            stylePill(btAudioOff, current, !enabled);
            btAudioStatus.setText(btAudio.statusText());
            boolean overlayGranted = btAudio.overlayPermissionGranted();
            overlayButton.setText(activity.getString(overlayGranted
                    ? R.string.bt_overlay_active : R.string.bt_overlay_allow));
            stylePill(overlayButton, current, overlayGranted);
            overlayButton.setClickable(!overlayGranted);
            overlayStatus.setText(activity.getString(overlayGranted
                    ? R.string.bt_overlay_status_active
                    : R.string.bt_overlay_status_missing));
            String diagnostic = btAudio.diagnosticText();
            if (diagnostic == null || diagnostic.isEmpty()) {
                btAudioDiagnostic.setVisibility(View.GONE);
            } else {
                btAudioDiagnostic.setText(activity.getString(R.string.bt_diagnostic_label)
                        + "\n" + diagnostic);
                btAudioDiagnostic.setVisibility(View.VISIBLE);
            }
        };
        btAudio.setListener(refreshBtAudio::run);
        // Sincronizzazione con CarPlayer: riga discreta sotto i due
        // interruttori condivisi. Si aggiorna anche se il cambiamento
        // arriva dall'altra app mentre le impostazioni sono aperte.
        final TextView syncStatus = Ui.text(activity, SyncCP.statusText(activity),
                13.5f, 0xFFB8C1D1, Ui.medium(activity));
        LinearLayout.LayoutParams syncLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        syncLp.topMargin = Ui.dp(activity, 8);
        root.addView(syncStatus, syncLp);
        final Runnable refreshSync = () -> {
            syncStatus.setText(SyncCP.statusText(activity));
            refreshBt.run();
            refreshBtAudio.run();
        };
        SyncCP.addListener(refreshSync);
        SyncCP.reconcileAsync(activity, true);
        dialog.setOnDismissListener(d -> {
            vocali.setListener(null);
            btAudio.setListener(null);
            SyncCP.removeListener(refreshSync);
        });
        refreshBtAudio.run();

        root.addView(divider(activity));

        TextView section = Ui.text(activity, activity.getString(R.string.apps_section), 14f,
                0xFFBEC8D8, Ui.displayBold(activity));
        section.setLetterSpacing(0.2f);
        LinearLayout.LayoutParams sectionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sectionLp.topMargin = Ui.dp(activity, 4);
        root.addView(section, sectionLp);

        final TextView radioValue = Ui.text(activity,
                valueFor(activity, prefs.radioTarget(), activity.getString(R.string.value_auto)), 16f,
                0xFFD3DBE8, Ui.medium(activity));
        root.addView(row(activity, current, R.drawable.ic_radio,
                activity.getString(R.string.app_radio_row), radioValue,
                v -> AppPickerDialog.show(activity, current, activity.getString(R.string.choose_radio),
                        component -> {
                            prefs.setRadioTarget(component.flattenToString());
                            radioValue.setText(valueFor(activity, prefs.radioTarget(),
                                    activity.getString(R.string.value_auto)));
                        })));

        final TextView musicValue = Ui.text(activity,
                valueFor(activity, prefs.musicTarget(), activity.getString(R.string.value_auto)), 16f,
                0xFFD3DBE8, Ui.medium(activity));
        root.addView(row(activity, current, R.drawable.ic_bluetooth,
                activity.getString(R.string.app_music_row), musicValue,
                v -> AppPickerDialog.show(activity, current, activity.getString(R.string.choose_music),
                        component -> {
                            prefs.setMusicTarget(component.flattenToString());
                            musicValue.setText(valueFor(activity, prefs.musicTarget(),
                                    activity.getString(R.string.value_auto)));
                        })));

        final TextView music2Value = Ui.text(activity,
                valueFor(activity, prefs.musicTarget2(), activity.getString(R.string.value_to_choose)),
                16f, 0xFFD3DBE8, Ui.medium(activity));
        root.addView(row(activity, current, R.drawable.ic_music,
                activity.getString(R.string.app_music2_row), music2Value,
                v -> AppPickerDialog.show(activity, current, activity.getString(R.string.choose_music_2),
                        component -> {
                            prefs.setMusicTarget2(component.flattenToString());
                            music2Value.setText(valueFor(activity, prefs.musicTarget2(),
                                    activity.getString(R.string.value_to_choose)));
                        })));

        final TextView navValue = Ui.text(activity,
                valueFor(activity, prefs.navTarget(), activity.getString(R.string.value_to_choose)),
                16f, 0xFFD3DBE8, Ui.medium(activity));
        root.addView(row(activity, current, R.drawable.ic_navigation,
                activity.getString(R.string.app_nav_row), navValue,
                v -> AppPickerDialog.show(activity, current, activity.getString(R.string.choose_nav),
                        component -> {
                            prefs.setNavTarget(component.flattenToString());
                            navValue.setText(valueFor(activity, prefs.navTarget(),
                                    activity.getString(R.string.value_to_choose)));
                        })));

        TextView hint = Ui.text(activity, activity.getString(R.string.theme_hint),
                13.5f, 0xFFB8C1D1, Ui.medium(activity));
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.topMargin = Ui.dp(activity, 10);
        root.addView(hint, hintLp);

        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(scroll, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
            window.setGravity(Gravity.CENTER);
            window.setLayout(Math.min((int) (metrics.widthPixels * 0.94f), Ui.dp(activity, 660)),
                    Math.min((int) (metrics.heightPixels * 0.94f), Ui.dp(activity, 600)));
        }
    }

    /** The two switches the unit keeps in its own settings; both feed the call screen. */
    private static void requestCallAccess(Activity activity) {
        try {
            if (!Settings.canDrawOverlays(activity)) {
                Toast.makeText(activity, R.string.call_need_overlay, Toast.LENGTH_LONG).show();
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName())));
                return;
            }
        } catch (Exception ignored) {
            // Firmware without that screen: our screen simply will not cover the dialer.
        }
        if (!CallWatch.seesNotifications(activity)) {
            Toast.makeText(activity, R.string.call_need_notifications, Toast.LENGTH_LONG).show();
            try {
                activity.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    private static void applyLanguage(Activity activity, Prefs prefs, Dialog dialog, String tag) {
        dialog.dismiss();
        if (tag.equals(prefs.language())) return;
        prefs.setLanguage(tag);
        activity.recreate();
    }

    private static TextView pill(Activity activity, ThemePalette theme, String text,
                                 boolean selected, Runnable onClick) {
        TextView pill = Ui.text(activity, text, 16f, 0xFFDEE6F1, Ui.displayBold(activity));
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(Ui.dp(activity, 18), Ui.dp(activity, 8),
                Ui.dp(activity, 18), Ui.dp(activity, 8));
        stylePill(pill, theme, selected);
        pill.setClickable(true);
        if (onClick != null) pill.setOnClickListener(v -> onClick.run());
        return pill;
    }

    /** Repaints a pill as chosen or not, so a toggle updates in place without reopening. */
    private static void stylePill(TextView pill, ThemePalette theme, boolean selected) {
        Context c = pill.getContext();
        pill.setTextColor(selected ? ThemePalette.blackText(theme.accent) : 0xFFDEE6F1);
        pill.setBackground(selected
                ? Ui.shape(theme.accent, 999f, c, 0, 0)
                : Ui.shape(0x2EFFFFFF, 999f, c, 0x59FFFFFF, 1.5f));
    }

    private static String valueFor(Activity activity, String flattened, String fallback) {
        if (flattened == null) return fallback;
        String label = LauncherActions.appLabel(activity, flattened);
        return label.isEmpty() ? fallback : label;
    }

    private static View divider(Activity activity) {
        View line = new View(activity);
        line.setBackgroundColor(0x33FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(activity, 0.8f)));
        lp.topMargin = Ui.dp(activity, 12);
        lp.bottomMargin = Ui.dp(activity, 4);
        line.setLayoutParams(lp);
        return line;
    }

    private static View row(final Activity activity, final ThemePalette theme, int iconRes,
                            String label, TextView value, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(activity, 7), 0, Ui.dp(activity, 7));
        row.setClickable(true);

        row.addView(Ui.iconBox(activity, iconRes, 44f, 25f, 0xFF242E3C,
                0x4DFFFFFF, 0, 14f));

        TextView title = Ui.text(activity, label, 18f, 0xFFE6EBF4, Ui.medium(activity));
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = Ui.dp(activity, 12);
        row.addView(title, titleLp);
        row.addView(value);

        ImageView chevron = Ui.icon(activity, R.drawable.ic_chevron, 18f, 0xB3FFFFFF);
        LinearLayout.LayoutParams chevronLp = new LinearLayout.LayoutParams(
                Ui.dp(activity, 16), Ui.dp(activity, 16));
        chevronLp.leftMargin = Ui.dp(activity, 8);
        row.addView(chevron, chevronLp);

        row.setOnClickListener(onClick);
        return row;
    }
}
