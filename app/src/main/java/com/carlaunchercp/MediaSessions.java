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
    static NowPlaying.Snapshot read(Context context) {
        MediaSessionManager manager = (MediaSessionManager) context.getApplicationContext()
                .getSystemService(Context.MEDIA_SESSION_SERVICE);
        if (manager == null) return null;
        List<MediaController> sessions;
        try {
            sessions = manager.getActiveSessions(
                    new ComponentName(context, NowPlayingService.class));
        } catch (SecurityException e) {
            return null; // notification access not granted yet
        } catch (Exception e) {
            return null; // some firmwares refuse the call while the listener is starting
        }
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
            PlaybackState state = controller.getPlaybackState();
            boolean active = state != null && (state.getState() == PlaybackState.STATE_PLAYING
                    || state.getState() == PlaybackState.STATE_BUFFERING);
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
