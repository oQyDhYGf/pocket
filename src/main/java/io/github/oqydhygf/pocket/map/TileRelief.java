package io.github.oqydhygf.pocket.map;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * The relief heights ({@link SurfaceData#reliefHeights}) of a whole tile and the ring of columns
 * around it, as two {@value #SIDE}-square grids: worked out once per column when a whole tile is
 * drawn, rather than once for each of the nine chunks whose windows a column falls in.
 *
 * <p>Each chunk's {@link SurfaceData#WINDOW}-square relief windows are then cut straight out of the
 * grids ({@link #windows}). The ring comes from the tiles around, from those in RAM: read on the
 * thread that owns them ({@link Border#of}) when the tile is drawn on another.
 */
public final class TileRelief {
    /** Side of the grids: a tile's columns plus one all around. */
    public static final int SIDE = MapTile.TILE_PIXELS + 2;

    private static final int PIXELS = MapTile.TILE_PIXELS;
    private static final int CHUNK = SurfaceData.CHUNK_SIDE;

    private final short[] surface = new short[SIDE * SIDE];
    private final short[] floor = new short[SIDE * SIDE];
    // Per grid row, a bit per chunk column: whether that row of the chunk's window holds a column
    // whose floor differs from its surface. Read off the finished grids (findFloorRows).
    private final int[] rowFloorDiffs = new int[SIDE];
    // Per chunk: whether it has any glassy surface.
    private final boolean[] chunkHasGlass = new boolean[MapTile.CHUNKS_PER_TILE];
    // One chunk's block and column words, read out of a tile in RAM.
    private final int[] chunkBlocks = new int[SurfaceData.COLUMNS];
    private final int[] chunkColumns = new int[SurfaceData.COLUMNS];

    /**
     * The ring of relief heights around a tile, from its neighbors: the row north of it, the row
     * south, the column west and the column east ({@value #SIDE} cells each, corners included).
     */
    public static final class Border {
        final short[] surface = new short[4 * SIDE];
        final short[] floor = new short[4 * SIDE];

        /** Nothing known around the tile. */
        static final Border NONE = new Border();

        private Border() {
            Arrays.fill(surface, SurfaceData.NO_HEIGHT);
            Arrays.fill(floor, SurfaceData.NO_HEIGHT);
        }

        /** Reads the ring around tile {@code (tx, tz)} from the tiles {@code around} it. */
        public static Border of(int tx, int tz, MapTile.@Nullable Tiles around) {
            Border border = new Border();
            if (around == null) return border;
            int[] starts = new int[SurfaceData.COLUMNS + 1];
            for (int side = 0; side < 4; side++) {
                // Along the side, then the corner before it and the one after it.
                int dx = side == 2 ? -1 : side == 3 ? 1 : 0;
                int dz = side == 0 ? -1 : side == 1 ? 1 : 0;
                int base = side * SIDE;
                MapTile edge = around.at(tx + dx, tz + dz);
                if (edge != null) {
                    for (int i = 0; i < PIXELS; i++) {
                        int x = dx == 0 ? i : dx < 0 ? PIXELS - 1 : 0;
                        int z = dz == 0 ? i : dz < 0 ? PIXELS - 1 : 0;
                        put(edge, x, z, border, base + 1 + i, starts, i % CHUNK == 0);
                    }
                }
                // Only north and south carry the four corner cells; fillBorder skips them on
                // east/west.
                if (side >= 2) continue;
                for (int end = 0; end < 2; end++) {
                    int cdx = dx == 0 ? (end == 0 ? -1 : 1) : dx;
                    int cdz = dz == 0 ? (end == 0 ? -1 : 1) : dz;
                    MapTile corner = around.at(tx + cdx, tz + cdz);
                    if (corner == null) continue;
                    put(
                            corner,
                            cdx < 0 ? PIXELS - 1 : 0,
                            cdz < 0 ? PIXELS - 1 : 0,
                            border,
                            base + (end == 0 ? 0 : SIDE - 1),
                            starts,
                            true);
                }
            }
            return border;
        }

        private static void put(
                MapTile tile, int x, int z, Border border, int at, int[] starts, boolean newChunk) {
            int local = ((z >> 4) << MapTile.TILE_SHIFT) | (x >> 4);
            int off = tile.chunkDataOffset(local);
            if (off < 0) return;
            int c = ((z & 15) << 4) | (x & 15);
            // Where each column's layers start, worked out once per chunk along the side.
            if (newChunk) {
                for (int i = 0; i < SurfaceData.COLUMNS; i++) {
                    starts[i + 1] = starts[i] + SurfaceData.layerCount(tile.columnWord(off + i));
                }
            }
            int relief =
                    SurfaceData.reliefHeights(
                            tile.heightsArray()[off + c],
                            tile.blockWord(off + c),
                            SurfaceData.layerCount(tile.columnWord(off + c)),
                            tile.layersOf(local),
                            starts[c]);
            border.surface[at] = SurfaceData.reliefSurface(relief);
            border.floor[at] = SurfaceData.reliefFloor(relief);
        }
    }

    /**
     * Fills the grids from a tile's present chunks ({@code positions}, as in a {@link
     * MapTile.Snapshot}, with their arrays) and the ring around it.
     */
    public void fill(
            short[] presentIndices,
            short[] heights,
            int[] blocks,
            int[] columns,
            int[][] layers,
            @Nullable Border border) {
        Arrays.fill(chunkHasGlass, false);
        if (presentIndices.length < MapTile.CHUNKS_PER_TILE) {
            Arrays.fill(surface, SurfaceData.NO_HEIGHT);
            Arrays.fill(floor, SurfaceData.NO_HEIGHT);
        }
        for (int p = 0; p < presentIndices.length; p++) {
            int off = p * SurfaceData.COLUMNS;
            fillChunk(presentIndices[p] & 0xFFFF, off, heights, off, blocks, columns, layers[p]);
        }
        fillBorder(border == null ? Border.NONE : border);
        findFloorRows();
    }

    /** Fills the grids from a snapshot and the ring around it. */
    public void fill(MapTile.Snapshot snap, @Nullable Border border) {
        fill(
                snap.presentIndices(),
                snap.heights(),
                snap.blocks(),
                snap.columns(),
                snap.layers(),
                border);
    }

    /** Fills the grids from a tile in RAM and those around it. */
    public void fill(MapTile tile, MapTile.@Nullable Tiles around) {
        Arrays.fill(chunkHasGlass, false);
        Arrays.fill(surface, SurfaceData.NO_HEIGHT);
        Arrays.fill(floor, SurfaceData.NO_HEIGHT);
        for (int local = 0; local < MapTile.CHUNKS_PER_TILE; local++) {
            int off = tile.chunkDataOffset(local);
            if (off < 0) continue;
            tile.chunkWords(local, chunkBlocks, chunkColumns);
            fillChunk(
                    local,
                    off,
                    tile.heightsArray(),
                    0,
                    chunkBlocks,
                    chunkColumns,
                    tile.layersOf(local));
        }
        fillBorder(Border.of(tile.tileX, tile.tileZ, around));
        findFloorRows();
    }

    private void fillChunk(
            int local,
            int hOff,
            short[] heights,
            int off,
            int[] blocks,
            int[] columns,
            int @Nullable [] layers) {
        int origin = chunkOrigin(local);
        boolean hasGlass = false;
        int at = 0;
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            int block = blocks[off + i];
            int count = layers == null ? 0 : SurfaceData.layerCount(columns[off + i]);
            int relief = SurfaceData.reliefHeights(heights[hOff + i], block, count, layers, at);
            at += count;
            int cell = origin + (i >>> 4) * SIDE + (i & 15);
            surface[cell] = SurfaceData.reliefSurface(relief);
            floor[cell] = SurfaceData.reliefFloor(relief);
            hasGlass |= SurfaceData.isGlassy(SurfaceData.blockState(block));
        }
        chunkHasGlass[local] = hasGlass;
    }

    private void fillBorder(Border border) {
        System.arraycopy(border.surface, 0, surface, 0, SIDE);
        System.arraycopy(border.floor, 0, floor, 0, SIDE);
        int south = (SIDE - 1) * SIDE;
        System.arraycopy(border.surface, SIDE, surface, south, SIDE);
        System.arraycopy(border.floor, SIDE, floor, south, SIDE);
        // The west and east columns' corners are the north and south rows' too.
        for (int i = 1; i < SIDE - 1; i++) {
            int west = i * SIDE;
            int east = west + SIDE - 1;
            surface[west] = border.surface[2 * SIDE + i];
            floor[west] = border.floor[2 * SIDE + i];
            surface[east] = border.surface[3 * SIDE + i];
            floor[east] = border.floor[3 * SIDE + i];
        }
    }

    /**
     * Notes, for each row of the finished grids, the chunk columns whose windows hold a column
     * there with a floor other than its surface: one pass, whichever chunk, neighbor or border the
     * column came from.
     */
    private void findFloorRows() {
        for (int row = 0; row < SIDE; row++) {
            int start = row * SIDE;
            int end = start + SIDE;
            int chunks = 0;
            int x = 0;
            while (x < SIDE) {
                int differs = Arrays.mismatch(surface, start + x, end, floor, start + x, end);
                if (differs < 0) break;
                x += differs;
                // Grid column x lies in the window of the chunk over it, and its first two
                // columns in that of the chunk to the west too.
                int cx = x >> 4;
                if (cx < MapTile.TILE_CHUNKS) chunks |= 1 << cx;
                if ((x & 15) < 2 && cx > 0) chunks |= 1 << (cx - 1);
                // The rest of this chunk's columns could only mark the same chunks again.
                x = (cx + 1) << 4;
            }
            rowFloorDiffs[row] = chunks;
        }
    }

    short[] surfaceGrid() {
        return surface;
    }

    short[] floorGrid() {
        return floor;
    }

    static int chunkOrigin(int local) {
        int x0 = (local & MapTile.TILE_MASK) << 4;
        int z0 = (local >>> MapTile.TILE_SHIFT) << 4;
        return (z0 + 1) * SIDE + x0 + 1;
    }

    /**
     * The rows (bits 0 to 15) of chunk {@code local} whose floor relief may differ from their
     * surface relief: those with a column in the three window rows around them whose floor is not
     * its surface.
     */
    int floorRowMask(int local) {
        int cx = local & MapTile.TILE_MASK;
        // The chunk's window starts one row above its own first row, at this row of the grids.
        int top = (local >>> MapTile.TILE_SHIFT) << 4;
        int mask = 0;
        for (int lz = 0; lz < CHUNK; lz++) {
            int around =
                    rowFloorDiffs[top + lz]
                            | rowFloorDiffs[top + lz + 1]
                            | rowFloorDiffs[top + lz + 2];
            mask |= ((around >>> cx) & 1) << lz;
        }
        return mask;
    }

    boolean hasGlass(int local) {
        return chunkHasGlass[local];
    }

    /** Copies chunk {@code local}'s relief windows ({@link SurfaceData#copyIntoWindows}). */
    public void windows(int local, short[] surfaceWindow, short[] floorWindow) {
        int x0 = (local & MapTile.TILE_MASK) << 4;
        int z0 = (local >>> MapTile.TILE_SHIFT) << 4;
        for (int wz = 0; wz < SurfaceData.WINDOW; wz++) {
            int from = (z0 + wz) * SIDE + x0;
            int to = wz * SurfaceData.WINDOW;
            System.arraycopy(surface, from, surfaceWindow, to, SurfaceData.WINDOW);
            System.arraycopy(floor, from, floorWindow, to, SurfaceData.WINDOW);
        }
    }
}
