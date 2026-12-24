package local.minimalview.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;

/** Thick slider in the style of Control Center. */
final class SliderView extends View {
    interface OnValue { void changed(float value); }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final int icon;
    private final OnValue onValue;
    private float value;

    SliderView(Context context, int icon, String label, OnValue onValue) {
        super(context);
        this.icon = icon;
        this.onValue = onValue;
        setContentDescription(label);
    }

    void setValue(float v) { value = Math.max(0, Math.min(1, v)); invalidate(); }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        clip.reset();
        clip.addRoundRect(0, 0, w, h, Ui.px(20), Ui.px(20), Path.Direction.CW);
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.save();
        canvas.clipPath(clip);
        canvas.drawColor(Ui.light ? 0xFFD9D9E0 : 0xFF47474E);
        paint.setColor(0xFFFFFFFF);
        canvas.drawRect(0, 0, getWidth() * value, getHeight(), paint);
        canvas.restore();
        paint.setColor(0xFF77777F);
        Icon.draw(canvas, paint, icon, Ui.px(36), getHeight() / 2f, Ui.px(28));
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) return true;
        setValue(e.getX() / getWidth());
        onValue.changed(value);
        return true;
    }
}
