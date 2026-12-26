package local.minimalview.launcher;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Downloads cover art when the player gives a URL, or a CoverSearch address, instead of a bitmap. */
final class ArtLoader {
    interface Callback { void onArt(String url, Bitmap art); }

    private static final int MAX_BYTES = 4 << 20;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache = new LruCache<>(4);
    /** Addresses without a picture, and when to try again: Bluetooth repeats its track every 2 seconds. */
    private final LruCache<String, Long> misses = new LruCache<>(50);
    private volatile String wanted;

    Bitmap cached(String url) { return url == null ? null : cache.get(url); }

    void load(final String url, final Callback callback) {
        if (url.equals(wanted)) return;
        Long retryAt = misses.get(url);
        if (retryAt != null && SystemClock.elapsedRealtime() < retryAt) return;
        wanted = url;
        worker.execute(new Runnable() {
            @Override public void run() {
                if (!url.equals(wanted)) return;
                Bitmap art = null;
                boolean none = false;
                for (int i = 0; i < 3 && art == null && !none && url.equals(wanted); i++) {
                    try {
                        if (i > 0) Thread.sleep(2000);
                        String picture = CoverSearch.is(url) ? CoverSearch.find(url) : url;
                        if (picture == null) none = true;
                        else art = fetch(picture);
                    } catch (IOException e) {
                        Log.w("MinimalView", "Artwork failed", e);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                final Bitmap result = art;
                final long wait = none ? 24 * 3600000L : 60000L;
                main.post(new Runnable() {
                    @Override public void run() {
                        boolean current = url.equals(wanted);
                        if (current) wanted = null;
                        if (result == null) {
                            if (current) misses.put(url, SystemClock.elapsedRealtime() + wait);
                            return;
                        }
                        cache.put(url, result);
                        callback.onArt(url, result);
                    }
                });
            }
        });
    }

    void close() { wanted = null; worker.shutdownNow(); }

    private static Bitmap fetch(String url) throws IOException {
        HttpURLConnection c = Net.open(url);
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            byte[] data = LyricsRepo.read(c.getInputStream(), MAX_BYTES);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            o.inSampleSize = 1;
            while (Math.min(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= 400) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } finally {
            c.disconnect();
        }
    }
}
