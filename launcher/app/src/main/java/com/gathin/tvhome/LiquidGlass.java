package com.gathin.tvhome;

import android.graphics.Canvas;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

import androidx.annotation.RequiresApi;

import java.util.ArrayList;
import java.util.List;

/**
 * Liquid Glass, as on tvOS 26 (config.xml liquid_glass): a pane that shows Home's backdrop (the wallpaper, the
 * now-playing artwork and its scrim) through it, frosted, bent at its rounded edge like the rim of a lens and lit
 * along that rim from the top left.
 *
 * Android has no backdrop filter, so each pane redraws the views under homeContent into its own RenderNode, the
 * size of the pane plus a margin for the blur, and gives that node a blur followed by an AGSL shader. It needs
 * Android 13 (RuntimeShader) and a hardware canvas; {@link #draw} returns false otherwise and the caller draws its
 * flat look instead. The GPU does the work: nothing is read back, and the hardware wallpaper bitmap stays on the GPU.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
final class LiquidGlass {

    /**
     * The pane: a rounded rectangle at {@code origin} of size {@code size} inside the node. Inside it the backdrop is
     * sampled through a circular edge profile {@code bevel} px wide that pulls it in by up to {@code refraction} px
     * (with a touch of colour fringing), a little more saturated and lifted towards white ({@code frost}), under a
     * premultiplied {@code tint}. The rim is a {@code rim} px line, brightest where the edge faces the light (top
     * left), about half as bright on the far side, with a soft glow along the bevel. Outside it is clear.
     */
    private static final String SHADER =
            "uniform shader content;\n"
            + "uniform float2 origin;\n"
            + "uniform float2 size;\n"
            + "uniform float radius;\n"
            + "uniform float bevel;\n"
            + "uniform float refraction;\n"
            + "uniform float rim;\n"
            + "uniform float frost;\n"
            + "uniform float4 tint;\n"
            + "float box(float2 p, float2 b, float r) {\n"
            + "  float2 q = abs(p) - b + r;\n"
            + "  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;\n"
            + "}\n"
            + "half4 main(float2 xy) {\n"
            + "  float2 hs = size * 0.5;\n"
            + "  float2 p = xy - origin - hs;\n"
            + "  float d = box(p, hs, radius);\n"
            + "  if (d > 1.0) return half4(0.0);\n"
            + "  float2 g = float2(box(p + float2(1.0, 0.0), hs, radius) - box(p - float2(1.0, 0.0), hs, radius),\n"
            + "                    box(p + float2(0.0, 1.0), hs, radius) - box(p - float2(0.0, 1.0), hs, radius));\n"
            + "  float2 n = g / max(length(g), 0.0001);\n"
            + "  float inside = max(-d, 0.0);\n"
            + "  float x = clamp(1.0 - inside / bevel, 0.0, 1.0);\n"
            + "  float bend = refraction * (1.0 - sqrt(1.0 - x * x));\n"
            + "  float2 at = xy - n * bend;\n"
            + "  float2 fringe = n * bend * 0.08;\n"
            + "  float3 c = float3(content.eval(at - fringe).r, content.eval(at).g, content.eval(at + fringe).b);\n"
            + "  float lum = dot(c, float3(0.2126, 0.7152, 0.0722));\n"
            + "  c = clamp(mix(float3(lum), c, 1.15), 0.0, 1.0);\n"
            + "  c = mix(c, float3(1.0), frost);\n"
            + "  c = c * (1.0 - tint.a) + tint.rgb;\n"
            + "  float facing = dot(n, normalize(float2(-0.55, -0.85)));\n"
            + "  float lit = facing > 0.0 ? facing : -facing * 0.5;\n"
            + "  float edge = 1.0 - smoothstep(0.0, rim, inside);\n"
            + "  float spec = edge * (0.28 + 0.72 * lit * lit) * 0.9 + x * x * x * lit * 0.16;\n"
            + "  c = c + (1.0 - c) * spec;\n"
            + "  float cover = clamp(0.5 - d, 0.0, 1.0);\n"
            + "  return half4(half3(c * cover), half(cover));\n"
            + "}\n";

    /** The backdrop is blurred at this fraction of its size: the blur's cost falls with its area. */
    private static final int DOWN = 4;

    /**
     * One pane: {@code blurred} holds the backdrop at 1/DOWN size with the blur, {@code node} scales it back up and
     * runs the shader over it. Both are recorded again only when the backdrop or the pane's place changes; otherwise
     * the host's redraws (a tile's focus, the ribbon) reuse the image Android kept for them. A pane is drawn by one
     * host only.
     */
    static final class Pane {
        final RenderNode blurred = new RenderNode("liquidGlassBackdrop");
        final RenderNode node = new RenderNode("liquidGlass");
        final RuntimeShader shader = new RuntimeShader(SHADER);
        final float bevel, refraction, blur, rim, frost;
        /** What the current effect was made for; a change makes a new one (an effect keeps the uniforms it had). */
        float madeW = -1, madeH = -1, madeRadius = -1;
        int madeTint;
        /** The backdrop generation and the place (left, top, width, height) the nodes were recorded for. */
        int recordedGeneration = -1;
        final float[] recordedAt = new float[4];

        /** All in px, except frost (0 to 1). */
        Pane(float bevel, float refraction, float blur, float rim, float frost) {
            this.bevel = bevel;
            this.refraction = refraction;
            this.blur = blur;
            this.rim = rim;
            this.frost = frost;
            blurred.setRenderEffect(RenderEffect.createBlurEffect(blur / DOWN, blur / DOWN, Shader.TileMode.CLAMP));
        }
    }

    private final ViewGroup root;
    private final View homeContent;
    private final List<View> hosts = new ArrayList<>();
    private final float density;
    /** The backdrop's alpha, visibility and position as last seen, so a fade or a move redraws the panes. */
    private float[] seen = new float[0];
    /** Goes up each time the backdrop changes, so each pane knows to copy it again. */
    private int generation;

    LiquidGlass(ViewGroup root, View homeContent) {
        this.root = root;
        this.homeContent = homeContent;
        density = root.getResources().getDisplayMetrics().density;
        // The panes copy the backdrop when their host draws, but the backdrop changes on its own (a new wallpaper,
        // the artwork's cross-fade, the now-playing fade): redraw the hosts in the frame where it does.
        root.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (backdropChanged()) {
                    generation++;
                    for (View h : hosts) h.invalidate();
                }
                return true;
            }
        });
    }

    /** A pane for the dock band: a wide bevel and a strong bend, as the large pane Apple puts behind its dock. */
    Pane dockPane() {
        return new Pane(20 * density, 16 * density, 14 * density, 1.6f * density, 0.05f);
    }

    /** A pane for a pill or round button. */
    Pane pillPane() {
        return new Pane(14 * density, 8 * density, 10 * density, 1.3f * density, 0.07f);
    }

    /** Redraws {@code host} whenever the backdrop changes. */
    void addHost(View host) {
        if (!hosts.contains(host)) hosts.add(host);
    }

    /** Gives a pill (pill_bg) the glass when it is not focused; focused and activated keep pill_bg's own look. */
    void pill(View pill) {
        if (pill == null || pill.getBackground() instanceof GlassPillDrawable) return;
        pill.setBackground(new GlassPillDrawable(this, pill.getBackground()));
        addHost(pill);
    }

    private boolean backdropChanged() {
        int count = Math.max(0, root.indexOfChild(homeContent));
        boolean changed = seen.length != count * 4;
        if (changed) seen = new float[count * 4];
        for (int i = 0; i < count; i++) {
            View v = root.getChildAt(i);
            boolean shown = v.getVisibility() == View.VISIBLE && v.getAlpha() > 0f;
            float vis = shown ? 1f : 0f;
            // A hidden view counts only when it appears: its alpha can still animate (the hidden dock title follows
            // focus) and its dirty flag never clears (heroArt is never drawn), and neither shows in the glass.
            if (seen[i * 4] != vis) changed = true;
            if (shown && (v.isDirty() || seen[i * 4 + 1] != v.getAlpha()
                    || seen[i * 4 + 2] != v.getX() || seen[i * 4 + 3] != v.getY())) changed = true;
            seen[i * 4] = vis;
            seen[i * 4 + 1] = v.getAlpha();
            seen[i * 4 + 2] = v.getX();
            seen[i * 4 + 3] = v.getY();
        }
        return changed;
    }

    /**
     * Draws the pane at {@code rect} (in {@code host}'s coordinates) on {@code canvas}, with corners of
     * {@code radius} px and the premultiplied-to-be ARGB {@code tint} over it. False when it can't (a software
     * canvas), so the caller draws its plain look.
     */
    boolean draw(Canvas canvas, Pane pane, View host, RectF rect, float radius, int tint) {
        if (!canvas.isHardwareAccelerated() || rect.isEmpty()) return false;
        float[] at = {0f, 0f};
        if (!offsetInRoot(host, at)) return false;
        float margin = pane.refraction + pane.blur * 2f;
        float w = rect.width(), h = rect.height();
        int nodeW = (int) Math.ceil(w + 2 * margin), nodeH = (int) Math.ceil(h + 2 * margin);
        float left = at[0] + rect.left, top = at[1] + rect.top;
        float[] was = pane.recordedAt;
        // Android drops a node's drawing once a frame goes by without it (a focused pill, a hidden player, Home in the
        // background), so a pane is copied again whenever its nodes have lost theirs, not only when it changed.
        if (pane.recordedGeneration != generation || was[0] != left || was[1] != top || was[2] != w || was[3] != h
                || !pane.node.hasDisplayList() || !pane.blurred.hasDisplayList()) {
            record(pane, left - margin, top - margin, nodeW, nodeH);
            pane.recordedGeneration = generation;
            was[0] = left;
            was[1] = top;
            was[2] = w;
            was[3] = h;
        }
        shape(pane, margin, w, h, radius, tint);

        int save = canvas.save();
        canvas.translate(rect.left - margin, rect.top - margin);
        canvas.drawRenderNode(pane.node);
        canvas.restoreToCount(save);
        return true;
    }

    /**
     * Gives the pane's node the shader for a {@code w} x {@code h} pane {@code margin} px inside it, when any of that
     * changed since the last time. Also used by ScreenGlass, whose backdrop is a screenshot instead of Home's views.
     */
    static void shape(Pane pane, float margin, float w, float h, float radius, int tint) {
        RenderNode node = pane.node;
        if (w != pane.madeW || h != pane.madeH || radius != pane.madeRadius || tint != pane.madeTint) {
            RuntimeShader s = pane.shader;
            s.setFloatUniform("origin", margin, margin);
            s.setFloatUniform("size", w, h);
            s.setFloatUniform("radius", Math.min(radius, Math.min(w, h) / 2f));
            s.setFloatUniform("bevel", Math.max(1f, Math.min(pane.bevel, Math.min(w, h) / 2f)));
            s.setFloatUniform("refraction", pane.refraction);
            s.setFloatUniform("rim", pane.rim);
            s.setFloatUniform("frost", pane.frost);
            float a = (tint >>> 24) / 255f;
            s.setFloatUniform("tint", ((tint >> 16) & 0xFF) / 255f * a, ((tint >> 8) & 0xFF) / 255f * a,
                    (tint & 0xFF) / 255f * a, a);
            node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(s, "content"));
            pane.madeW = w;
            pane.madeH = h;
            pane.madeRadius = radius;
            pane.madeTint = tint;
        }
    }

    /** Copies the backdrop under root's area (x, y, w, h) into the pane, small, and the pane's node over it. */
    private void record(Pane pane, float x, float y, int w, int h) {
        int smallW = (w + DOWN - 1) / DOWN, smallH = (h + DOWN - 1) / DOWN;
        pane.blurred.setPosition(0, 0, smallW, smallH);
        RecordingCanvas rc = pane.blurred.beginRecording(smallW, smallH);
        try {
            rc.scale(1f / DOWN, 1f / DOWN);
            rc.translate(-x, -y);
            int count = root.indexOfChild(homeContent);
            for (int i = 0; i < count; i++) {
                View v = root.getChildAt(i);
                float alpha = v.getAlpha();
                if (v.getVisibility() != View.VISIBLE || alpha <= 0f) continue;
                int save = rc.save();
                rc.translate(v.getX(), v.getY());
                if (alpha < 1f) rc.saveLayerAlpha(0, 0, v.getWidth(), v.getHeight(), Math.round(alpha * 255));
                v.draw(rc);
                rc.restoreToCount(save);
            }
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
     * {@code view}'s top left in root's coordinates, with its parents' translations and scrolling; false when not
     * under root. The view's own translation is left out: a focused pill rises as it grows, and following that would
     * blur the pane again on every frame of the animation for a shift nobody can see through the frost.
     */
    private boolean offsetInRoot(View view, float[] out) {
        float x = view.getLeft() - view.getX(), y = view.getTop() - view.getY();
        View v = view;
        while (v != root) {
            x += v.getX();
            y += v.getY();
            ViewParent parent = v.getParent();
            if (!(parent instanceof View)) return false;
            v = (View) parent;
            x -= v.getScrollX();
            y -= v.getScrollY();
        }
        out[0] = x;
        out[1] = y;
        return true;
    }
}
