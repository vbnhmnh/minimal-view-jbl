package local.minimalview.launcher;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URLDecoder;
import java.net.URLEncoder;

/** Bluetooth sends no cover art on Android 7, so look it up by title and artist in Apple's public search. */
final class CoverSearch {
    private static final String BASE = "https://itunes.apple.com/search?media=music&entity=song&limit=15";
    private static final String[] STORES = { "US", "VN" }; // the second one only when the first has no match

    /** A search address that ArtLoader can use like a picture address; the part after # stays on the speaker. */
    static String url(String title, String artist, long duration) {
        if (title.isEmpty() || artist == null || artist.trim().isEmpty()) return null;
        String t = LyricsRepo.cleanTitle(title), a = LyricsRepo.firstArtist(artist);
        try {
            return BASE + "&term=" + enc(t + " " + a) + "#" + enc(t) + "&" + enc(a) + "&" + duration / 1000;
        } catch (IOException e) {
            return null;
        }
    }

    static boolean is(String url) { return url.startsWith(BASE); }

    /** Returns the picture address, or null when no song matches. */
    static String find(String search) throws IOException {
        int cut = search.indexOf('#');
        String[] want = search.substring(cut + 1).split("&");
        String title = LyricsRepo.normal(URLDecoder.decode(want[0], "UTF-8"));
        String artist = LyricsRepo.normal(URLDecoder.decode(want[1], "UTF-8"));
        if (title.isEmpty() || artist.isEmpty()) return null;
        for (String store : STORES) {
            HttpURLConnection c = Net.open(search.substring(0, cut) + "&country=" + store);
            try {
                if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
                String found = choose(new JSONObject(new String(LyricsRepo.read(c.getInputStream(), 1 << 20), "UTF-8"))
                        .optJSONArray("results"), title, artist, Long.parseLong(want[2]));
                if (found != null) return found;
            } catch (JSONException e) {
                throw new IOException(e);
            } finally {
                c.disconnect();
            }
        }
        return null;
    }

    private static String choose(JSONArray list, String title, String artist, long seconds) {
        String best = null;
        double bestGap = Double.MAX_VALUE;
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject row = list.optJSONObject(i);
            if (row == null) continue;
            String rowArtist = LyricsRepo.normal(row.optString("artistName")), art = row.optString("artworkUrl100");
            if (!LyricsRepo.normal(LyricsRepo.cleanTitle(row.optString("trackName"))).equals(title)) continue;
            if (rowArtist.isEmpty() || !(rowArtist.contains(artist) || artist.contains(rowArtist))) continue;
            if (!art.startsWith("https://")) continue;
            double gap = seconds > 0 ? Math.abs(row.optDouble("trackTimeMillis", 0) / 1000 - seconds) : 0;
            if (gap < bestGap) { bestGap = gap; best = art; }
        }
        return best == null ? null : best.replace("100x100bb", "600x600bb");
    }

    private static String enc(String s) throws IOException { return URLEncoder.encode(s, "UTF-8"); }

    private CoverSearch() { }
}
