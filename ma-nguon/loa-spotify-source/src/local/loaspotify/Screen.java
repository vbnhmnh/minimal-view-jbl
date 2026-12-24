package local.loaspotify;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * "Tắt" màn hình sau 10 phút không phát nhạc và không ai chạm: phủ đen và hạ đèn nền thấp nhất.
 * Không cho loa ngủ thật, vì sau khi ngủ dậy loa JBL có lúc không nhận chạm.
 * Sáng lại khi chạm, khi đổi âm lượng, khi điện thoại kết nối hoặc phát nhạc.
 */
@SuppressWarnings("deprecation")
final class Screen {
    private static final long IDLE_MS = 10 * 60 * 1000;

    private final Context context;
    private final WindowManager windows;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean connected, playing;
    private long stoppedAt;
    private boolean byHand;
    private View watcher, cover;

    private final Runnable sleep = new Runnable() { @Override public void run() { cover(); } };

    private final Runnable retry = new Runnable() { @Override public void run() { watch(); } };

    private final BroadcastReceiver button = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { off(); }
    };

    Screen(Context context) {
        this.context = context;
        windows = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        context.registerReceiver(button, new IntentFilter("local.loaspotify.SCREEN_OFF"));
        touch();
    }

    void update(boolean active, boolean nowPlaying) {
        boolean started = nowPlaying && !playing, stopped = !nowPlaying && playing;
        long now = android.os.SystemClock.elapsedRealtime();
        // Người dùng tự tắt màn hình lúc đang nghe: chuyển bài hay hết nhạc đều không được bật sáng lại.
        boolean wake = (active && !connected) || (started && (!byHand || now - stoppedAt > 15000));
        connected = active;
        playing = nowPlaying;
        if (stopped) stoppedAt = now;
        if (wake || (stopped && cover == null)) touch();
    }

    /** Nút tắt màn hình: tắt ngay, kể cả đang phát nhạc. */
    void off() {
        byHand = true;
        cover();
    }

    /** Có người dùng: sáng lên và đếm lại từ đầu. */
    void touch() {
        byHand = false;
        cover = remove(cover);
        watch();
        handler.removeCallbacks(sleep);
        if (!playing) handler.postDelayed(sleep, IDLE_MS);
    }

    /** Cửa sổ 1x1 trong suốt, chỉ để biết có người vừa chạm vào chỗ khác trên màn hình. */
    private void watch() {
        handler.removeCallbacks(retry);
        if (watcher != null) return;
        View v = new View(context) {
            @Override public boolean onTouchEvent(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) touch();
                return false;
            }
        };
        if (add(v, params(1, 1, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL))) watcher = v;
        else handler.postDelayed(retry, 15000); // chưa được cấp quyền vẽ nổi: thử lại sau
    }

    private void cover() {
        if (cover != null || (playing && !byHand)) return;
        View v = new View(context) {
            @Override public boolean onTouchEvent(MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) handler.post(new Runnable() { @Override public void run() { touch(); } });
                return true; // cú chạm đầu tiên chỉ để bật sáng, không bấm nhầm nút bên dưới
            }
        };
        v.setBackgroundColor(0xFF000000);
        v.setSystemUiVisibility(View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        DisplayMetrics m = new DisplayMetrics();
        windows.getDefaultDisplay().getRealMetrics(m);
        int side = Math.max(m.widthPixels, m.heightPixels);
        WindowManager.LayoutParams p = params(side, side, WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        p.type = WindowManager.LayoutParams.TYPE_SYSTEM_ERROR; // nằm trên cả thanh âm lượng và thanh trạng thái
        p.format = PixelFormat.OPAQUE;
        p.screenBrightness = 0f;
        p.buttonBrightness = 0f;
        if (add(v, p)) cover = v;
    }

    private WindowManager.LayoutParams params(int w, int h, int extra) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | extra, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.LEFT | Gravity.TOP;
        p.setTitle(w == 1 ? "Speaker Touch Watch" : "Speaker Screen Off");
        return p;
    }

    private boolean add(View v, WindowManager.LayoutParams p) {
        if (!Settings.canDrawOverlays(context)) return false;
        try {
            windows.addView(v, p);
            return true;
        } catch (RuntimeException e) {
            Status.log("Screen control unavailable: " + e.getMessage());
            return false;
        }
    }

    private View remove(View v) {
        if (v != null) try { windows.removeViewImmediate(v); } catch (RuntimeException ignored) { }
        return null;
    }

    void close() {
        context.unregisterReceiver(button);
        handler.removeCallbacksAndMessages(null);
        cover = remove(cover);
        watcher = remove(watcher);
    }
}
