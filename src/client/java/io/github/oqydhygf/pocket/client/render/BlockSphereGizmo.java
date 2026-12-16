package io.github.oqydhygf.pocket.client.render;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;

/**
 * The blocks within {@code radius} of a center block, measured from block to block as vanilla's
 * vibration listeners measure: a block is in range when the squared distance between its position
 * and the center's is at most the radius squared. The outline follows the edges where the surface
 * of those blocks turns; a nonzero {@code fill} also shades its faces.
 */
public record BlockSphereGizmo(
        BlockPos center, int radius, int color, float lineThickness, int fill) implements Gizmo {
    /** Lines and quads by their corners, relative to the center block's lowest corner. */
    record Mesh(List<int[]> lines, List<int[][]> faces) {}

    private static final Map<Integer, Mesh> UNIT_MESHES = new ConcurrentHashMap<>();

    private record WorldKey(BlockPos center, int radius, boolean faces) {}

    static final int MAX_CACHED_SPHERES = 256;
    static final int MAX_CACHED_VERTICES = 262_144;
    private static final Map<WorldKey, Geometry> WORLD_MESHES =
            new LinkedHashMap<>(32, 0.75F, true);
    private static int cachedVertices;

    private static final class Geometry {
        final Vec3[] lines;
        final Vec3[] faces;
        private int color;
        private float width;
        private int fill;
        private PreparedGizmo prepared;

        Geometry(WorldKey key) {
            Mesh mesh = UNIT_MESHES.computeIfAbsent(key.radius(), BlockSphereGizmo::mesh);
            BlockPos origin = key.center();
            lines = new Vec3[mesh.lines().size() * 2];
            for (int i = 0; i < mesh.lines().size(); i++) {
                int[] line = mesh.lines().get(i);
                lines[i * 2] = corner(origin, line[0], line[1], line[2]);
                lines[i * 2 + 1] = corner(origin, line[3], line[4], line[5]);
            }
            List<int[][]> quads = key.faces() ? mesh.faces() : List.of();
            faces = new Vec3[quads.size() * 4];
            for (int i = 0; i < quads.size(); i++)
                for (int j = 0; j < 4; j++) {
                    int[] corner = quads.get(i)[j];
                    faces[i * 4 + j] = corner(origin, corner[0], corner[1], corner[2]);
                }
        }

        int vertices() {
            return lines.length + faces.length;
        }

        synchronized PreparedGizmo prepare(int color, float width, int fill) {
            if (prepared != null && this.color == color && this.width == width && this.fill == fill)
                return prepared;
            this.color = color;
            this.width = width;
            this.fill = fill;
            return prepared =
                    new PreparedGizmo(
                            List.of(
                                    (primitives, alpha) -> {
                                        if (fill != 0) {
                                            int shade = ARGB.multiplyAlpha(fill, alpha);
                                            for (int i = 0; i < faces.length; i += 4)
                                                primitives.addQuad(
                                                        faces[i],
                                                        faces[i + 1],
                                                        faces[i + 2],
                                                        faces[i + 3],
                                                        shade);
                                        }
                                        int tint = ARGB.multiplyAlpha(color, alpha);
                                        for (int i = 0; i < lines.length; i += 2)
                                            primitives.addLine(lines[i], lines[i + 1], tint, width);
                                    }));
        }
    }

    private static Vec3 corner(BlockPos origin, int x, int y, int z) {
        return new Vec3(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
    }

    static synchronized void clearGeometryCache() {
        WORLD_MESHES.clear();
        cachedVertices = 0;
    }

    private static synchronized Geometry geometry(WorldKey key) {
        Geometry geometry = WORLD_MESHES.get(key);
        if (geometry != null) return geometry;
        geometry = new Geometry(key);
        WORLD_MESHES.put(key, geometry);
        cachedVertices += geometry.vertices();
        // Access order puts the new outline last, so eviction never removes the one returned.
        var eldest = WORLD_MESHES.values().iterator();
        while (WORLD_MESHES.size() > 1
                && (WORLD_MESHES.size() > MAX_CACHED_SPHERES
                        || cachedVertices > MAX_CACHED_VERTICES)) {
            cachedVertices -= eldest.next().vertices();
            eldest.remove();
        }
        return geometry;
    }

    @Override
    public void emit(GizmoPrimitives primitives, float alphaMultiplier) {
        geometry(new WorldKey(center.immutable(), radius, fill != 0))
                .prepare(color, lineThickness, fill)
                .emit(primitives, alphaMultiplier);
    }

    /** Whether the block at this offset from the center is in range. */
    static boolean inRange(int x, int y, int z, int radius) {
        return (long) x * x + (long) y * y + (long) z * z <= (long) radius * radius;
    }

    /**
     * The outline and faces for one radius. Block {@code (x, y, z)} spans the corners {@code (x, y,
     * z)} to {@code (x + 1, y + 1, z + 1)}. A grid edge is drawn where the four blocks around it
     * are not split into two flat halves: one or three in range is a fold, two diagonal ones a
     * pinch. Drawn edges in a row along their axis become one line, and so do faces in a row.
     */
    static Mesh mesh(int radius) {
        List<int[]> lines = new ArrayList<>();
        for (int axis = 0; axis < 3; axis++) {
            int b = (axis + 1) % 3, c = (axis + 2) % 3;
            for (int pb = -radius; pb <= radius + 1; pb++)
                for (int pc = -radius; pc <= radius + 1; pc++) {
                    int start = Integer.MIN_VALUE;
                    for (int pa = -radius - 1; pa <= radius + 1; pa++) {
                        boolean drawn = pa <= radius && folds(axis, b, c, pa, pb, pc, radius);
                        if (drawn && start == Integer.MIN_VALUE) start = pa;
                        if (!drawn && start != Integer.MIN_VALUE) {
                            int[] from = new int[3], to = new int[3];
                            from[axis] = start;
                            to[axis] = pa;
                            from[b] = to[b] = pb;
                            from[c] = to[c] = pc;
                            lines.add(new int[] {from[0], from[1], from[2], to[0], to[1], to[2]});
                            start = Integer.MIN_VALUE;
                        }
                    }
                }
        }
        List<int[][]> faces = new ArrayList<>();
        // A face lies on the side of an in-range block that faces one out of range. Faces with
        // the same direction in a row along the next axis become one quad.
        for (int axis = 0; axis < 3; axis++) {
            int b = (axis + 1) % 3, c = (axis + 2) % 3;
            for (int side = -1; side <= 1; side += 2)
                for (int pa = -radius; pa <= radius; pa++)
                    for (int pc = -radius; pc <= radius; pc++) {
                        int start = Integer.MIN_VALUE;
                        for (int pb = -radius; pb <= radius + 1; pb++) {
                            boolean face =
                                    pb <= radius
                                            && inRange(axis, b, c, pa, pb, pc, radius)
                                            && !inRange(axis, b, c, pa + side, pb, pc, radius);
                            if (face && start == Integer.MIN_VALUE) start = pb;
                            if (!face && start != Integer.MIN_VALUE) {
                                int plane = side > 0 ? pa + 1 : pa;
                                faces.add(
                                        new int[][] {
                                            point(axis, b, c, plane, start, pc),
                                            point(axis, b, c, plane, pb, pc),
                                            point(axis, b, c, plane, pb, pc + 1),
                                            point(axis, b, c, plane, start, pc + 1)
                                        });
                                start = Integer.MIN_VALUE;
                            }
                        }
                    }
        }
        return new Mesh(List.copyOf(lines), List.copyOf(faces));
    }

    /** Whether the grid edge from corner {@code (pa, pb, pc)} along {@code axis} is drawn. */
    private static boolean folds(int axis, int b, int c, int pa, int pb, int pc, int radius) {
        boolean low = inRange(axis, b, c, pa, pb - 1, pc - 1, radius);
        boolean high = inRange(axis, b, c, pa, pb, pc, radius);
        boolean lowB = inRange(axis, b, c, pa, pb, pc - 1, radius);
        boolean lowC = inRange(axis, b, c, pa, pb - 1, pc, radius);
        int count = (low ? 1 : 0) + (high ? 1 : 0) + (lowB ? 1 : 0) + (lowC ? 1 : 0);
        return count == 1 || count == 3 || count == 2 && low == high;
    }

    private static boolean inRange(int axis, int b, int c, int pa, int pb, int pc, int radius) {
        int[] p = point(axis, b, c, pa, pb, pc);
        return inRange(p[0], p[1], p[2], radius);
    }

    private static int[] point(int axis, int b, int c, int pa, int pb, int pc) {
        int[] p = new int[3];
        p[axis] = pa;
        p[b] = pb;
        p[c] = pc;
        return p;
    }
}
