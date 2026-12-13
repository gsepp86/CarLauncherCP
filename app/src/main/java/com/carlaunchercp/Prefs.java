package com.carlaunchercp;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.List;

/** Small persisted settings store: theme, configured apps, favourite shortcuts. */
public final class Prefs {

    public static final int MAX_FAVORITES = 6;

    private static final String FILE = "car_launcher_cp";
    private static final String K_THEME = "theme_id";
    private static final String K_RADIO = "radio_component";
    private static final String K_MUSIC = "music_component";
    private static final String K_MUSIC2 = "music_component_2";
    private static final String K_NAV = "nav_component";
    private static final String K_FAVORITES = "favorites";
    private static final String K_LANGUAGE = "language";
    private static final String K_GPS_ASKED = "gps_permission_asked";
    private static final String K_RESUME_MEDIA = "resume_media";
    private static final String K_LAST_AUDIO = "last_audio_app";
    private static final String K_LAST_MEDIA_PACKAGE = "last_media_package";
    private static final String K_NOTIF_ASKED = "notif_access_asked";
    private static final String K_CALL_WATCH = "call_watch";

    private final SharedPreferences sp;

    public Prefs(Context context) {
        sp = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public String themeId() {
        return sp.getString(K_THEME, ThemePalette.ROSSO.id);
    }

    public void setThemeId(String id) {
        sp.edit().putString(K_THEME, id).apply();
    }

    public String radioTarget() {
        return sp.getString(K_RADIO, null);
    }

    public void setRadioTarget(String flattened) {
        sp.edit().putString(K_RADIO, flattened).apply();
    }

    public String musicTarget() {
        return sp.getString(K_MUSIC, null);
    }

    public void setMusicTarget(String flattened) {
        sp.edit().putString(K_MUSIC, flattened).apply();
    }

    public String musicTarget2() {
        return sp.getString(K_MUSIC2, null);
    }

    public void setMusicTarget2(String flattened) {
        sp.edit().putString(K_MUSIC2, flattened).apply();
    }

    public String language() {
        return sp.getString(K_LANGUAGE, "it");
    }

    public void setLanguage(String tag) {
        sp.edit().putString(K_LANGUAGE, tag).apply();
    }

    /** True once the location dialog has been shown, so it is never repeated on later starts. */
    public boolean gpsPrompted() {
        return sp.getBoolean(K_GPS_ASKED, false);
    }

    public void setGpsPrompted(boolean value) {
        sp.edit().putBoolean(K_GPS_ASKED, value).apply();
    }

    /** Startup behaviour: pick up the track or the audio app where it was left. On by default. */
    public boolean resumeMedia() {
        return sp.getBoolean(K_RESUME_MEDIA, true);
    }

    public void setResumeMedia(boolean value) {
        sp.edit().putBoolean(K_RESUME_MEDIA, value).apply();
    }

    /** Last audio app the driver opened, so the launcher can bring it back at startup. */
    public String lastAudio() {
        return sp.getString(K_LAST_AUDIO, null);
    }

    public void setLastAudio(String flattened) {
        if (flattened == null) return;
        // commit() e non apply(): se si spegne l'auto subito dopo, la scrittura
        // asincrona andrebbe persa e alla riaccensione non sapremmo cosa riprendere.
        SharedPreferences.Editor editor = sp.edit().putString(K_LAST_AUDIO, flattened);
        int slash = flattened.indexOf('/');
        if (slash > 0) editor.putString(K_LAST_MEDIA_PACKAGE, flattened.substring(0, slash));
        editor.commit();
    }

    /** Package dell'ultima app che stava riproducendo, anche se aperta fuori dal launcher. */
    public String lastMediaPackage() {
        return sp.getString(K_LAST_MEDIA_PACKAGE, null);
    }

    public void setLastMediaPackage(String packageName) {
        if (packageName == null || packageName.isEmpty()) return;
        if (packageName.equals(lastMediaPackage())) return;
        // Scrittura sincrona: vedi setLastAudio, l'auto puo' spegnersi in qualsiasi momento.
        sp.edit().putString(K_LAST_MEDIA_PACKAGE, packageName).commit();
    }

    /** True once the first-run dialog for the notification access has been shown. */
    public boolean notifPrompted() {
        return sp.getBoolean(K_NOTIF_ASKED, false);
    }

    public void setNotifPrompted(boolean value) {
        sp.edit().putBoolean(K_NOTIF_ASKED, value).apply();
    }

    /** Calls in a card instead of the unit's full-screen phone screen. Off unless asked for. */
    public boolean callWatch() {
        return sp.getBoolean(K_CALL_WATCH, false);
    }

    public void setCallWatch(boolean value) {
        sp.edit().putBoolean(K_CALL_WATCH, value).apply();
    }

    public String navTarget() {
        return sp.getString(K_NAV, null);
    }

    public void setNavTarget(String flattened) {
        sp.edit().putString(K_NAV, flattened).apply();
    }

    public List<String> favorites() {
        String raw = sp.getString(K_FAVORITES, "");
        List<String> result = new ArrayList<>();
        if (!TextUtils.isEmpty(raw)) {
            for (String entry : raw.split(";")) {
                if (!entry.isEmpty()) result.add(entry);
            }
        }
        return result;
    }

    public void addFavorite(String flattened) {
        List<String> current = favorites();
        if (flattened == null || current.contains(flattened) || current.size() >= MAX_FAVORITES) return;
        current.add(flattened);
        saveFavorites(current);
    }

    public void replaceFavorite(int index, String flattened) {
        List<String> current = favorites();
        if (flattened == null || index < 0 || index >= current.size()) return;
        current.set(index, flattened);
        saveFavorites(current);
    }

    public void removeFavorite(int index) {
        List<String> current = favorites();
        if (index < 0 || index >= current.size()) return;
        current.remove(index);
        saveFavorites(current);
    }

    private void saveFavorites(List<String> favorites) {
        sp.edit().putString(K_FAVORITES, TextUtils.join(";", favorites)).apply();
    }
}
