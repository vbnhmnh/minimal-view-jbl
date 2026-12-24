package local.minimalview.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.OverScroller;

/** Synced lyrics: the current line lights up, swipe to browse, tap a line to seek. */
final class LyricsView extends View {
    interface OnSeek { void seek(long ms); }

    private static final long RETURN_DELAY = 3500;
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final OverScroller scroller;
    private final GestureDetector gestures;
    private Lyrics lyrics;
    private StaticLayout[] rows = new StaticLayout[0];
    private int[] tops = new int[0];
    private int contentHeight;
    private int active = -1, previous = -1;
    private float scroll, blend = 1f;
    private boolean manual;
    private ValueAnimator animator;

    private final Runnable comeBack = new Runnable() {
        @Override public void run() {
            manual = false;
            if (lyrics != null && lyrics.times != null) animateTo(target(active), 1f);
        }
    };

    LyricsView(Context context, final OnSeek onSeek) {
        super(context);
        scroller = new OverScroller(context);
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                scroller.forceFinished(true);
                return lyrics != null;
            }

            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                if (!manual) {
                    manual = true;
                    if (animator != null) animator.cancel();
                    blend = 1f;
                }
                scroll = clamp(scroll + dy);
                invalidate();
                return true;
            }

            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                scroller.fling(0, Math.round(scroll), 0, Math.round(-vy), 0, 0, Math.round(low()), Math.round(high()));
                postInvalidateOnAnimation();
                return true;
            }

            @Override public boolean onSingleTapUp(MotionEvent e) {
                if (lyrics == null || lyrics.times == null) return false;
                float y = e.getY() + scroll;
                for (int i = 0; i < rows.length; i++) {
                    if (y >= tops[i] - gap() / 2f && y < tops[i] + rows[i].getHeight() + gap() / 2f) {
                        manual = false;
                        onSeek.seek(lyrics.times[i]);
                        return true;
                    }
                }
                return false;
            }
        });
        gestures.setIsLongpressEnabled(false);
    }

    void setLyrics(Lyrics next) {
        lyrics = next;
        active = previous = -1;
        manual = false;
        blend = 1f;
        removeCallbacks(comeBack);
        scroller.forceFinished(true);
        if (animator != null) animator.cancel();
        layoutRows();
        scroll = next == null ? 0 : next.times == null ? low() : target(-1);
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        layoutRows();
        scroll = lyrics == null ? 0 : lyrics.times == null ? low() : target(active);
    }

    private int gap() { return Ui.px(lyrics != null && lyrics.times == null ? 10 : 26); }

    private void layoutRows() {
        if (lyrics == null || getWidth() == 0) { rows = new StaticLayout[0]; return; }
        boolean synced = lyrics.times != null;
        text.setTypeface(synced ? Ui.bold : Ui.semibold);
        text.setTextSize(Ui.px(synced ? 41 : 28));
        rows = new StaticLayout[lyrics.lines.length];
        tops = new int[rows.length];
        int y = 0;
        for (int i = 0; i < rows.length; i++) {
            rows[i] = new StaticLayout(lyrics.lines[i], text, getWidth(), Layout.Alignment.ALIGN_NORMAL, 1.08f, 0, false);
            tops[i] = y;
            y += rows[i].getHeight() + gap();
        }
        contentHeight = y;
    }

    /** Scrolls so the current line sits at about 36% of the height. */
    private float target(int index) {
        if (rows.length == 0) return 0;
        int i = Math.max(0, index);
        return tops[i] - getHeight() * 0.36f;
    }

    private boolean synced() { return lyrics != null && lyrics.times != null; }
    private float low() { return synced() ? target(0) : -getHeight() * 0.12f; }
    private float high() { return synced() ? target(rows.length - 1) : Math.max(low(), contentHeight - getHeight() * 0.85f); }
    private float clamp(float v) { return Math.max(low(), Math.min(high(), v)); }

    /** Returns the ms until the next line, or -1 if no timer is needed. */
    long sync(long position) {
        if (!synced()) return -1;
        int index = lyrics.indexAt(position);
        if (index != active) {
            boolean jump = Math.abs(index - active) > 4;
            previous = active;
            active = index;
            blend = 0f;
            if (manual) { blend = 1f; invalidate(); }
            else if (jump || !isShown()) { scroll = target(index); blend = 1f; invalidate(); }
            else animateTo(target(index), 0f);
        }
        return index + 1 < lyrics.times.length ? lyrics.times[index + 1] - position : -1;
    }

    private void animateTo(final float to, final float blendFrom) {
        if (animator != null) animator.cancel();
        final float from = scroll;
        animator = ValueAnimator.ofFloat(0f, 1f).setDuration(480);
        animator.setInterpolator(new PathInterpolator(0.25f, 0.1f, 0.2f, 1f));
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                float t = (Float) a.getAnimatedValue();
                scroll = from + (to - from) * t;
                blend = Math.max(blendFrom, t);
                invalidate();
            }
        });
        animator.start();
    }

    @Override public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scroll = scroller.getCurrY();
            postInvalidateOnAnimation();
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        int h = getHeight();
        float edge = h * 0.17f;
        int color = Ui.primary() & 0xFFFFFF;
        boolean synced = synced();
        for (int i = 0; i < rows.length; i++) {
            float y = tops[i] - scroll;
            int rowHeight = rows[i].getHeight();
            if (y + rowHeight < 0) continue;
            if (y > h) break;
            float strength = synced ? 0.32f : 0.88f;
            if (synced && i == active) strength += 0.68f * blend;
            else if (synced && i == previous) strength += 0.68f * (1 - blend);
            float middle = y + rowHeight / 2f;
            strength *= Math.max(0, Math.min(1, Math.min(y, h - middle) / edge)); // fade out at the edges
            if (strength <= 0.01f) continue;
            text.setColor(color | (Math.round(255 * strength) << 24));
            canvas.save();
            canvas.translate(0, y);
            rows[i].draw(canvas);
            canvas.restore();
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        removeCallbacks(comeBack);
        boolean used = gestures.onTouchEvent(e);
        int a = e.getActionMasked();
        if ((a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) && manual && synced()) postDelayed(comeBack, RETURN_DELAY);
        return used || lyrics != null;
    }
}
