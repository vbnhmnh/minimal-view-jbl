package local.minimalview.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/** Cover art with true rounded corners (clipped with a shader, no square corners showing). */
final class ArtView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF box = new RectF();
    private Bitmap art, before; // before: the previous cover, only kept while fading
    private float mix = 1f;
    private ValueAnimator fade;

    ArtView(Context context) { super(context); }

    void setArt(Bitmap next) {
        if (fade != null) fade.cancel();
        before = art;
        art = next;
        mix = 0f;
        fade = ValueAnimator.ofFloat(0f, 1f).setDuration(450);
        fade.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                mix = (Float) a.getAnimatedValue();
                if (mix >= 1f) before = null;
                invalidate();
            }
        });
        fade.start();
    }

    private void cover(Canvas canvas, Bitmap art, float alpha, float r) {
        float s = Math.max(getWidth() / (float) art.getWidth(), getHeight() / (float) art.getHeight());
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate((getWidth() - art.getWidth() * s) / 2, (getHeight() - art.getHeight() * s) / 2);
        BitmapShader shader = new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        shader.setLocalMatrix(m);
        paint.setShader(shader);
        paint.setColor(0xFFFFFFFF);
        paint.setAlpha(Math.round(255 * alpha));
        canvas.drawRoundRect(box, r, r, paint);
        paint.setShader(null);
    }

    @Override protected void onDraw(Canvas canvas) {
        box.set(0, 0, getWidth(), getHeight());
        float r = Ui.px(18);
        if (art == null || (before == null && mix < 1f)) {
            paint.setColor(Ui.faint());
            canvas.drawRoundRect(box, r, r, paint);
            paint.setColor(Ui.secondary());
            Icon.draw(canvas, paint, Icon.NOTE, getWidth() / 2f, getHeight() / 2f, getWidth() * 0.3f);
        }
        if (before != null) cover(canvas, before, art == null ? 1f - mix : 1f, r);
        if (art != null) cover(canvas, art, mix, r);
    }
}
