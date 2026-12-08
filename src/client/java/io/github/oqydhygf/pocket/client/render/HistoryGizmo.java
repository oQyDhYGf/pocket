package io.github.oqydhygf.pocket.client.render;

import java.util.List;
import java.util.function.Consumer;
import net.minecraft.gizmos.CuboidGizmo;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Batches submission while emitting every outline, including repeated translucent boxes, in order.
 * A stationary entity records the same box every tick; its faces are drawn once per run of
 * identical boxes so they keep the configured opacity instead of stacking toward opaque.
 */
record HistoryGizmo(
        List<Box> boxes, Vec3 camera, double distanceSquared, int color, float width, int fill)
        implements Gizmo {
    HistoryGizmo(List<Box> boxes, Vec3 camera, double distanceSquared, int color, float width) {
        this(boxes, camera, distanceSquared, color, width, 0);
    }

    static final class Box {
        final AABB bounds;
        final Vec3 center;
        // Separate slots, so alternating filled and outline-only use never rebuilds geometry.
        private volatile Appearance appearance, outline;

        private record Appearance(int color, float width, int fill, PreparedGizmo gizmo) {}

        Box(AABB bounds) {
            this.bounds = bounds;
            center = bounds.getCenter();
        }

        PreparedGizmo prepare(int color, float width, int fill) {
            Appearance previous = fill == 0 ? outline : appearance;
            if (previous == null
                    || previous.color() != color
                    || previous.width() != width
                    || previous.fill() != fill) {
                previous =
                        new Appearance(
                                color,
                                width,
                                fill,
                                new PreparedGizmo(
                                        List.of(
                                                new CuboidGizmo(
                                                        bounds,
                                                        Strokes.style(color, width, fill),
                                                        false))));
                if (fill == 0) outline = previous;
                else appearance = previous;
            }
            return previous.gizmo();
        }
    }

    void forEachVisible(Consumer<PreparedGizmo> consumer) {
        Box previous = null;
        for (Box box : boxes)
            if (box.center.distanceToSqr(camera) <= distanceSquared) {
                // History reuses one Box for consecutive identical bounds.
                consumer.accept(box.prepare(color, width, box == previous ? 0 : fill));
                previous = box;
            }
    }

    @Override
    public void emit(GizmoPrimitives primitives, float alphaMultiplier) {
        forEachVisible(prepared -> prepared.emit(primitives, alphaMultiplier));
    }
}
