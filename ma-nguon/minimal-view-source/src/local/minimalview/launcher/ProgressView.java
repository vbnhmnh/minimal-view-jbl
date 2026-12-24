package local.minimalview.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/** Thanh tiến trình kéo được, có thời gian đã phát và còn lại. */
final class ProgressView extends View {
    interface OnSeek { void seek(long ms); }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final OnSeek onSeek;
    private long position, duration;
    private boolean dragging;

    ProgressView(Context context, OnSeek onSeek) {
        super(context);
        this.onSeek = onSeek;
        setContentDescription("Song progress");
    }

    void set(long position, long duration) {
        if (dragging) return;
        this.position = duration > 0 ? Math.min(position, duration) : position;
        this.duration = duration;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), y = Ui.px(20), h = Ui.px(dragging ? 11 : 6);
        paint.setColor(Ui.alpha(Ui.primary(), 55));
        canvas.drawRoundRect(0, y - h / 2, w, y + h / 2, h / 2, h / 2, paint);
        if (duration > 0) {
            float x = Math.max(h, w * position / duration);
            paint.setColor(Ui.alpha(Ui.primary(), dragging ? 255 : 215));
            canvas.drawRoundRect(0, y - h / 2, x, y + h / 2, h / 2, h / 2, paint);
        }
        paint.setTypeface(Ui.medium);
        paint.setFontFeatureSettings("tnum");
        paint.setTextSize(Ui.px(16));
        paint.setColor(Ui.secondary());
        canvas.drawText(time(position), 0, Ui.px(49), paint);
        if (duration > 0) {
            String left = "-" + time(duration - position);
            canvas.drawText(left, w - paint.measureText(left), Ui.px(49), paint);
        }
    }

    private static String time(long ms) {
        long s = Math.max(0, ms / 1000);
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (duration <= 0) return false;
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_CANCEL) {
            dragging = false;
        } else {
            dragging = true;
            position = (long) (Math.max(0, Math.min(1, e.getX() / getWidth())) * duration);
            if (a == MotionEvent.ACTION_UP) {
                dragging = false;
                onSeek.seek(position);
            }
        }
        invalidate();
        return true;
    }
}
