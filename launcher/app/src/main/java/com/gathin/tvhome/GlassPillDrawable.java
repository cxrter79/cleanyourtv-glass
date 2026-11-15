package com.gathin.tvhome;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;

/**
 * A pill's background with Liquid Glass (LiquidGlass.pill): the pill is a small glass pane over the backdrop; focused,
 * activated or selected, pill_bg's own solid white, blue or light frost is drawn over the glass. pill_bg alone is the
 * look where the glass can't draw.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
final class GlassPillDrawable extends Drawable {

    private final LiquidGlass glass;
    private final LiquidGlass.Pane pane;
    private final Drawable plain;
    private final RectF rect = new RectF();

    GlassPillDrawable(LiquidGlass glass, Drawable plain) {
        this.glass = glass;
        this.pane = glass.pillPane();
        this.plain = plain.mutate();
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        Callback cb = getCallback();
        boolean drawn = false;
        if (cb instanceof View) {
            Rect b = getBounds();
            rect.set(b);
            // Under the focused white too: a pane left out of a frame loses its drawing and has to be blurred again.
            drawn = glass.draw(canvas, pane, (View) cb, rect, b.height() / 2f, 0x0FFFFFFF);
        }
        if (!drawn || plainState()) plain.draw(canvas);
    }

    /** Focused, activated (Reorder on) or selected (Control Center open): pill_bg's solid states. */
    private boolean plainState() {
        for (int s : getState()) {
            if (s == android.R.attr.state_focused || s == android.R.attr.state_activated
                    || s == android.R.attr.state_selected) return true;
        }
        return false;
    }

    @Override
    public boolean isStateful() {
        return true;
    }

    @Override
    protected boolean onStateChange(@NonNull int[] state) {
        plain.setState(state);
        return true;
    }

    @Override
    protected void onBoundsChange(@NonNull Rect bounds) {
        plain.setBounds(bounds);
    }

    @Override
    public boolean getPadding(@NonNull Rect padding) {
        return plain.getPadding(padding);
    }

    @Override
    public void setAlpha(int alpha) {
        plain.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        plain.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
