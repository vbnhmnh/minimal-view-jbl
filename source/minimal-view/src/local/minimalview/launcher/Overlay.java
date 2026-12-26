package local.minimalview.launcher;

import android.accessibilityservice.AccessibilityService;
import android.animation.ValueAnimator;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * The Back/Home pill on the right edge inside other apps, and the volume bar.
 * Uses the app's own overlay permission, so it still shows when Android drops the accessibility service
 * (common after an update). The accessibility service is only needed for Back.
 */
final class Overlay {
    private static Overlay instance;
    static long quietUntil; // hide the volume bar while dragging in the control panel

    static Overlay get(Context context) {
        if (instance == null) instance = new Overlay(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private AccessibilityService service;
    private boolean launcherVisible;
    private NavView nav;
    private VolumeView volume;
    private boolean volumeLeaving;
    private WindowManager navWindows, volumeWindows;
    private WindowManager.LayoutParams navLayout;

    private final Runnable hideVolume = new Runnable() {
        @Override public void run() { fadeOutVolume(); }
    };

    private final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return;
            int now = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", 0);
            int before = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", now);
            int max = ((AudioManager) context.getSystemService(Context.AUDIO_SERVICE)).getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            boolean limit = now == before && (now == 0 || now == max);
            if ((now == before && !limit) || SystemClock.elapsedRealtime() < quietUntil) return;
            showVolume(now / (float) Math.max(1, max));
        }
    };

    private Overlay(Context context) {
        this.context = context;
        Ui.init(context);
        context.registerReceiver(volumeReceiver, new IntentFilter("android.media.VOLUME_CHANGED_ACTION"));
    }

    void setLauncherVisible(boolean visible) {
        launcherVisible = visible;
        updateNav();
    }

    void setService(AccessibilityService next) {
        hideNav(); // the old window may belong to the service that just went away
        hideVolume();
        service = next;
        updateNav();
    }

    void updateNav() {
        if (launcherVisible) { hideNav(); return; }
        if (nav != null) return;
        WindowManager w = windows();
        if (w == null) return;
        NavView view = new NavView(context);
        navLayout = params(Ui.px(46), Ui.px(124), 0);
        navLayout.gravity = Gravity.RIGHT | Gravity.TOP;
        navLayout.x = Ui.px(4);
        navLayout.y = prefs().getInt("nav_y", Ui.px(230));
        navLayout.setTitle("Minimal View Navigation");
        if (add(w, view, navLayout)) { nav = view; navWindows = w; }
    }

    private void hideNav() {
        if (nav != null) remove(navWindows, nav);
        nav = null;
    }

    private void showVolume(float level) {
        if (volume == null) {
            WindowManager w = windows();
            if (w == null) return;
            VolumeView view = new VolumeView(context);
            WindowManager.LayoutParams p = params(Ui.px(300), Ui.px(52), WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            p.y = Ui.px(24);
            if (!add(w, view, p)) return;
            volume = view;
            volumeWindows = w;
            volume.level = level;
            volume.setAlpha(0f);
            volume.setScaleX(0.9f);
            volume.setScaleY(0.9f);
        }
        volumeLeaving = false;
        volume.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180);
        volume.slideTo(level);
        handler.removeCallbacks(hideVolume);
        handler.postDelayed(hideVolume, 1500);
    }

    private void fadeOutVolume() {
        if (volume == null) return;
        volumeLeaving = true;
        volume.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(260).withEndAction(new Runnable() {
            @Override public void run() { if (volumeLeaving) hideVolume(); } // not if the volume changed again meanwhile
        });
    }

    private void hideVolume() {
        handler.removeCallbacks(hideVolume);
        if (volume != null) remove(volumeWindows, volume);
        volume = null;
    }

    private WindowManager windows() {
        Context owner = Settings.canDrawOverlays(context) ? context : service;
        return owner == null ? null : (WindowManager) owner.getSystemService(Context.WINDOW_SERVICE);
    }

    private WindowManager.LayoutParams params(int w, int h, int extra) {
        int type = Settings.canDrawOverlays(context) ? WindowManager.LayoutParams.TYPE_PHONE
                : WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        return new WindowManager.LayoutParams(w, h, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | extra,
                PixelFormat.TRANSLUCENT);
    }

    private static boolean add(WindowManager w, View v, WindowManager.LayoutParams p) {
        try {
            w.addView(v, p);
            return true;
        } catch (RuntimeException e) {
            Log.w("MinimalView", "Overlay not added", e);
            return false;
        }
    }

    private static void remove(WindowManager w, View v) {
        try {
            w.removeViewImmediate(v);
        } catch (RuntimeException e) {
            Log.w("MinimalView", "Overlay already gone", e);
        }
    }

    private void goHome() {
        if (service != null && service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)) return;
        context.startActivity(new Intent(context, MainActivity.class).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private SharedPreferences prefs() { return context.getSharedPreferences("minimal_view", Context.MODE_PRIVATE); }

    private final class NavView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float downY;
        private int startY;
        private boolean moved;

        NavView(Context context) { super(context); }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            paint.setColor(0xB8202024);
            canvas.drawRoundRect(0, 0, w, h, w / 2, w / 2, paint);
            paint.setColor(0xF0FFFFFF);
            if (service == null) { // accessibility service not running: there is always a way back Home
                Icon.draw(canvas, paint, Icon.HOME, w / 2, h / 2, Ui.px(26));
                return;
            }
            Icon.draw(canvas, paint, Icon.BACK, w / 2, h * 0.27f, Ui.px(24));
            Icon.draw(canvas, paint, Icon.HOME, w / 2, h * 0.73f, Ui.px(24));
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY = e.getRawY();
                    startY = navLayout.y;
                    moved = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(e.getRawY() - downY) > Ui.px(18)) moved = true;
                    if (moved) {
                        int limit = context.getResources().getDisplayMetrics().heightPixels - getHeight();
                        navLayout.y = Math.max(0, Math.min(limit, startY + Math.round(e.getRawY() - downY)));
                        navWindows.updateViewLayout(this, navLayout);
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    if (moved) prefs().edit().putInt("nav_y", navLayout.y).apply();
                    else if (service != null && e.getY() < getHeight() / 2f) service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                    else goHome();
                    break;
            }
            return true;
        }
    }

    private static final class VolumeView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float level;
        private ValueAnimator slide;

        VolumeView(Context context) { super(context); }

        void slideTo(float to) {
            if (slide != null) slide.cancel();
            if (to == level) { invalidate(); return; }
            slide = ValueAnimator.ofFloat(level, to).setDuration(160);
            slide.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    level = (Float) a.getAnimatedValue();
                    invalidate();
                }
            });
            slide.start();
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), y = h / 2, r = Ui.px(4), left = Ui.px(62), right = w - Ui.px(24);
            paint.setColor(0xE6202024);
            canvas.drawRoundRect(0, 0, w, h, h / 2, h / 2, paint);
            paint.setColor(0x55FFFFFF);
            canvas.drawRoundRect(left, y - r, right, y + r, r, r, paint);
            paint.setColor(0xFFFFFFFF);
            if (level > 0) canvas.drawRoundRect(left, y - r, left + (right - left) * level, y + r, r, r, paint);
            Icon.draw(canvas, paint, Icon.VOLUME, Ui.px(34), y, Ui.px(24));
        }
    }
}
