package local.minimalview.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;

/** Follows the active player (Spotify, YouTube, Apple Music...) and sends it commands. */
final class MediaHub implements MediaSessionManager.OnActiveSessionsChangedListener {
    interface Listener { void onMedia(Track track, boolean playing); }

    private final MediaSessionManager manager;
    private final ComponentName access;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<MediaController> watched = new ArrayList<>();
    private MediaController current;
    private boolean started;
    boolean denied;

    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata m) { soon(); }
        @Override public void onPlaybackStateChanged(PlaybackState s) { soon(); }
        @Override public void onSessionDestroyed() { soon(); }
    };
    private final Runnable publish = new Runnable() {
        @Override public void run() { publish(); }
    };

    MediaHub(Context context, Listener listener) {
        manager = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
        access = new ComponentName(context, PlayerNotificationListener.class);
        this.listener = listener;
    }

    void start() {
        try {
            if (!started) manager.addOnActiveSessionsChangedListener(this, access, handler);
            started = true;
            denied = false;
            onActiveSessionsChanged(manager.getActiveSessions(access));
        } catch (SecurityException e) {
            denied = true;
            publish();
        }
    }

    void stop() {
        if (started) manager.removeOnActiveSessionsChangedListener(this);
        started = false;
        handler.removeCallbacks(publish);
        for (MediaController c : watched) c.unregisterCallback(callback);
        watched.clear();
    }

    @Override public void onActiveSessionsChanged(List<MediaController> list) {
        for (MediaController c : watched) c.unregisterCallback(callback);
        watched.clear();
        if (list != null) watched.addAll(list);
        for (MediaController c : watched) c.registerCallback(callback, handler);
        publish();
    }

    /** Spotify fires many events in a row on a track change; merge them to avoid stutter. */
    private void soon() {
        handler.removeCallbacks(publish);
        handler.postDelayed(publish, 60);
    }

    private void publish() {
        MediaController chosen = null;
        for (MediaController c : watched) {
            if (title(c.getMetadata()).isEmpty()) continue;
            if (isPlaying(c.getPlaybackState())) { chosen = c; break; }
            if (chosen == null || (current != null && c.getSessionToken().equals(current.getSessionToken()))) chosen = c;
        }
        current = chosen;
        MediaMetadata m = chosen == null ? null : chosen.getMetadata();
        if (m == null) { listener.onMedia(null, false); return; }
        String artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (artist == null || artist.isEmpty()) artist = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        if (artist == null || artist.isEmpty()) artist = m.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        Bitmap art = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        String artUrl = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
        if (artUrl == null) artUrl = m.getString(MediaMetadata.METADATA_KEY_ART_URI);
        if (artUrl == null) artUrl = m.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI);
        listener.onMedia(new Track(chosen.getPackageName(), title(m), artist,
                m.getString(MediaMetadata.METADATA_KEY_ALBUM),
                m.getLong(MediaMetadata.METADATA_KEY_DURATION), art, artUrl), isPlaying(chosen.getPlaybackState()));
    }

    private static String title(MediaMetadata m) {
        if (m == null) return "";
        String t = m.getString(MediaMetadata.METADATA_KEY_TITLE);
        if (t == null || t.isEmpty()) t = m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        return t == null ? "" : t;
    }

    private static boolean isPlaying(PlaybackState s) {
        return s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING);
    }

    long position() {
        PlaybackState s = current == null ? null : current.getPlaybackState();
        if (s == null) return 0;
        long p = s.getPosition();
        if (s.getState() == PlaybackState.STATE_PLAYING && s.getLastPositionUpdateTime() > 0) {
            p += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
        }
        return Math.max(0, p);
    }

    void toggle() {
        if (current == null) return;
        if (isPlaying(current.getPlaybackState())) current.getTransportControls().pause();
        else current.getTransportControls().play();
    }

    void next() { if (current != null) current.getTransportControls().skipToNext(); }
    void previous() { if (current != null) current.getTransportControls().skipToPrevious(); }
    void seek(long ms) { if (current != null) current.getTransportControls().seekTo(ms); }
}
