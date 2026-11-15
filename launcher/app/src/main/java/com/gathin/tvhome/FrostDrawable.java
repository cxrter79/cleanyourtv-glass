package com.gathin.tvhome;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;

/**
 * Frosted glass for windows over other apps (the Control Center). {@link LiquidGlass} only sees Home's own backdrop
 * and this TV has no cross-window blur, so this is the look without the blur: a translucent fill that darkens
 * slightly towards the bottom, and LiquidGlass's rim, lit from the top left. The rim follows the shader's profile:
 * brightest where the edge faces the light, about half as bright on the far side, faint along the edges in between.
 * {@link #setFocused} swaps the glass for tvOS's solid white focus.
 *
 * With {@link #useScreenGlass} it is real Liquid Glass while a screenshot of what's behind the panel is there
 * (ScreenGlass, Android 13 and up), and this frost only where there is none.
 */
final class FrostDrawable extends Drawable {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final float radius, rimWidth;
    private final int top, bottom, rimLight;
    private final int focusColor;
    private boolean focused;
    /** ScreenGlass's pane (a LiquidGlass.Pane, kept untyped so older Androids never load it) and its tint. */
    private Object screenPane;
    private int screenTint;

    /**
     * @param top      fill colour at the top edge
     * @param bottom   fill colour at the bottom edge
     * @param rimLight the rim where it faces the light; the far side gets half its alpha, the sides a quarter
     */
    FrostDrawable(float radius, float rimWidth, int top, int bottom, int rimLight, int focusColor) {
        this.radius = radius;
        this.rimWidth = rimWidth;
        this.top = top;
        this.bottom = bottom;
        this.rimLight = rimLight;
        this.focusColor = focusColor;
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(rimWidth);
    }

    /** Draws Liquid Glass over the panel's screenshot when there is one, tinted with the premultiplied-to-be ARGB tint. */
    void useScreenGlass(float density, int tint) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        screenPane = ScreenGlass.pane(density);
        screenTint = tint;
    }

    void setFocused(boolean focused) {
        if (this.focused == focused) return;
        this.focused = focused;
        invalidateSelf();
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        box.set(bounds);
        fill.setShader(new LinearGradient(0, bounds.top, 0, bounds.bottom, top, bottom, Shader.TileMode.CLAMP));
        int a = rimLight >>> 24, rgb = rimLight & 0xFFFFFF;
        rim.setShader(new LinearGradient(bounds.left, bounds.top, bounds.right, bounds.bottom,
                new int[]{rimLight, (a / 4) << 24 | rgb, (a / 2) << 24 | rgb},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas canvas) {
        if (focused) {
            fill.setShader(null);
            fill.setColor(focusColor);
            canvas.drawRoundRect(box, radius, radius, fill);
            onBoundsChange(getBounds());   // the glass fill back for the next unfocused draw
            return;
        }
        if (screenPane != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && getCallback() instanceof View && ScreenGlass.draw(canvas, (LiquidGlass.Pane) screenPane,
                (View) getCallback(), box, radius, screenTint)) {
            return;
        }
        canvas.drawRoundRect(box, radius, radius, fill);
        float inset = rimWidth / 2f;
        box.inset(inset, inset);
        canvas.drawRoundRect(box, radius - inset, radius - inset, rim);
        box.inset(-inset, -inset);
    }

    /** The rounded outline, so a shadow or a window blur follows the corners. */
    @Override
    public void getOutline(Outline outline) {
        outline.setRoundRect(getBounds(), radius);
    }

    @Override
    public void setAlpha(int alpha) {
        fill.setAlpha(alpha);
        rim.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
        fill.setColorFilter(filter);
        rim.setColorFilter(filter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
