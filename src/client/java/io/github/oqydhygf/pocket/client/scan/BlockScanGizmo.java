package io.github.oqydhygf.pocket.client.scan;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.BitSet;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;

/**
 * A section's cube edges, deduplicated and merged along each grid line. Segment bits: x[0..4],
 * y[5..9], z[10..14], length[15..19], axis[20..21]. Coordinates include the outer vertex at 16;
 * axis 0/1/2 means X/Y/Z.
 *
 * <p>Faces are the boundary between marked and unmarked cells, merged into rectangles per plane.
 * Face bits: plane[0..4], u[5..8], v[9..12], width-1[13..16], height-1[17..20], axis[21..22]. The
 * plane is perpendicular to the axis; (u, v) are (y, z) for X, (x, z) for Y and (x, y) for Z. Cells
 * outside the section count as unmarked, so faces between sections are always drawn.
 */
public record BlockScanGizmo(
        int x, int y, int z, int[] segments, int color, float width, int[] faces, int fill)
        implements Gizmo {
    private static final int[] NO_FACES = new int[0];

    public BlockScanGizmo(int x, int y, int z, int[] segments, int color) {
        this(x, y, z, segments, color, 1.5F, NO_FACES, 0);
    }

    public static int index(int x, int y, int z) {
        return x | z << 4 | y << 8;
    }

    public static int[] faces(BitSet blocks) {
        IntArrayList quads = new IntArrayList();
        boolean[][] mask = new boolean[16][16];
        for (int axis = 0; axis < 3; axis++)
            for (int plane = 0; plane <= 16; plane++) {
                boolean any = false;
                for (int u = 0; u < 16; u++)
                    for (int v = 0; v < 16; v++) {
                        mask[u][v] =
                                marked(blocks, axis, plane - 1, u, v)
                                        != marked(blocks, axis, plane, u, v);
                        any |= mask[u][v];
                    }
                if (!any) continue;
                for (int u = 0; u < 16; u++)
                    for (int v = 0; v < 16; v++) {
                        if (!mask[u][v]) continue;
                        int height = 1;
                        while (v + height < 16 && mask[u][v + height]) height++;
                        int width = 1;
                        rows:
                        while (u + width < 16) {
                            for (int k = 0; k < height; k++)
                                if (!mask[u + width][v + k]) break rows;
                            width++;
                        }
                        for (int i = 0; i < width; i++)
                            for (int k = 0; k < height; k++) mask[u + i][v + k] = false;
                        quads.add(
                                plane
                                        | u << 5
                                        | v << 9
                                        | (width - 1) << 13
                                        | (height - 1) << 17
                                        | axis << 21);
                    }
            }
        return quads.toIntArray();
    }

    private static boolean marked(BitSet blocks, int axis, int plane, int u, int v) {
        if (plane < 0 || plane > 15) return false;
        return switch (axis) {
            case 0 -> blocks.get(index(plane, u, v));
            case 1 -> blocks.get(index(u, plane, v));
            default -> blocks.get(index(u, v, plane));
        };
    }

    private static int vertex(int x, int y, int z) {
        return x + 17 * y + 289 * z;
    }

    public static int[] mesh(BitSet blocks) {
        BitSet[] edges = {new BitSet(4913), new BitSet(4913), new BitSet(4913)};
        for (int block = blocks.nextSetBit(0); block >= 0; block = blocks.nextSetBit(block + 1)) {
            int x = block & 15, y = block >> 8, z = block >> 4 & 15;
            for (int a = 0; a <= 1; a++)
                for (int b = 0; b <= 1; b++) {
                    edges[0].set(vertex(x, y + a, z + b));
                    edges[1].set(vertex(x + a, y, z + b));
                    edges[2].set(vertex(x + a, y + b, z));
                }
        }
        IntArrayList lines = new IntArrayList();
        for (int axis = 0; axis < 3; axis++)
            for (int u = 0; u <= 16; u++)
                for (int v = 0; v <= 16; v++) {
                    int i = 0;
                    while (i < 16) {
                        int x = axis == 0 ? i : u;
                        int y = axis == 1 ? i : axis == 0 ? u : v;
                        int z = axis == 2 ? i : v;
                        if (!edges[axis].get(vertex(x, y, z))) {
                            i++;
                            continue;
                        }
                        int start = i++;
                        while (i < 16
                                && edges[axis].get(
                                        vertex(
                                                axis == 0 ? i : u,
                                                axis == 1 ? i : axis == 0 ? u : v,
                                                axis == 2 ? i : v))) i++;
                        lines.add(x | y << 5 | z << 10 | (i - start) << 15 | axis << 20);
                    }
                }
        return lines.toIntArray();
    }

    @Override
    public void emit(GizmoPrimitives primitives, float alphaMultiplier) {
        if (fill != 0) {
            int shade = ARGB.multiplyAlpha(fill, alphaMultiplier);
            for (int face : faces) {
                int plane = face & 31, u = face >> 5 & 15, v = face >> 9 & 15;
                int du = (face >> 13 & 15) + 1, dv = (face >> 17 & 15) + 1, axis = face >> 21;
                primitives.addQuad(
                        corner(axis, plane, u, v),
                        corner(axis, plane, u + du, v),
                        corner(axis, plane, u + du, v + dv),
                        corner(axis, plane, u, v + dv),
                        shade);
            }
        }
        int tint = ARGB.multiplyAlpha(color, alphaMultiplier);
        for (int segment : segments) {
            Vec3 start =
                    new Vec3(x + (segment & 31), y + (segment >> 5 & 31), z + (segment >> 10 & 31));
            int length = segment >> 15 & 31, axis = segment >> 20;
            Vec3 end =
                    start.add(
                            axis == 0 ? length : 0, axis == 1 ? length : 0, axis == 2 ? length : 0);
            primitives.addLine(start, end, tint, width);
        }
    }

    private Vec3 corner(int axis, int plane, int u, int v) {
        return switch (axis) {
            case 0 -> new Vec3(x + plane, y + u, z + v);
            case 1 -> new Vec3(x + u, y + plane, z + v);
            default -> new Vec3(x + u, y + v, z + plane);
        };
    }
}
