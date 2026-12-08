package io.github.oqydhygf.pocket.client.render;

import java.util.LinkedHashSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Keeps every cell boundary, drawing shared edges once without merging adjacent cells. */
final class InternalHitboxGizmo implements Gizmo {
    record Edge(Vec3 from, Vec3 to) {}

    final List<AABB> boxes;
    final BlockPos position;
    final List<Edge> edges;
    final int color;
    final float width;

    InternalHitboxGizmo(List<AABB> boxes, BlockPos position, int color, float width) {
        this.boxes = List.copyOf(boxes);
        this.position = position.immutable();
        this.color = color;
        this.width = width;
        var unique = new LinkedHashSet<Edge>();
        for (AABB box : boxes) {
            double[] min = {
                box.minX + position.getX(), box.minY + position.getY(), box.minZ + position.getZ()
            };
            double[] max = {
                box.maxX + position.getX(), box.maxY + position.getY(), box.maxZ + position.getZ()
            };
            for (int axis = 0; axis < 3; axis++) {
                int u = (axis + 1) % 3, v = (axis + 2) % 3;
                for (int i = 0; i < 4; i++) {
                    double[] from = min.clone(), to = min.clone();
                    from[u] = to[u] = (i & 1) == 0 ? min[u] : max[u];
                    from[v] = to[v] = (i & 2) == 0 ? min[v] : max[v];
                    to[axis] = max[axis];
                    unique.add(
                            new Edge(
                                    new Vec3(from[0], from[1], from[2]),
                                    new Vec3(to[0], to[1], to[2])));
                }
            }
        }
        edges = List.copyOf(unique);
    }

    @Override
    public void emit(GizmoPrimitives primitives, float alphaMultiplier) {
        int faded = ARGB.multiplyAlpha(color, alphaMultiplier);
        for (Edge edge : edges) primitives.addLine(edge.from(), edge.to(), faded, width);
    }
}
