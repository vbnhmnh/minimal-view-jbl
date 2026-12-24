package local.minimalview.launcher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Loads lyrics from LRCLIB and caches them on the speaker so they show at once next time. */
final class LyricsRepo {
    interface Callback { void onLyrics(Track track, Lyrics lyrics, boolean networkError); }

    private static final String BASE = "https://lrclib.net/api/";
    private static final int MAX_BYTES = 1 << 20;
    private static final int MAX_FILES = 600;
    private static final long MISS_TTL = 3L * 24 * 3600 * 1000;

    private final File dir;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Track wanted;

    LyricsRepo(Context context) {
        dir = new File(context.getCacheDir(), "lyrics");
    }

    void load(final Track track, final Callback callback) {
        wanted = track;
        worker.execute(new Runnable() {
            @Override public void run() {
                if (wanted != track) return; // the user has changed tracks
                Lyrics result = null;
                boolean failed = false;
                try {
                    result = parse(find(track));
                } catch (IOException | JSONException e) {
                    Log.w("MinimalView", "Lyrics failed", e);
                    failed = true;
                }
                final Lyrics lyrics = result;
                final boolean error = failed;
                main.post(new Runnable() {
                    @Override public void run() { callback.onLyrics(track, lyrics, error); }
                });
            }
        });
    }

    void cancel() { wanted = null; }

    void close() { worker.shutdownNow(); }

    private JSONObject find(Track t) throws IOException, JSONException {
        File file = new File(dir, hash(t.key()));
        if (file.exists()) {
            try {
                JSONObject cached = new JSONObject(new String(read(new FileInputStream(file)), "UTF-8"));
                if (cached.length() > 0 || System.currentTimeMillis() - file.lastModified() < MISS_TTL) return cached;
            } catch (JSONException broken) {
                file.delete();
            }
        }
        String title = cleanTitle(t.title), artist = firstArtist(t.artist);
        long seconds = Math.round(t.duration / 1000.0);
        JSONObject best = null;
        if (seconds > 0 && !t.album.isEmpty()) {
            String body = get("get?track_name=" + enc(t.title) + "&artist_name=" + enc(artist)
                    + "&album_name=" + enc(t.album) + "&duration=" + seconds);
            if (body != null) best = new JSONObject(body);
        }
        if (best == null || (text(best, "syncedLyrics").isEmpty() && !best.optBoolean("instrumental"))) {
            String body = get("search?track_name=" + enc(title) + "&artist_name=" + enc(artist));
            if (body != null) {
                JSONObject other = choose(new JSONArray(body), title, artist, seconds);
                if (other != null && (best == null || !text(other, "syncedLyrics").isEmpty())) best = other;
            }
        }
        JSONObject keep = new JSONObject();
        if (best != null) {
            keep.put("syncedLyrics", text(best, "syncedLyrics"));
            keep.put("plainLyrics", text(best, "plainLyrics"));
        }
        save(file, keep);
        return keep;
    }

    static JSONObject choose(JSONArray list, String title, String artist, long seconds) {
        JSONObject best = null;
        double bestScore = Double.MAX_VALUE;
        String wantTitle = normal(title), wantArtist = normal(artist);
        for (int i = 0; i < list.length(); i++) {
            JSONObject row = list.optJSONObject(i);
            if (row == null) continue;
            String rowTitle = normal(cleanTitle(row.optString("trackName")));
            String rowArtist = normal(row.optString("artistName"));
            if (!rowTitle.equals(wantTitle)) continue;
            if (rowArtist.isEmpty() || !(rowArtist.contains(wantArtist) || wantArtist.contains(rowArtist))) continue;
            boolean synced = !text(row, "syncedLyrics").isEmpty();
            if (!synced && text(row, "plainLyrics").isEmpty()) continue;
            double gap = seconds > 0 ? Math.abs(row.optDouble("duration", 0) - seconds) : 0;
            if (gap > (synced ? 3 : 10)) continue; // a version of a different length would be out of sync
            double score = gap + (synced ? 0 : 100);
            if (score < bestScore) { bestScore = score; best = row; }
        }
        return best;
    }

    private static Lyrics parse(JSONObject o) {
        String synced = text(o, "syncedLyrics");
        Lyrics result = synced.isEmpty() ? null : Lyrics.synced(synced);
        return result != null ? result : Lyrics.plain(text(o, "plainLyrics"));
    }

    private static String text(JSONObject o, String key) { return o.isNull(key) ? "" : o.optString(key, ""); }

    static String cleanTitle(String title) {
        String t = title.replaceAll("(?i)\\s*[(\\[](?:feat|ft|featuring|with|remaster|\\d{4} remaster)[^)\\]]*[)\\]]", "");
        t = t.replaceAll("(?i)\\s+-\\s+(?:\\d{4}\\s+)?(?:remaster(?:ed)?|single version|album version|radio edit).*$", "");
        t = t.replaceAll("(?i)\\s+(?:feat|ft)\\.?\\s.*$", "").trim();
        return t.isEmpty() ? title : t;
    }

    static String firstArtist(String artist) { return artist.split("\\s*[,;]\\s*", 2)[0]; }

    static String normal(String s) {
        return Normalizer.normalize(s.toLowerCase(Locale.ROOT).replace('\u0111', 'd'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    private static String get(String path) throws IOException {
        HttpURLConnection c = Net.open(BASE + path);
        c.setRequestProperty("User-Agent", "MinimalView/2.0 (JBL Link View personal launcher)");
        try {
            int code = c.getResponseCode();
            if (code == 404) return null;
            if (code != 200) throw new IOException("HTTP " + code);
            return new String(read(c.getInputStream()), "UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static byte[] read(InputStream in) throws IOException { return read(in, MAX_BYTES); }

    static byte[] read(InputStream in, int limit) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
                if (out.size() > limit) throw new IOException("Response too large");
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private void save(File file, JSONObject data) {
        dir.mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(data.toString().getBytes("UTF-8"));
        } catch (IOException e) {
            Log.w("MinimalView", "Cache failed", e);
        }
        File[] all = dir.listFiles();
        if (all == null || all.length <= MAX_FILES) return;
        final java.util.Map<File, Long> age = new java.util.HashMap<>();
        for (File f : all) age.put(f, f.lastModified());
        Arrays.sort(all, new Comparator<File>() {
            @Override public int compare(File a, File b) { return Long.compare(age.get(a), age.get(b)); }
        });
        for (int i = 0; i < MAX_FILES / 4; i++) all[i].delete();
    }

    private static String enc(String s) throws IOException { return URLEncoder.encode(s, "UTF-8"); }

    private static String hash(String s) throws IOException {
        try {
            StringBuilder b = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8"))) b.append(String.format("%02x", x));
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}
