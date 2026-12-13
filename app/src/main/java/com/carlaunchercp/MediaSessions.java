package com.carlaunchercp;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.text.TextUtils;

import java.util.List;

/**
 * What the active media sessions are playing, read straight from the sessions.
 *
 * <p>A notification only carries a title when the player bothers to write one: the FM radio,
 * and several car players, post a media notification that just names the app, while their
 * {@link android.media.session.MediaSession} still holds the track (or the station) and the
 * artist. Reading the session is therefore the first source; the notification snapshot stays
 * as a fallback for the players that only fill in the notification.</p>
 *
 * <p>The system hands the session list to an enabled notification listener only, so the call
 * must carry the {@link ComponentName} of {@link NowPlayingService}. Without that permission
 * it throws and the launcher keeps naming the audio app.</p>
 */
final class MediaSessions {

    private MediaSessions() {
    }

    /**
     * The session that is playing, else the only session that carries a title. Null when the
     * permission is missing or nothing exposes a title.
     */
    /** Sessioni attive, o null se manca l'accesso alle notifiche o il firmware rifiuta. */
    private static List<MediaController> sessions(Context context) {
        MediaSessionManager manager = (MediaSessionManager) context.getApplicationContext()
                .getSystemService(Context.MEDIA_SESSION_SERVICE);
        if (manager == null) return null;
        try {
            return manager.getActiveSessions(
                    new ComponentName(context, NowPlayingService.class));
        } catch (SecurityException e) {
            return null; // notification access not granted yet
        } catch (Exception e) {
            return null; // some firmwares refuse the call while the listener is starting
        }
    }

    private static boolean isActive(MediaController controller) {
        PlaybackState state = controller.getPlaybackState();
        return state != null && (state.getState() == PlaybackState.STATE_PLAYING
                || state.getState() == PlaybackState.STATE_BUFFERING);
    }

    /** Package dell'app che sta riproducendo adesso, o null. */
    static String playingPackage(Context context) {
        List<MediaController> sessions = sessions(context);
        if (sessions == null) return null;
        for (MediaController controller : sessions) {
            if (controller == null) continue;
            String packageName = controller.getPackageName();
            if (TextUtils.isEmpty(packageName) || packageName.equals(context.getPackageName())) {
                continue;
            }
            if (isActive(controller)) return packageName;
        }
        return null;
    }

    /**
     * Manda "play" direttamente alla sessione dell'ultima app usata (o, se non la si
     * conosce, alla prima sessione in pausa). E' piu' affidabile del tasto media generico,
     * che all'accensione spesso non ha ancora nessuna sessione a cui arrivare.
     * Ritorna true se il comando e' stato consegnato a una sessione.
     */
    static boolean play(Context context, String preferredPackage) {
        List<MediaController> sessions = sessions(context);
        if (sessions == null) return false;
        MediaController fallback = null;
        for (MediaController controller : sessions) {
            if (controller == null) continue;
            String packageName = controller.getPackageName();
            if (TextUtils.isEmpty(packageName) || packageName.equals(context.getPackageName())) {
                continue;
            }
            if (isActive(controller)) return true; // sta gia' suonando: niente da fare
            if (preferredPackage != null && preferredPackage.equals(packageName)) {
                return sendPlay(controller);
            }
            if (fallback == null) fallback = controller;
        }
        // Nessuna sessione dell'app preferita: se non sappiamo quale fosse, prova con
        // l'unica altra sessione presente; se invece la conosciamo ma non esiste ancora,
        // meglio aspettare che la ricrei (o riaprirla) invece di far partire un'altra app.
        if (preferredPackage == null && fallback != null) return sendPlay(fallback);
        return false;
    }

    private static boolean sendPlay(MediaController controller) {
        try {
            controller.getTransportControls().play();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static NowPlaying.Snapshot read(Context context) {
        List<MediaController> sessions = sessions(context);
        if (sessions == null) return null;

        NowPlaying.Snapshot playing = null;
        NowPlaying.Snapshot other = null;
        int candidates = 0;
        for (MediaController controller : sessions) {
            if (controller == null) continue;
            String packageName = controller.getPackageName();
            if (TextUtils.isEmpty(packageName) || packageName.equals(context.getPackageName())) {
                continue;
            }
            NowPlaying.Snapshot snapshot = snapshotOf(controller, packageName);
            if (snapshot == null) continue;
            candidates++;
            boolean active = isActive(controller);
            if (active && playing == null) playing = snapshot;
            else if (!active && other == null) other = snapshot;
        }
        if (playing != null) return playing;
        // One session that is not reporting PLAYING (some radio apps do that): trust it.
        return candidates == 1 ? other : null;
    }

    private static NowPlaying.Snapshot snapshotOf(MediaController controller, String packageName) {
        MediaMetadata metadata = controller.getMetadata();
        if (metadata == null) return null;
        String title = text(metadata, MediaMetadata.METADATA_KEY_TITLE);
        if (TextUtils.isEmpty(title)) title = text(metadata, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        if (TextUtils.isEmpty(title)) {
            title = text(metadata, MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION);
        }
        String detail = text(metadata, MediaMetadata.METADATA_KEY_ARTIST);
        if (TextUtils.isEmpty(detail)) detail = text(metadata, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        if (TextUtils.isEmpty(detail)) {
            detail = text(metadata, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        }
        NowPlaying.Snapshot snapshot = new NowPlaying.Snapshot(packageName, title, detail);
        return snapshot.isEmpty() ? null : snapshot;
    }

    private static String text(MediaMetadata metadata, String key) {
        CharSequence value = metadata.getText(key);
        if (value == null) return null;
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }
}
