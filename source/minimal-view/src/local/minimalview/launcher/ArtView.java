package local.minimalview.launcher;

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
    private Bitmap art;

    ArtView(Context context) { super(context); }

    void setArt(Bitmap next) { art = next; prepare(); invalidate(); }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { prepare(); }

    private void prepare() {
        paint.setShader(null);
        if (art == null || getWidth() == 0) return;
        float s = Math.max(getWidth() / (float) art.getWidth(), getHeight() / (float) art.getHeight());
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate((getWidth() - art.getWidth() * s) / 2, (getHeight() - art.getHeight() * s) / 2);
        BitmapShader shader = new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        shader.setLocalMatrix(m);
        paint.setShader(shader);
    }

    @Override protected void onDraw(Canvas canvas) {
        box.set(0, 0, getWidth(), getHeight());
        float r = Ui.px(18);
        paint.setColor(art == null ? Ui.faint() : 0xFFFFFFFF);
        canvas.drawRoundRect(box, r, r, paint);
        if (art == null) {
            paint.setColor(Ui.secondary());
            Icon.draw(canvas, paint, Icon.NOTE, getWidth() / 2f, getHeight() / 2f, getWidth() * 0.3f);
        }
    }
}
