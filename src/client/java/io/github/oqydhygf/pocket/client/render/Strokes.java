package io.github.oqydhygf.pocket.client.render;

import net.minecraft.gizmos.GizmoStyle;

/**
 * Vanilla expands each line into a screen-space quad of exactly its width in framebuffer pixels,
 * with no anti-aliasing. A fractional width such as 1.5 covers one pixel in some columns and two in
 * others, so edges step in thickness and look smeared. Whole-pixel widths stay uniform.
 */
public final class Strokes {
    private Strokes() {}

    /** Rounds a configured line width or point size to whole pixels, at least one. */
    public static float width(double configured) {
        return Math.max(1, Math.round((float) configured));
    }

    /** A fill color that draws nothing becomes 0, which vanilla treats as "no fill". */
    public static int fill(int color) {
        return color >>> 24 != 0 ? color : 0;
    }

    /** A fill color that draws nothing becomes 0, which vanilla treats as "no fill". */
    public static int fill(boolean enabled, int color) {
        return enabled ? fill(color) : 0;
    }

    /** Outline of a configured width, plus faces when {@code fill} is nonzero. */
    public static GizmoStyle box(int stroke, double width, int fill) {
        return style(stroke, width(width), fill);
    }

    /** Outline of an already snapped width, plus faces when {@code fill} is nonzero. */
    public static GizmoStyle style(int stroke, float pixels, int fill) {
        return fill == 0
                ? GizmoStyle.stroke(stroke, pixels)
                : GizmoStyle.strokeAndFill(stroke, pixels, fill);
    }
}
