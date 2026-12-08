package io.github.oqydhygf.pocket.client.render;

import java.util.List;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Emit a frozen grid directly, without allocating a line and point command for every sample. */
record ExposureGizmo(
        Vec3 origin,
        List<ExplosionExposure.Sample> samples,
        int exposedColor,
        int blockedColor,
        float width,
        float size,
        @Nullable TextGizmo label)
        implements Gizmo {
    ExposureGizmo {
        samples = List.copyOf(samples);
    }

    @Override
    public void emit(GizmoPrimitives primitives, float alphaMultiplier) {
        int exposed = ARGB.multiplyAlpha(exposedColor, alphaMultiplier);
        int blocked = ARGB.multiplyAlpha(blockedColor, alphaMultiplier);
        for (var sample : samples) {
            int color = sample.exposed() ? exposed : blocked;
            primitives.addLine(origin, sample.position(), color, width);
            primitives.addPoint(sample.position(), color, size);
        }
        if (label != null) label.emit(primitives, alphaMultiplier);
    }
}
