package io.github.oqydhygf.pocket.client.map;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * The see-through quads of a chunk mesh (water, stained glass, ice...) and the order that draws
 * them back to front from wherever the camera is.
 *
 * <p>They blend without writing depth, so each must draw after everything behind it. Every quad
 * lies within the block cell that made it. Along a line of sight the cells crossed only get farther
 * from the camera's cell on every axis, so a quad can only hide quads whose cells are strictly
 * farther from the camera's cell counted in blocks along the axes: drawing the farthest cells first
 * is back to front from any side and any angle. Within a cell, quads nearer the camera draw later.
 *
 * <p>Beyond the quads' bounds on an axis, moving the camera on changes every cell's distance alike,
 * so the order only depends on the camera's cell clamped to one block past the bounds ({@link
 * #viewKey}). It changes as the camera moves block by block across the chunk's rows, columns and
 * layers, never while it looks on from outside them.
 */
public final class TranslucentQuads {
    /** A view key no camera has. */
    public static final long NO_VIEW = Long.MIN_VALUE;

    // Bits of a sort key: the cell's distance, then the quad's offset within its cell, then the
    // quad. The quad count stays under MAX_QUADS = 2^18.
    private static final int QUAD_BITS = 18;
    private static final int WITHIN_BITS = 13;
    private static final float WITHIN_SCALE = 1024.0f;
    private static final float WITHIN_BIAS = 4.0f;

    private final int count;
    // Cell of each quad: (y << 8) | (z << 4) | x, chunk-local x and z, world y.
    private final int[] cells;
    // Center of each quad: x, y, z.
    private final float[] centers;
    private final int minX, minY, minZ, maxX, maxY, maxZ;

    private TranslucentQuads(int count, int[] cells, float[] centers) {
        this.count = count;
        this.cells = cells;
        this.centers = centers;
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        for (int i = 0; i < count; i++) {
            int cell = cells[i];
            x0 = Math.min(x0, cellX(cell));
            x1 = Math.max(x1, cellX(cell));
            y0 = Math.min(y0, cellY(cell));
            y1 = Math.max(y1, cellY(cell));
            z0 = Math.min(z0, cellZ(cell));
            z1 = Math.max(z1, cellZ(cell));
        }
        minX = x0;
        minY = y0;
        minZ = z0;
        maxX = x1;
        maxY = y1;
        maxZ = z1;
    }

    /**
     * Packs a block cell, chunk-local {@code x} and {@code z} in {@code [0, 16)}, world {@code y}.
     */
    static int cell(int x, int y, int z) {
        return (y << 8) | (z << 4) | x;
    }

    private static int cellX(int cell) {
        return cell & 15;
    }

    private static int cellY(int cell) {
        return cell >> 8;
    }

    private static int cellZ(int cell) {
        return (cell >> 4) & 15;
    }

    /**
     * The see-through quads of a batch: {@code count} quads of {@code POSITION_TEX_COLOR} vertices
     * in native byte order, made by the block cells in {@code cells} (see {@link #cell}). Returns
     * {@code null} when any order draws them alike: fewer than two, or all in one plane (a lake's
     * surface), where none can be behind another.
     */
    static @Nullable TranslucentQuads of(byte[] vertices, int[] cells, int count) {
        if (count < 2) return null;
        ByteBuffer buf = ByteBuffer.wrap(vertices).order(ByteOrder.nativeOrder());
        float[] centers = new float[count * 3];
        float px = buf.getFloat(0), py = buf.getFloat(4), pz = buf.getFloat(8);
        boolean flatX = true, flatY = true, flatZ = true;
        for (int q = 0; q < count; q++) {
            float sx = 0.0f, sy = 0.0f, sz = 0.0f;
            for (int v = 0; v < 4; v++) {
                int base = q * VoxelMeshBuilder.QUAD_BYTES + v * VoxelMeshBuilder.VERTEX_BYTES;
                float x = buf.getFloat(base);
                float y = buf.getFloat(base + 4);
                float z = buf.getFloat(base + 8);
                flatX &= x == px;
                flatY &= y == py;
                flatZ &= z == pz;
                sx += x;
                sy += y;
                sz += z;
            }
            centers[q * 3] = sx * 0.25f;
            centers[q * 3 + 1] = sy * 0.25f;
            centers[q * 3 + 2] = sz * 0.25f;
        }
        if (flatX || flatY || flatZ) return null;
        return new TranslucentQuads(count, Arrays.copyOf(cells, count), centers);
    }

    public int count() {
        return count;
    }

    /** Bytes held. */
    public int bytes() {
        return 64 + count * 16;
    }

    /**
     * What the order depends on for a camera at chunk-local {@code (x, z)} and world {@code y}: its
     * block cell, clamped to one block past the quads' bounds.
     */
    public long viewKey(double x, double y, double z) {
        int cx = clampCell(x, minX, maxX);
        int cy = clampCell(y, minY, maxY);
        int cz = clampCell(z, minZ, maxZ);
        return ((long) cy << 32) | ((long) (cz & 0xFFFF) << 16) | (cx & 0xFFFF);
    }

    private static int clampCell(double coordinate, int min, int max) {
        double cell = Math.floor(coordinate);
        return cell < min - 1 ? min - 1 : cell > max + 1 ? max + 1 : (int) cell;
    }

    /** The quads, by index in the batch, back to front as seen from the {@link #viewKey}. */
    public int[] backToFront(long viewKey) {
        int kx = (short) viewKey;
        int kz = (short) (viewKey >> 16);
        int ky = (int) (viewKey >> 32);
        float px = kx + 0.5f, py = ky + 0.5f, pz = kz + 0.5f;
        long[] keys = new long[count];
        for (int i = 0; i < count; i++) {
            int cell = cells[i];
            int ax = cellX(cell), ay = cellY(cell), az = cellZ(cell);
            long far = Math.abs(ax - kx) + Math.abs(ay - ky) + Math.abs(az - kz);
            // How much farther the quad is than its cell's middle (within ±1.5 for quads inside).
            float within =
                    Math.abs(centers[i * 3] - px)
                            + Math.abs(centers[i * 3 + 1] - py)
                            + Math.abs(centers[i * 3 + 2] - pz)
                            - Math.abs(ax + 0.5f - px)
                            - Math.abs(ay + 0.5f - py)
                            - Math.abs(az + 0.5f - pz);
            long offset =
                    Math.clamp(
                            (long) ((within + WITHIN_BIAS) * WITHIN_SCALE),
                            0L,
                            (1L << WITHIN_BITS) - 1);
            keys[i] = (far << (WITHIN_BITS + QUAD_BITS)) | (offset << QUAD_BITS) | i;
        }
        // Nearest first, so read from the end.
        Arrays.sort(keys);
        int[] order = new int[count];
        for (int i = 0; i < count; i++) {
            order[i] = (int) (keys[count - 1 - i] & ((1L << QUAD_BITS) - 1));
        }
        return order;
    }
}
