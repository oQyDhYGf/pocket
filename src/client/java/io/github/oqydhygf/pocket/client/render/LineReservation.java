package io.github.oqydhygf.pocket.client.render;

import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.util.ARGB;

/** Reserves storage only; it emits no geometry and never changes order or visibility. */
record LineReservation(int color, int lines) implements Gizmo {
    @Override
    public void emit(GizmoPrimitives primitives, float alphaMultiplier) {
        if (primitives instanceof PreparedGizmo.Sink sink)
            sink.pocket$reserveLines(ARGB.multiplyAlpha(color, alphaMultiplier), lines);
    }
}
