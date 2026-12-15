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
    // Per chunk: bitmask of rows (0..15) whose 3-row neighborhood has floor != surface, whether
    // its 18×18 window may contain NO_HEIGHT, and whether the chunk has any glassy surface.
    private final int[] chunkFloorRows = new int[MapTile.CHUNKS_PER_TILE];
    private final boolean[] chunkHasHole = new boolean[MapTile.CHUNKS_PER_TILE];
    private final boolean[] chunkHasGlass = new boolean[MapTile.CHUNKS_PER_TILE];
    private final boolean[] chunkPresent = new boolean[MapTile.CHUNKS_PER_TILE];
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
        Arrays.fill(chunkFloorRows, 0);
        Arrays.fill(chunkHasHole, false);
        Arrays.fill(chunkHasGlass, false);
        boolean fullTile = presentIndices.length == MapTile.CHUNKS_PER_TILE;
        if (!fullTile) {
            Arrays.fill(surface, SurfaceData.NO_HEIGHT);
            Arrays.fill(floor, SurfaceData.NO_HEIGHT);
            Arrays.fill(chunkPresent, false);
        } else if (border == null) {
            clearBorder();
        }
        if (border == null) markBorderHoles();
        short @Nullable [] flags = null;
        for (int p = 0; p < presentIndices.length; p++) {
            int local = presentIndices[p] & 0xFFFF;
            if (!fullTile) chunkPresent[local] = true;
            int off = p * SurfaceData.COLUMNS;
            flags = fillChunk(local, off, heights, off, blocks, columns, layers[p], flags);
        }
        if (!fullTile) markAbsentChunkHoles();
        if (border != null) fillBorder(border);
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
        Arrays.fill(chunkFloorRows, 0);
        Arrays.fill(chunkHasHole, false);
        Arrays.fill(chunkHasGlass, false);
        Arrays.fill(chunkPresent, false);
        Arrays.fill(surface, SurfaceData.NO_HEIGHT);
        Arrays.fill(floor, SurfaceData.NO_HEIGHT);
        short @Nullable [] flags = null;
        for (int local = 0; local < MapTile.CHUNKS_PER_TILE; local++) {
            int off = tile.chunkDataOffset(local);
            if (off < 0) continue;
            chunkPresent[local] = true;
            tile.chunkWords(local, chunkBlocks, chunkColumns);
            flags =
                    fillChunk(
                            local,
                            off,
                            tile.heightsArray(),
                            0,
                            chunkBlocks,
                            chunkColumns,
                            tile.layersOf(local),
                            flags);
        }
        markAbsentChunkHoles();
        fillBorder(Border.of(tile.tileX, tile.tileZ, around));
    }

    private void markBorderHoles() {
        for (int i = 0; i < MapTile.TILE_CHUNKS; i++) {
            chunkHasHole[i] = true;
            chunkHasHole[(MapTile.TILE_MASK << MapTile.TILE_SHIFT) | i] = true;
            chunkHasHole[i << MapTile.TILE_SHIFT] = true;
            chunkHasHole[(i << MapTile.TILE_SHIFT) | MapTile.TILE_MASK] = true;
        }
    }

    private void markAbsentChunkHoles() {
        for (int local = 0; local < MapTile.CHUNKS_PER_TILE; local++) {
            if (chunkPresent[local]) continue;
            int lcx = local & MapTile.TILE_MASK;
            int lcz = local >>> MapTile.TILE_SHIFT;
            int z0 = Math.max(0, lcz - 1);
            int z1 = Math.min(MapTile.TILE_MASK, lcz + 1);
            int x0 = Math.max(0, lcx - 1);
            int x1 = Math.min(MapTile.TILE_MASK, lcx + 1);
            for (int z = z0; z <= z1; z++) {
                int row = z << MapTile.TILE_SHIFT;
                for (int x = x0; x <= x1; x++) chunkHasHole[row | x] = true;
            }
        }
    }

    private void clearBorder() {
        Arrays.fill(surface, 0, SIDE, SurfaceData.NO_HEIGHT);
        Arrays.fill(floor, 0, SIDE, SurfaceData.NO_HEIGHT);
        int south = (SIDE - 1) * SIDE;
        Arrays.fill(surface, south, south + SIDE, SurfaceData.NO_HEIGHT);
        Arrays.fill(floor, south, south + SIDE, SurfaceData.NO_HEIGHT);
        for (int i = 1; i < SIDE - 1; i++) {
            int west = i * SIDE;
            int east = west + SIDE - 1;
            surface[west] = SurfaceData.NO_HEIGHT;
            floor[west] = SurfaceData.NO_HEIGHT;
            surface[east] = SurfaceData.NO_HEIGHT;
            floor[east] = SurfaceData.NO_HEIGHT;
        }
    }

    private short @Nullable [] fillChunk(
            int local,
            int hOff,
            short[] heights,
            int off,
            int[] blocks,
            int[] columns,
            int @Nullable [] layers,
            short @Nullable [] flags) {
        int lcx = local & MapTile.TILE_MASK;
        int lcz = local >>> MapTile.TILE_SHIFT;
        int origin = ((lcz << 4) + 1) * SIDE + (lcx << 4) + 1;
        int flagsLen = flags == null ? 0 : flags.length;
        boolean hasGlass = false;
        boolean hasHole = false;
        int holeEdges = 0;
        if (layers == null || layers.length == 0) {
            // Fast path: no layers in this chunk, so surface == floor on every column.
            for (int lz = 0; lz < CHUNK; lz++) {
                int rowCell = origin + lz * SIDE;
                int rowIdx = lz << 4;
                for (int lx = 0; lx < CHUNK; lx++) {
                    int i = rowIdx | lx;
                    short h = heights[hOff + i];
                    if (h == SurfaceData.NO_HEIGHT) {
                        surface[rowCell + lx] = SurfaceData.NO_HEIGHT;
                        floor[rowCell + lx] = SurfaceData.NO_HEIGHT;
                        hasHole = true;
                        holeEdges |= edgeMask(lx, lz);
                        continue;
                    }
                    int state = SurfaceData.blockState(blocks[off + i]);
                    int f = 0;
                    if (state > 0) {
                        if (flags == null) {
                            flags = SurfaceData.stateFlagsArray();
                            flagsLen = flags.length;
                        }
                        if (state < flagsLen) f = flags[state];
                    }
                    if ((f & SurfaceData.FLAG_GLASSY) != 0) hasGlass = true;
                    short surf = (short) ((f & SurfaceData.FLAG_SHADES_AS_GROUND) != 0 ? h - 1 : h);
                    surface[rowCell + lx] = surf;
                    floor[rowCell + lx] = surf;
                    if (surf == SurfaceData.NO_HEIGHT) {
                        hasHole = true;
                        holeEdges |= edgeMask(lx, lz);
                    }
                }
            }
            if (hasGlass) chunkHasGlass[local] = true;
            if (hasHole) markChunkHole(local, lcx, lcz, holeEdges);
            return flags;
        }
        int at = 0;
        int selfRows = 0;
        int westRows = 0;
        int eastRows = 0;
        int diffVert = 0;
        for (int lz = 0; lz < CHUNK; lz++) {
            int rowCell = origin + lz * SIDE;
            int rowIdx = lz << 4;
            int rowBand = ((7 << lz) >>> 1) & 0xFFFF;
            for (int lx = 0; lx < CHUNK; lx++) {
                int i = rowIdx | lx;
                int count = SurfaceData.layerCount(columns[off + i]);
                int first = at;
                at += count;
                short h = heights[hOff + i];
                if (h == SurfaceData.NO_HEIGHT) {
                    surface[rowCell + lx] = SurfaceData.NO_HEIGHT;
                    floor[rowCell + lx] = SurfaceData.NO_HEIGHT;
                    hasHole = true;
                    holeEdges |= edgeMask(lx, lz);
                    continue;
                }
                int state = SurfaceData.blockState(blocks[off + i]);
                int f = 0;
                if (state > 0) {
                    if (flags == null) {
                        flags = SurfaceData.stateFlagsArray();
                        flagsLen = flags.length;
                    }
                    if (state < flagsLen) f = flags[state];
                }
                if ((f & SurfaceData.FLAG_GLASSY) != 0) hasGlass = true;
                short surf;
                short flr;
                if (count == 0) {
                    surf = flr = (short) ((f & SurfaceData.FLAG_SHADES_AS_GROUND) != 0 ? h - 1 : h);
                } else {
                    int deepest = first + count - 1;
                    int deepestLayer = layers[deepest];
                    if (flags == null && SurfaceData.layerState(deepestLayer) > 0) {
                        flags = SurfaceData.stateFlagsArray();
                        flagsLen = flags.length;
                    }
                    int groundY = groundHeight(h, deepestLayer, flags, flagsLen);
                    int ground;
                    if ((f & SurfaceData.FLAG_SHADES_AS_GROUND) != 0) {
                        int firstLayer = layers[first];
                        if (flags == null && SurfaceData.layerState(firstLayer) > 0) {
                            flags = SurfaceData.stateFlagsArray();
                            flagsLen = flags.length;
                        }
                        ground = groundHeight(h, firstLayer, flags, flagsLen);
                    } else if ((f & SurfaceData.FLAG_GLASSY) != 0) {
                        int seen = first;
                        while (seen < deepest) {
                            int ls = SurfaceData.layerState(layers[seen]);
                            if (ls <= 0
                                    || flags == null
                                    || ls >= flagsLen
                                    || (flags[ls] & SurfaceData.FLAG_GLASSY) == 0) {
                                break;
                            }
                            seen++;
                        }
                        int seenLayer = layers[seen];
                        if (flags == null && SurfaceData.layerState(seenLayer) > 0) {
                            flags = SurfaceData.stateFlagsArray();
                            flagsLen = flags.length;
                        }
                        ground = groundHeight(h, seenLayer, flags, flagsLen);
                    } else {
                        ground = h;
                    }
                    surf = (short) ground;
                    flr = (short) (groundY == SurfaceData.NO_HEIGHT ? ground : groundY);
                }
                surface[rowCell + lx] = surf;
                floor[rowCell + lx] = flr;
                if (surf == SurfaceData.NO_HEIGHT || flr == SurfaceData.NO_HEIGHT) {
                    hasHole = true;
                    holeEdges |= edgeMask(lx, lz);
                }
                if (surf != flr) {
                    selfRows |= rowBand;
                    if (lx == 0) {
                        westRows |= rowBand;
                        if (lz == 0) diffVert |= 4;
                        else if (lz == 15) diffVert |= 8;
                    } else if (lx == 15) {
                        eastRows |= rowBand;
                        if (lz == 0) diffVert |= 16;
                        else if (lz == 15) diffVert |= 32;
                    }
                    if (lz == 0) diffVert |= 1;
                    else if (lz == 15) diffVert |= 2;
                }
            }
        }
        if (hasGlass) chunkHasGlass[local] = true;
        if (hasHole) markChunkHole(local, lcx, lcz, holeEdges);
        if (selfRows != 0) {
            chunkFloorRows[local] |= selfRows;
            if (westRows != 0 && lcx > 0) markFloorRows(lcx - 1, lcz, westRows);
            if (eastRows != 0 && lcx < MapTile.TILE_MASK) markFloorRows(lcx + 1, lcz, eastRows);
            if (diffVert != 0) {
                if ((diffVert & 1) != 0 && lcz > 0) markFloorRows(lcx, lcz - 1, 0x8000);
                if ((diffVert & 2) != 0 && lcz < MapTile.TILE_MASK) {
                    markFloorRows(lcx, lcz + 1, 0x0001);
                }
                if ((diffVert & 4) != 0 && lcx > 0 && lcz > 0) {
                    markFloorRows(lcx - 1, lcz - 1, 0x8000);
                }
                if ((diffVert & 8) != 0 && lcx > 0 && lcz < MapTile.TILE_MASK) {
                    markFloorRows(lcx - 1, lcz + 1, 0x0001);
                }
                if ((diffVert & 16) != 0 && lcx < MapTile.TILE_MASK && lcz > 0) {
                    markFloorRows(lcx + 1, lcz - 1, 0x8000);
                }
                if ((diffVert & 32) != 0 && lcx < MapTile.TILE_MASK && lcz < MapTile.TILE_MASK) {
                    markFloorRows(lcx + 1, lcz + 1, 0x0001);
                }
            }
        }
        return flags;
    }

    private static int edgeMask(int lx, int lz) {
        int mask = 0;
        if (lx == 0) {
            mask |= 1;
            if (lz == 0) mask |= 16;
            else if (lz == 15) mask |= 32;
        } else if (lx == 15) {
            mask |= 2;
            if (lz == 0) mask |= 64;
            else if (lz == 15) mask |= 128;
        }
        if (lz == 0) mask |= 4;
        else if (lz == 15) mask |= 8;
        return mask;
    }

    private void markChunkHole(int local, int lcx, int lcz, int mask) {
        chunkHasHole[local] = true;
        if (mask == 0) return;
        if ((mask & 1) != 0 && lcx > 0) markHole(lcx - 1, lcz);
        if ((mask & 2) != 0 && lcx < MapTile.TILE_MASK) markHole(lcx + 1, lcz);
        if ((mask & 4) != 0 && lcz > 0) markHole(lcx, lcz - 1);
        if ((mask & 8) != 0 && lcz < MapTile.TILE_MASK) markHole(lcx, lcz + 1);
        if ((mask & 16) != 0 && lcx > 0 && lcz > 0) markHole(lcx - 1, lcz - 1);
        if ((mask & 32) != 0 && lcx > 0 && lcz < MapTile.TILE_MASK) markHole(lcx - 1, lcz + 1);
        if ((mask & 64) != 0 && lcx < MapTile.TILE_MASK && lcz > 0) markHole(lcx + 1, lcz - 1);
        if ((mask & 128) != 0 && lcx < MapTile.TILE_MASK && lcz < MapTile.TILE_MASK) {
            markHole(lcx + 1, lcz + 1);
        }
    }

    private static int groundHeight(int h, int layer, short @Nullable [] flags, int flagsLen) {
        int y = h - SurfaceData.layerDepth(layer);
        int state = SurfaceData.layerState(layer);
        return flags != null
                        && state > 0
                        && state < flagsLen
                        && (flags[state] & SurfaceData.FLAG_GROUND_BELOW) != 0
                ? y - 1
                : y;
    }

    private void markFloorRows(int lcx, int lcz, int rowMask) {
        chunkFloorRows[(lcz << MapTile.TILE_SHIFT) | lcx] |= rowMask;
    }

    private void markHole(int lcx, int lcz) {
        chunkHasHole[(lcz << MapTile.TILE_SHIFT) | lcx] = true;
    }

    private void fillBorder(Border border) {
        for (int i = 0; i < SIDE; i++) {
            short ns = border.surface[i];
            short nf = border.floor[i];
            surface[i] = ns;
            floor[i] = nf;
            if (ns != nf) markHorizontalBorderDiff(i, 0, 0x0001);
            if (ns == SurfaceData.NO_HEIGHT || nf == SurfaceData.NO_HEIGHT) {
                markHorizontalBorderHole(i, 0);
            }
            int south = (SIDE - 1) * SIDE + i;
            short ss = border.surface[SIDE + i];
            short sf = border.floor[SIDE + i];
            surface[south] = ss;
            floor[south] = sf;
            if (ss != sf) markHorizontalBorderDiff(i, MapTile.TILE_MASK, 0x8000);
            if (ss == SurfaceData.NO_HEIGHT || sf == SurfaceData.NO_HEIGHT) {
                markHorizontalBorderHole(i, MapTile.TILE_MASK);
            }
            int west = i * SIDE;
            int east = west + SIDE - 1;
            // The west and east columns' corners are the north and south rows' too.
            if (i == 0 || i == SIDE - 1) continue;
            short ws = border.surface[2 * SIDE + i];
            short wf = border.floor[2 * SIDE + i];
            surface[west] = ws;
            floor[west] = wf;
            if (ws != wf) markVerticalBorderDiff(i, 0);
            if (ws == SurfaceData.NO_HEIGHT || wf == SurfaceData.NO_HEIGHT) {
                markVerticalBorderHole(i, 0);
            }
            short es = border.surface[3 * SIDE + i];
            short ef = border.floor[3 * SIDE + i];
            surface[east] = es;
            floor[east] = ef;
            if (es != ef) markVerticalBorderDiff(i, MapTile.TILE_MASK);
            if (es == SurfaceData.NO_HEIGHT || ef == SurfaceData.NO_HEIGHT) {
                markVerticalBorderHole(i, MapTile.TILE_MASK);
            }
        }
    }

    private void markHorizontalBorderDiff(int i, int lcz, int rowBit) {
        if (i == 0) {
            markFloorRows(0, lcz, rowBit);
        } else if (i == SIDE - 1) {
            markFloorRows(MapTile.TILE_MASK, lcz, rowBit);
        } else {
            int x = i - 1;
            int lcx = x >> 4;
            markFloorRows(lcx, lcz, rowBit);
            if ((x & 15) == 0 && lcx > 0) markFloorRows(lcx - 1, lcz, rowBit);
            else if ((x & 15) == 15 && lcx < MapTile.TILE_MASK) markFloorRows(lcx + 1, lcz, rowBit);
        }
    }

    private void markHorizontalBorderHole(int i, int lcz) {
        if (i == 0) {
            markHole(0, lcz);
        } else if (i == SIDE - 1) {
            markHole(MapTile.TILE_MASK, lcz);
        } else {
            int x = i - 1;
            int lcx = x >> 4;
            markHole(lcx, lcz);
            if ((x & 15) == 0 && lcx > 0) markHole(lcx - 1, lcz);
            else if ((x & 15) == 15 && lcx < MapTile.TILE_MASK) markHole(lcx + 1, lcz);
        }
    }

    private void markVerticalBorderDiff(int i, int lcx) {
        int z = i - 1;
        int lcz = z >> 4;
        int lz = z & 15;
        markFloorRows(lcx, lcz, ((7 << lz) >>> 1) & 0xFFFF);
        if (lz == 0 && lcz > 0) markFloorRows(lcx, lcz - 1, 0x8000);
        else if (lz == 15 && lcz < MapTile.TILE_MASK) markFloorRows(lcx, lcz + 1, 0x0001);
    }

    private void markVerticalBorderHole(int i, int lcx) {
        int z = i - 1;
        int lcz = z >> 4;
        markHole(lcx, lcz);
        if ((z & 15) == 0 && lcz > 0) markHole(lcx, lcz - 1);
        else if ((z & 15) == 15 && lcz < MapTile.TILE_MASK) markHole(lcx, lcz + 1);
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

    int floorRowMask(int local) {
        return chunkFloorRows[local];
    }

    boolean mayHaveHoles(int local) {
        return chunkHasHole[local];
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
