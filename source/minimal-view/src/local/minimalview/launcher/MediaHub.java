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
    private static final String BLUETOOTH = "com.android.bluetooth"; // the app that plays Bluetooth music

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
        for (MediaController c : watched) {
            c.unregisterCallback(callback);
            c.unregisterCallback(blueCallback);
        }
        watched.clear();
    }

    @Override public void onActiveSessionsChanged(List<MediaController> list) {
        for (MediaController c : watched) {
            c.unregisterCallback(callback);
            c.unregisterCallback(blueCallback);
        }
        watched.clear();
        if (list != null) watched.addAll(list);
        for (MediaController c : watched) c.registerCallback(bluetooth(c) ? blueCallback : callback, handler);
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
            if (playing(c)) { chosen = c; break; }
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
        if (bluetooth(chosen) && art == null && (artUrl == null || artUrl.isEmpty())) {
            artUrl = CoverSearch.url(title(m), artist, m.getLong(MediaMetadata.METADATA_KEY_DURATION));
        }
        listener.onMedia(new Track(chosen.getPackageName(), title(m), artist,
                m.getString(MediaMetadata.METADATA_KEY_ALBUM),
                m.getLong(MediaMetadata.METADATA_KEY_DURATION), art, artUrl), playing(chosen));
        if (bluetooth(chosen) && playing(chosen)) handler.postDelayed(publish, STALE_MS + 500);
    }

    // Android's Bluetooth player stops reporting once paused from the speaker and keeps claiming "playing".
    // While music plays it reports every 2 seconds, so remember our own pause and distrust old reports.
    // Only callbacks count: getPlaybackState() moves the time and position forward by itself.
    private static final long STALE_MS = 5000;
    private long bluePausedAt, bluePosition, blueReport;
    private int blueBeats;

    private final MediaController.Callback blueCallback = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState s) {
            long now = SystemClock.elapsedRealtime();
            blueBeats = now - blueReport < 4000 ? blueBeats + 1 : 0;
            blueReport = now;
            if (s != null && (bluePausedAt == 0 || now > bluePausedAt + 700)) {
                bluePausedAt = 0;
                bluePosition = s.getPosition();
            }
            soon();
        }
        @Override public void onMetadataChanged(MediaMetadata m) { soon(); }
    };

    private static boolean bluetooth(MediaController c) { return BLUETOOTH.equals(c.getPackageName()); }

    private boolean playing(MediaController c) {
        if (!isPlaying(c.getPlaybackState())) return false;
        if (!bluetooth(c)) return true;
        // Some phones never send regular reports: only then is an old report normal.
        return bluePausedAt == 0 && (blueBeats < 3 || SystemClock.elapsedRealtime() - blueReport < STALE_MS);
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

    /** The icon for where the music comes from, or -1. */
    int source() {
        if (current == null) return -1;
        if (bluetooth(current)) return Icon.BLUETOOTH;
        if (!"local.loaspotify".equals(current.getPackageName())) return -1;
        // Spotify Speaker plays both; only its Spotify (Soloist) session can seek.
        PlaybackState s = current.getPlaybackState();
        if (s == null) return -1;
        return (s.getActions() & PlaybackState.ACTION_SEEK_TO) != 0 ? Icon.SPOTIFY : Icon.AIRPLAY;
    }

    long position() {
        PlaybackState s = current == null ? null : current.getPlaybackState();
        if (s == null) return 0;
        if (bluetooth(current) && !playing(current) && blueReport > 0) return bluePosition;
        long p = s.getPosition();
        if (playing(current) && s.getLastPositionUpdateTime() > 0) {
            p += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
        }
        return Math.max(0, p);
    }

    void toggle() {
        if (current == null) return;
        boolean blue = bluetooth(current);
        if (playing(current)) {
            if (blue) {
                bluePosition = position();
                bluePausedAt = SystemClock.elapsedRealtime();
            }
            current.getTransportControls().pause();
        } else current.getTransportControls().play();
        if (blue) soon();
    }

    void next() { if (current != null) current.getTransportControls().skipToNext(); }
    void previous() { if (current != null) current.getTransportControls().skipToPrevious(); }
    void seek(long ms) { if (current != null) current.getTransportControls().seekTo(ms); }
}
