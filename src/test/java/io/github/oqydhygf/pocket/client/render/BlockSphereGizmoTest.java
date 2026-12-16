package io.github.oqydhygf.pocket.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class BlockSphereGizmoTest {
    private record Edge(int x, int y, int z, int axis) {}

    @Test
    void outlineReachesTheFarSideOfTheLastBlockInRange() {
        for (int radius : new int[] {1, 8, 16}) {
            var mesh = BlockSphereGizmo.mesh(radius);
            int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
            for (int[] line : mesh.lines())
                for (int value : line) {
                    min = Math.min(min, value);
                    max = Math.max(max, value);
                }
            // Block `radius` away spans `radius` to `radius + 1` from the center block's corner.
            assertEquals(-radius, min);
            assertEquals(radius + 1, max);
        }
    }

    @Test
    void linesFollowEveryFoldOfTheBlocksAndNothingElse() {
        for (int radius : new int[] {1, 2, 8}) {
            Set<Edge> drawn = new HashSet<>();
            int length = 0;
            for (int[] line : BlockSphereGizmo.mesh(radius).lines()) {
                int axis = line[0] != line[3] ? 0 : line[1] != line[4] ? 1 : 2;
                int from = line[axis], to = line[axis + 3];
                assertTrue(to > from, "Lines run up their axis");
                length += to - from;
                for (int step = from; step < to; step++) {
                    int[] corner = {line[0], line[1], line[2]};
                    corner[axis] = step;
                    drawn.add(new Edge(corner[0], corner[1], corner[2], axis));
                }
            }
            assertEquals(drawn.size(), length, "Lines never overlap");
            Set<Edge> folds = new HashSet<>();
            for (int axis = 0; axis < 3; axis++)
                for (int x = -radius - 1; x <= radius + 1; x++)
                    for (int y = -radius - 1; y <= radius + 1; y++)
                        for (int z = -radius - 1; z <= radius + 1; z++)
                            if (folds(x, y, z, axis, radius)) folds.add(new Edge(x, y, z, axis));
            assertEquals(folds, drawn);
        }
    }

    @Test
    void facesCoverEverySideOfABlockInRangeThatFacesOneOutside() {
        for (int radius : new int[] {1, 8}) {
            int exposed = 0;
            int[][] sides = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
            for (int x = -radius; x <= radius; x++)
                for (int y = -radius; y <= radius; y++)
                    for (int z = -radius; z <= radius; z++)
                        if (BlockSphereGizmo.inRange(x, y, z, radius))
                            for (int[] side : sides)
                                if (!BlockSphereGizmo.inRange(
                                        x + side[0], y + side[1], z + side[2], radius)) exposed++;
            int area = 0;
            for (int[][] quad : BlockSphereGizmo.mesh(radius).faces()) {
                int[] a = quad[0], c = quad[2];
                int width = 1;
                for (int axis = 0; axis < 3; axis++)
                    width *= Math.max(1, Math.abs(c[axis] - a[axis]));
                area += width;
            }
            assertEquals(exposed, area);
        }
    }

    @Test
    void outlineSitsAroundItsCenterBlockAndFades() {
        BlockSphereGizmo.clearGeometryCache();
        BlockPos center = new BlockPos(10, -5, 3);
        double[] bounds = {Double.MAX_VALUE, -Double.MAX_VALUE};
        int[] alpha = {-1};
        int[] quads = {0};
        new BlockSphereGizmo(center, 8, 0xFFFFAA52, 2, 0x40FFAA52)
                .emit(
                        new GizmoPrimitives() {
                            @Override
                            public void addLine(Vec3 from, Vec3 to, int color, float width) {
                                for (Vec3 end : List.of(from, to)) {
                                    bounds[0] = Math.min(bounds[0], end.x);
                                    bounds[1] = Math.max(bounds[1], end.x);
                                }
                                alpha[0] = color >>> 24;
                                assertEquals(2, width);
                            }

                            @Override
                            public void addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int color) {
                                assertEquals(0x20, color >>> 24);
                                quads[0]++;
                            }

                            @Override
                            public void addPoint(Vec3 position, int color, float size) {
                                fail("Unexpected point");
                            }

                            @Override
                            public void addTriangleFan(Vec3[] vertices, int color) {
                                fail("Unexpected fan");
                            }

                            @Override
                            public void addText(Vec3 position, String text, TextGizmo.Style style) {
                                fail("Unexpected label");
                            }
                        },
                        0.5F);
        assertEquals(center.getX() - 8, bounds[0]);
        assertEquals(center.getX() + 9, bounds[1]);
        assertTrue(alpha[0] >= 126 && alpha[0] <= 128);
        assertTrue(quads[0] > 0);
    }

    /** One or three of the four blocks around an edge in range, or two diagonal ones. */
    private static boolean folds(int x, int y, int z, int axis, int radius) {
        int count = 0;
        boolean[] in = new boolean[4];
        for (int i = 0; i < 4; i++) {
            int[] block = {x, y, z};
            int b = (axis + 1) % 3, c = (axis + 2) % 3;
            block[b] -= i & 1;
            block[c] -= i >> 1;
            in[i] = BlockSphereGizmo.inRange(block[0], block[1], block[2], radius);
            if (in[i]) count++;
        }
        return count == 1 || count == 3 || count == 2 && in[0] == in[3];
    }
}
