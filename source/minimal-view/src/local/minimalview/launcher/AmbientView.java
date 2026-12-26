package local.minimalview.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Blurred color background taken from the cover art. The bitmap is only 32x20, so it costs almost no memory. */
final class AmbientView extends View {
    private static final int W = 32, H = 20;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final RectF full = new RectF();
    private Bitmap source, now, before;
    private float mix = 1f;
    private ValueAnimator fade;

    AmbientView(Context context) {
        super(context);
        now = build(null);
    }

    void setArt(Bitmap art) {
        source = art;
        if (fade != null) fade.cancel();
        before = before == null ? now : blend(before, now, mix); // interrupted fade: continue from what is on screen
        now = build(art);
        mix = 0f;
        fade = ValueAnimator.ofFloat(0f, 1f).setDuration(700);
        fade.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                mix = (Float) a.getAnimatedValue();
                if (mix >= 1f) before = null;
                invalidate();
            }
        });
        fade.start();
    }

    private static Bitmap blend(Bitmap from, Bitmap to, float t) {
        Bitmap out = from.copy(Bitmap.Config.ARGB_8888, true);
        Paint p = new Paint();
        p.setAlpha(Math.round(255 * t));
        new Canvas(out).drawBitmap(to, 0, 0, p);
        return out;
    }

    void refreshTheme() { setArt(source); }

    private static Bitmap build(Bitmap art) {
        int[] px = new int[W * H];
        if (art == null) {
            for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
                float t = (x / (float) W + y / (float) H) / 2;
                px[y * W + x] = Ui.light ? Color.rgb((int) (240 - 16 * t), (int) (240 - 12 * t), 247)
                        : Color.rgb((int) (24 - 12 * t), (int) (24 - 14 * t), (int) (34 - 12 * t));
            }
        } else {
            Bitmap small = Bitmap.createScaledBitmap(art, W, W, true);
            small.getPixels(px, 0, W, 0, (W - H) / 2, W, H);
            for (int i = 0; i < 3; i++) px = blur(px);
            float light = 0;
            float[] hsv = new float[3];
            for (int c : px) light += (0.3f * Color.red(c) + 0.59f * Color.green(c) + 0.11f * Color.blue(c)) / 255f;
            light /= px.length;
            // Keep the background dark (or light) enough for readable text, even with a white cover.
            float gain = Math.min(1.15f, 0.27f / Math.max(0.05f, light));
            for (int i = 0; i < px.length; i++) {
                Color.colorToHSV(px[i], hsv);
                hsv[1] = Math.min(1f, hsv[1] * 1.25f);
                if (!Ui.light) hsv[2] = Math.min(0.55f, hsv[2] * gain + 0.02f);
                int c = Color.HSVToColor(hsv);
                px[i] = !Ui.light ? c : Color.rgb(tint(Color.red(c)), tint(Color.green(c)), tint(Color.blue(c)));
            }
        }
        return Bitmap.createBitmap(px, W, H, Bitmap.Config.ARGB_8888);
    }

    private static int tint(int v) { return 191 + v / 4; }

    private static int[] blur(int[] in) {
        int[] out = new int[in.length];
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            int r = 0, g = 0, b = 0;
            for (int dy = -3; dy <= 3; dy++) for (int dx = -3; dx <= 3; dx++) {
                int c = in[Math.max(0, Math.min(H - 1, y + dy)) * W + Math.max(0, Math.min(W - 1, x + dx))];
                r += Color.red(c); g += Color.green(c); b += Color.blue(c);
            }
            out[y * W + x] = Color.rgb(r / 49, g / 49, b / 49);
        }
        return out;
    }

    @Override protected void onDraw(Canvas canvas) {
        full.set(0, 0, getWidth(), getHeight());
        if (before != null) {
            paint.setAlpha(255);
            canvas.drawBitmap(before, null, full, paint);
        }
        paint.setAlpha(before == null ? 255 : Math.round(255 * mix));
        canvas.drawBitmap(now, null, full, paint);
    }
}
