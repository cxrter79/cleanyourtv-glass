package com.gathin.tvhome;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.animation.DecelerateInterpolator;

import androidx.annotation.NonNull;

/**
 * glass_style lift: the light on a tile, as on Apple TV. At rest a faint highlight runs along the tile's top edge;
 * focused, the edge brightens and a soft glare from above the top left slides across the tile as it lifts. Drawn as
 * the card's foreground, so the card's rounded outline clips it.
 */
final class TileGlare extends Drawable {

    private final float density;
    private final Paint glare = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** A unit glare (radius 1 at the origin), moved and sized with its local matrix instead of remade each frame. */
    private final RadialGradient glareShader = new RadialGradient(0f, 0f, 1f,
            new int[] {0x8CFFFFFF, 0x2EFFFFFF, 0x00FFFFFF}, new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
    private final Matrix matrix = new Matrix();
    private final RectF rect = new RectF();
    private float radius;
    /** 0 at rest, 1 focused. */
    private float focus;
    /** Where the glare has slid to, 0 (the top left) to 1. */
    private float sweep;
    private ValueAnimator focusAnim, sweepAnim;

    TileGlare(float density) {
        this.density = density;
        glare.setShader(glareShader);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(1.5f * density);
    }

    /** Focus on or off; the glare slides in again each time the tile is focused. */
    void setFocused(boolean focused, boolean animate) {
        if (focusAnim != null) focusAnim.cancel();
        if (sweepAnim != null) sweepAnim.cancel();
        if (!animate) {
            focus = focused ? 1f : 0f;
            sweep = 1f;
            invalidateSelf();
            return;
        }
        focusAnim = ValueAnimator.ofFloat(focus, focused ? 1f : 0f).setDuration(focused ? 320 : 180);
        focusAnim.addUpdateListener(a -> {
            focus = (float) a.getAnimatedValue();
            invalidateSelf();
        });
        focusAnim.start();
        if (focused) {
            sweepAnim = ValueAnimator.ofFloat(0f, 1f).setDuration(900);
            sweepAnim.setInterpolator(new DecelerateInterpolator(1.6f));
            sweepAnim.addUpdateListener(a -> {
                sweep = (float) a.getAnimatedValue();
                invalidateSelf();
            });
            sweepAnim.start();
        }
    }

    @Override
    protected void onBoundsChange(@NonNull Rect b) {
        radius = AppAdapter.cornerRadius(b.width(), density);
        float inset = rim.getStrokeWidth() / 2f;
        rect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
        // Bright along the top edge, gone by the middle, a faint catch along the bottom.
        rim.setShader(new LinearGradient(0, b.top, 0, b.bottom, new int[] {0x99FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x26FFFFFF},
                new float[] {0f, 0.42f, 0.8f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        Rect b = getBounds();
        if (b.isEmpty()) return;
        if (focus > 0f) {
            float w = b.width(), h = b.height();
            matrix.setScale(w * 0.95f, w * 0.95f);
            matrix.postTranslate(b.left + w * (0.08f + 0.42f * sweep), b.top - h * 0.38f);
            glareShader.setLocalMatrix(matrix);
            glare.setAlpha(Math.round(255 * focus));
            canvas.drawRect(b, glare);
        }
        rim.setAlpha(Math.round(255 * (0.3f + 0.7f * focus)));
        canvas.drawRoundRect(rect, radius, radius, rim);
    }

    @Override
    public void setAlpha(int alpha) {
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
