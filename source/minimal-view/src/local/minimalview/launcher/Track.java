package local.minimalview.launcher;

import android.graphics.Bitmap;

final class Track {
    final String app, title, artist, album;
    final long duration;
    final Bitmap art;
    final String artUrl; // only used when there is no bitmap

    Track(String app, String title, String artist, String album, long duration, Bitmap art) {
        this(app, title, artist, album, duration, art, null);
    }

    Track(String app, String title, String artist, String album, long duration, Bitmap art, String artUrl) {
        this.app = app;
        this.title = title == null ? "" : title;
        this.artist = artist == null ? "" : artist;
        this.album = album == null ? "" : album;
        this.duration = Math.max(0, duration);
        this.art = art;
        this.artUrl = artUrl != null && artUrl.startsWith("https://") ? artUrl : null;
    }

    String key() { return title + "|" + artist + "|" + album + "|" + duration / 1000; }
}
