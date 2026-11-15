package com.gathin.tvhome;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * Glass Current, the now-playing progress ribbon: a gently curved lit line, 3.2dp thick, bright where the track has
 * played and subdued where it has not. Its ends rest on the baseline, 6dp above the view's bottom, and its middle
 * rises a few dp. A slow undulation travels along it for life; it is decoration and never follows the audio.
 */
public class GlassCurrentView extends View {

    private static final int SEGMENTS = 96;
    /** About 30 frames a second for the drift: smooth enough for its slow motion, half the work of 60. */
    private static final long FRAME_MS = 33;
    /** One drift cycle every 7 seconds. */
    private static final float DRIFT_PERIOD_S = 7f;

    private final float density;
    private final float stroke;
    private final float rise;
    private final float drift;
    private final float pad;
    private final Paint rest = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint head = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path restPath = new Path();
    private final Path litPath = new Path();
    private final long startMs = SystemClock.uptimeMillis();
    /** Played share, 0 to 1, or negative when the track's length is unknown (no split, no playhead). */
    private float progress = -1f;
    private int accent = 0xFFFFFFFF;
    /** 0 unfocused to 1 focused, animated: the playhead grows and the light strengthens. */
    private float focusAmount;
    private ValueAnimator focusAnimator;
    private boolean running;
    private final Runnable frame = this::invalidate;

    public GlassCurrentView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        stroke = 3.2f * density;
        rise = 9f * density;
        drift = 2.3f * density;
        pad = 12f * density;
        for (Paint p : new Paint[] {rest, lit, glow}) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }
        rest.setStrokeWidth(stroke);
        lit.setStrokeWidth(stroke);
    }

    /** Played share of the track, 0 to 1; negative when the length is unknown. */
    void setProgress(float value) {
        float p = value < 0 ? -1f : Math.min(1f, value);
        if (p == progress) return;
        progress = p;
        invalidate();
    }

    /** The lit part's colour, a light tint of the artwork's. */
    void setAccent(int argb) {
        accent = 0xFF000000 | argb;
        invalidate();
    }

    /** Drifts while true; still otherwise (hidden, or Home not on screen). */
    void setRunning(boolean value) {
        if (running == value) return;
        running = value;
        removeCallbacks(frame);
        if (running) invalidate();
    }

    @Override
    protected void onFocusChanged(boolean gainFocus, int direction, Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        if (focusAnimator != null) focusAnimator.cancel();
        focusAnimator = ValueAnimator.ofFloat(focusAmount, gainFocus ? 1f : 0f);
        focusAnimator.setDuration(gainFocus ? 320 : 220);
        focusAnimator.setInterpolator(new DecelerateInterpolator(2f));
        focusAnimator.addUpdateListener(a -> {
            focusAmount = (float) a.getAnimatedValue();
            invalidate();
        });
        focusAnimator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(frame);
        if (focusAnimator != null) focusAnimator.cancel();
    }

    /** The line's height above the baseline at u (0 to 1 along it), t seconds in: an arch plus the travelling drift. */
    private float lift(float u, float t) {
        double arch = Math.sin(Math.PI * u);
        double wave = Math.sin(2 * Math.PI * (1.1 * u - t / DRIFT_PERIOD_S));
        return (float) (rise * arch + drift * arch * wave);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        if (w <= 0) return;
        float t = (SystemClock.uptimeMillis() - startMs) / 1000f;
        float base = getHeight() - 6f * density;
        float x0 = pad;
        float span = w - 2 * pad;
        boolean known = progress >= 0f;
        float p = known ? progress : 0f;

        restPath.reset();
        litPath.reset();
        float splitX = x0 + span * p;
        float splitY = base - lift(p, t);
        boolean restStarted = false;
        for (int i = 0; i <= SEGMENTS; i++) {
            float u = (float) i / SEGMENTS;
            float x = x0 + span * u;
            float y = base - lift(u, t);
            if (u <= p) {
                if (i == 0) litPath.moveTo(x, y); else litPath.lineTo(x, y);
            }
            if (u >= p) {
                if (!restStarted) {
                    restPath.moveTo(splitX, splitY);
                    restStarted = true;
                }
                restPath.lineTo(x, y);
            }
        }
        if (p > 0f) litPath.lineTo(splitX, splitY);

        rest.setColor(Math.round(0x4D + 0x1A * focusAmount) << 24 | 0xFFFFFF);
        canvas.drawPath(restPath, rest);

        int rgb = accent & 0xFFFFFF;
        if (known && p > 0f) {
            // The light around the played part: two wide faint strokes instead of a blur, which the GPU draws for free.
            float strength = 1f + 0.8f * focusAmount;
            glow.setStrokeWidth(stroke + 9f * density);
            glow.setColor(Math.round(0x14 * strength) << 24 | rgb);
            canvas.drawPath(litPath, glow);
            glow.setStrokeWidth(stroke + 4f * density);
            glow.setColor(Math.round(0x2E * strength) << 24 | rgb);
            canvas.drawPath(litPath, glow);
            lit.setColor(0xFF000000 | rgb);
            canvas.drawPath(litPath, lit);
        }
        if (known) {
            if (focusAmount > 0f) {
                head.setColor(Math.round(0x40 * focusAmount) << 24 | rgb);
                canvas.drawCircle(splitX, splitY, 13f * density * focusAmount, head);
            }
            head.setColor(0xFFFFFFFF);
            canvas.drawCircle(splitX, splitY, (3.4f + 3.1f * focusAmount) * density, head);
        }
        if (running) {
            removeCallbacks(frame);
            postOnAnimationDelayed(frame, FRAME_MS);
        }
    }
}
