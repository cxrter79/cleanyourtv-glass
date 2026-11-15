package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.view.View;
import android.view.ViewParent;

import androidx.annotation.RequiresApi;

/**
 * Liquid Glass for the Control Center, which is a window of its own over Home or any app, so it can't redraw the views
 * behind it the way {@link LiquidGlass} does for Home. Instead InputKeyService takes one screenshot just before the
 * panel opens (AccessibilityService.takeScreenshot, Android 11 and up, no prompt) and each control bends, frosts and
 * lights that picture through LiquidGlass's shader. The screenshot stays on the GPU as a hardware bitmap, is never
 * saved, and is let go when the panel closes. Apps that protect their picture (FLAG_SECURE: Netflix, Disney+) come
 * out black, and the glass then reads as smoked glass over them.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
final class ScreenGlass {

    /** The screenshot is blurred at this fraction of its size, as LiquidGlass does with Home. */
    private static final int DOWN = 4;

    private static Bitmap backdrop;
    private static HardwareBuffer buffer;
    /** Goes up with each screenshot, so panes copy the new one and a closing panel only lets go of its own. */
    private static int generation;

    private ScreenGlass() {
    }

    /** The screenshot for the panel about to open; the one before (if any) is let go. Main thread only. */
    static void set(Bitmap screen, HardwareBuffer hardware) {
        release();
        backdrop = screen;
        buffer = hardware;
        generation++;
    }

    static int generation() {
        return generation;
    }

    /** Lets go of the screenshot taken for generation {@code forGeneration}, unless a newer one replaced it. */
    static void release(int forGeneration) {
        if (forGeneration == generation) release();
    }

    private static void release() {
        backdrop = null;
        if (buffer != null && !buffer.isClosed()) buffer.close();
        buffer = null;
    }

    /** A pane for the panel's controls: a wide bevel and a clear bend, the look of tvOS 26's Control Center. */
    static LiquidGlass.Pane pane(float density) {
        return new LiquidGlass.Pane(16 * density, 11 * density, 7 * density, 1.4f * density, 0.08f);
    }

    /**
     * Draws the pane at {@code rect} (in {@code host}'s coordinates) over the screenshot, as LiquidGlass.draw does over
     * Home. False without a screenshot or on a software canvas, so the caller draws its plain look.
     */
    static boolean draw(Canvas canvas, LiquidGlass.Pane pane, View host, RectF rect, float radius, int tint) {
        Bitmap screen = backdrop;
        if (screen == null || !canvas.isHardwareAccelerated() || rect.isEmpty()) return false;
        float[] at = {0f, 0f};
        if (!offsetOnScreen(host, at)) return false;
        float margin = pane.refraction + pane.blur * 2f;
        float w = rect.width(), h = rect.height();
        float left = at[0] + rect.left, top = at[1] + rect.top;
        float[] was = pane.recordedAt;
        if (pane.recordedGeneration != generation || was[0] != left || was[1] != top || was[2] != w || was[3] != h
                || !pane.node.hasDisplayList() || !pane.blurred.hasDisplayList()) {
            int nodeW = (int) Math.ceil(w + 2 * margin), nodeH = (int) Math.ceil(h + 2 * margin);
            record(pane, screen, left - margin, top - margin, nodeW, nodeH);
            pane.recordedGeneration = generation;
            was[0] = left;
            was[1] = top;
            was[2] = w;
            was[3] = h;
        }
        LiquidGlass.shape(pane, margin, w, h, radius, tint);
        int save = canvas.save();
        canvas.translate(rect.left - margin, rect.top - margin);
        canvas.drawRenderNode(pane.node);
        canvas.restoreToCount(save);
        return true;
    }

    /** The screenshot under the screen area (x, y, w, h), small and blurred, and the pane's node over it. */
    private static void record(LiquidGlass.Pane pane, Bitmap screen, float x, float y, int w, int h) {
        int smallW = (w + DOWN - 1) / DOWN, smallH = (h + DOWN - 1) / DOWN;
        pane.blurred.setPosition(0, 0, smallW, smallH);
        RecordingCanvas rc = pane.blurred.beginRecording(smallW, smallH);
        try {
            rc.scale(1f / DOWN, 1f / DOWN);
            rc.translate(-x, -y);
            rc.drawBitmap(screen, 0f, 0f, null);
        } finally {
            pane.blurred.endRecording();
        }
        pane.node.setPosition(0, 0, w, h);
        RecordingCanvas up = pane.node.beginRecording(w, h);
        try {
            up.scale(DOWN, DOWN);
            up.drawRenderNode(pane.blurred);
        } finally {
            pane.node.endRecording();
        }
    }

    /**
     * {@code view}'s top left on the screen from the layout alone: the panel's own entrance (scale, translation) is
     * left out, as LiquidGlass leaves out a pill's lift, so the glass isn't copied again on every frame of it. The
     * panel's window fills the screen from its top left.
     */
    private static boolean offsetOnScreen(View view, float[] out) {
        float x = 0f, y = 0f;
        View v = view;
        while (true) {
            x += v.getLeft();
            y += v.getTop();
            ViewParent parent = v.getParent();
            if (!(parent instanceof View)) break;
            v = (View) parent;
            x -= v.getScrollX();
            y -= v.getScrollY();
        }
        out[0] = x;
        out[1] = y;
        return true;
    }
}
