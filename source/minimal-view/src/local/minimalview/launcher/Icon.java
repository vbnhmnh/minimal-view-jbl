package local.minimalview.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;

/** Icon button drawn with vector strokes; shrinks slightly when pressed. */
final class Icon extends View {
    static final int PLAY = 0, PAUSE = 1, NEXT = 2, PREV = 3, GRID = 4, SLIDERS = 5, NOTE = 6,
            VOLUME = 7, SUN = 8, MOON = 9, WIFI = 10, BLUETOOTH = 11, GEAR = 12, BACK = 13, HOME = 14, POWER = 15,
            SPOTIFY = 16, AIRPLAY = 17;

    private static final Path path = new Path();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int type;
    private final float size;
    private final boolean plate;

    Icon(Context context, int type, float size, boolean plate, String label) {
        super(context);
        this.type = type;
        this.size = size;
        this.plate = plate;
        setContentDescription(label);
        setClickable(true);
    }

    void setType(int next) { if (type != next) { type = next; invalidate(); } }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) animate().scaleX(0.86f).scaleY(0.86f).setDuration(80);
        else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) animate().scaleX(1).scaleY(1).setDuration(160);
        return super.onTouchEvent(e);
    }

    @Override protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        if (plate) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Ui.faint());
            canvas.drawCircle(cx, cy, Math.min(cx, cy), paint);
        }
        paint.setColor(Ui.primary());
        draw(canvas, paint, type, cx, cy, Ui.px(size));
    }

    /** s = side of the icon box; inner coordinates use a 24x24 grid. */
    static void draw(Canvas c, Paint p, int type, float cx, float cy, float s) {
        float u = s / 24f;
        c.save();
        c.translate(cx - s / 2, cy - s / 2);
        c.scale(u, u);
        p.setStyle(Paint.Style.FILL);
        p.setStrokeWidth(2.1f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        path.reset();
        path.setFillType(Path.FillType.WINDING); // reset() keeps the type that Path.op() leaves behind
        switch (type) {
            case PLAY:
                p.setStyle(Paint.Style.FILL_AND_STROKE);
                triangle(6, 4, 20, 12, 20);
                shape(c, p, u);
                break;
            case PAUSE:
                c.drawRoundRect(5, 3, 10, 21, 1.6f, 1.6f, p);
                c.drawRoundRect(14, 3, 19, 21, 1.6f, 1.6f, p);
                break;
            case NEXT:
            case PREV:
                if (type == PREV) c.scale(-1, 1, 12, 12);
                p.setStyle(Paint.Style.FILL_AND_STROKE);
                p.setStrokeWidth(1.6f);
                triangle(1.5f, 6, 11, 12, 18);
                triangle(12.5f, 6, 22, 12, 18);
                shape(c, p, u);
                break;
            case GRID:
                for (int y = 0; y < 2; y++) for (int x = 0; x < 2; x++)
                    c.drawRoundRect(3 + x * 10, 3 + y * 10, 11 + x * 10, 11 + y * 10, 2.4f, 2.4f, p);
                break;
            case SLIDERS:
                c.drawLine(3, 8, 21, 8, p);
                c.drawLine(3, 16, 21, 16, p);
                c.drawCircle(15.5f, 8, 3.2f, p);
                c.drawCircle(8.5f, 16, 3.2f, p);
                break;
            case NOTE:
                // One path, so the translucent parts do not show where they overlap.
                path.addCircle(7, 18, 3.2f, Path.Direction.CW);
                path.addCircle(17, 16, 3.2f, Path.Direction.CW);
                path.addRect(8.6f, 5, 10.2f, 18, Path.Direction.CW);
                path.addRect(18.6f, 3, 20.2f, 16, Path.Direction.CW);
                path.moveTo(8.6f, 5); path.lineTo(20.2f, 2.6f); path.lineTo(20.2f, 6.2f); path.lineTo(8.6f, 8.6f); path.close();
                shape(c, p, u);
                break;
            case VOLUME:
                path.moveTo(3, 9); path.lineTo(7, 9); path.lineTo(12, 4.5f); path.lineTo(12, 19.5f);
                path.lineTo(7, 15); path.lineTo(3, 15); path.close();
                shape(c, p, u);
                p.setStyle(Paint.Style.STROKE);
                c.drawArc(9, 7.5f, 17, 16.5f, -48, 96, false, p);
                c.drawArc(8, 4, 21.5f, 20, -48, 96, false, p);
                break;
            case SUN:
                c.drawCircle(12, 12, 4.4f, p);
                for (int i = 0; i < 8; i++) {
                    c.save();
                    c.rotate(45 * i, 12, 12);
                    c.drawLine(12, 2.2f, 12, 4.4f, p);
                    c.restore();
                }
                break;
            case MOON:
                path.addCircle(12, 12, 9, Path.Direction.CW);
                Path bite = new Path();
                bite.addCircle(16.5f, 8.5f, 8, Path.Direction.CW);
                path.op(bite, Path.Op.DIFFERENCE);
                shape(c, p, u);
                break;
            case WIFI:
                c.drawCircle(12, 19, 1.8f, p);
                p.setStyle(Paint.Style.STROKE);
                c.drawArc(7.5f, 13.5f, 16.5f, 22.5f, -135, 90, false, p);
                c.drawArc(4, 9.2f, 20, 25.2f, -135, 90, false, p);
                c.drawArc(0.5f, 5, 23.5f, 28, -135, 90, false, p);
                break;
            case BLUETOOTH:
                p.setStyle(Paint.Style.STROKE);
                path.moveTo(6.5f, 7.5f); path.lineTo(17, 16.5f); path.lineTo(12, 21.5f); path.lineTo(12, 2.5f);
                path.lineTo(17, 7.5f); path.lineTo(6.5f, 16.5f);
                shape(c, p, u);
                break;
            case SPOTIFY:
                spotify();
                shape(c, p, u);
                break;
            case AIRPLAY:
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2);
                path.moveTo(6.5f, 17); path.lineTo(5, 17); path.quadTo(3, 17, 3, 15);
                path.lineTo(3, 6.5f); path.quadTo(3, 4.5f, 5, 4.5f);
                path.lineTo(19, 4.5f); path.quadTo(21, 4.5f, 21, 6.5f);
                path.lineTo(21, 15); path.quadTo(21, 17, 19, 17); path.lineTo(17.5f, 17);
                shape(c, p, u);
                path.reset();
                p.setStyle(Paint.Style.FILL);
                path.moveTo(12, 14); path.lineTo(17.5f, 20.5f); path.lineTo(6.5f, 20.5f); path.close();
                shape(c, p, u);
                break;
            case GEAR:
                p.setStyle(Paint.Style.STROKE);
                c.drawCircle(12, 12, 3, p);
                c.drawCircle(12, 12, 6.8f, p);
                p.setStrokeWidth(3);
                for (int i = 0; i < 8; i++) {
                    c.save();
                    c.rotate(45 * i, 12, 12);
                    c.drawLine(12, 2.6f, 12, 4, p);
                    c.restore();
                }
                break;
            case BACK:
                p.setStyle(Paint.Style.STROKE);
                path.moveTo(15, 5); path.lineTo(8, 12); path.lineTo(15, 19);
                shape(c, p, u);
                break;
            case POWER:
                p.setStyle(Paint.Style.STROKE);
                c.drawArc(4, 4.5f, 20, 20.5f, -50, 280, false, p);
                c.drawLine(12, 2.5f, 12, 11, p);
                break;
            case HOME:
                p.setStyle(Paint.Style.STROKE);
                path.moveTo(4, 11); path.lineTo(12, 4); path.lineTo(20, 11);
                path.moveTo(6, 10); path.lineTo(6, 20); path.lineTo(18, 20); path.lineTo(18, 10);
                shape(c, p, u);
                break;
        }
        p.setStyle(Paint.Style.FILL);
        c.restore();
    }

    /** A disc with three curves cut out, so whatever is behind shows through them. */
    private static void spotify() {
        final float k = 20; // outlines are made at a large size to keep the curves smooth
        path.addCircle(12 * k, 12 * k, 12 * k, Path.Direction.CW);
        curve(4.7f, 8.2f, 13, 5.9f, 19.6f, 9.8f, 2.3f, k);
        curve(5.4f, 11.8f, 12.6f, 9.9f, 18.1f, 13.5f, 1.9f, k);
        curve(5.8f, 15.7f, 12, 14.3f, 16.9f, 16.9f, 1.6f, k);
        Matrix m = new Matrix();
        m.setScale(0.85f / k, 0.85f / k);
        m.postTranslate(1.8f, 1.8f);
        path.transform(m);
    }

    private static void curve(float x1, float y1, float cx, float cy, float x2, float y2, float width, float k) {
        Path line = new Path(), outline = new Path();
        line.moveTo(x1 * k, y1 * k);
        line.quadTo(cx * k, cy * k, x2 * k, y2 * k);
        Paint pen = new Paint();
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeWidth(width * k);
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.getFillPath(line, outline);
        path.op(outline, Path.Op.DIFFERENCE);
    }

    /** Android 7 draws a path at its own size and then stretches the picture, so enlarge the path itself instead. */
    private static void shape(Canvas c, Paint p, float u) {
        float stroke = p.getStrokeWidth();
        Matrix m = new Matrix();
        m.setScale(u, u);
        path.transform(m);
        p.setStrokeWidth(stroke * u);
        c.save();
        c.scale(1 / u, 1 / u);
        c.drawPath(path, p);
        c.restore();
        p.setStrokeWidth(stroke);
    }

    private static void triangle(float left, float top, float right, float mid, float bottom) {
        path.moveTo(left, top);
        path.lineTo(right, mid);
        path.lineTo(left, bottom);
        path.close();
    }
}
