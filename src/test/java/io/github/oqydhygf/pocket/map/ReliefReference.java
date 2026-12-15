package io.github.oqydhygf.pocket.map;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.MapColor;
import org.jspecify.annotations.Nullable;

/**
 * How a tile was drawn before drawing was made fast: one chunk at a time from its own relief
 * windows, one column at a time, with the shading formula written out. Slow and plain on purpose,
 * for the tests to hold the fast paths ({@link TileRelief}'s grids and flags, the sliding stencil,
 * the shading tables, the fused classic coloring) to.
 */
final class ReliefReference {
    private ReliefReference() {}

    /** {@link SurfaceData#relief(short[], int[])}, column by column. */
    static void relief(short[] window, int[] out) {
        for (int lz = 0; lz < SurfaceData.CHUNK_SIDE; lz++) {
            for (int lx = 0; lx < SurfaceData.CHUNK_SIDE; lx++) {
                int c = (lz + 1) * SurfaceData.WINDOW + lx + 1;
                int h = window[c];
                out[(lz << 4) | lx] =
                        h == SurfaceData.NO_HEIGHT
                                ? SurfaceData.FLAT_SHADE
                                : level(columnShade(window, c, h));
            }
        }
    }

    private static float columnShade(short[] window, int c, int h) {
        int n = step(window[c - SurfaceData.WINDOW], h);
        int s = step(window[c + SurfaceData.WINDOW], h);
        int w = step(window[c - 1], h);
        int e = step(window[c + 1], h);
        int diagonals =
                step(window[c - SurfaceData.WINDOW - 1], h)
                        + step(window[c - SurfaceData.WINDOW + 1], h)
                        + step(window[c + SurfaceData.WINDOW - 1], h)
                        + step(window[c + SurfaceData.WINDOW + 1], h);
        // Positive at the foot of a step (higher ground around), negative along its top.
        float around = n + s + w + e + 0.5f * diagonals;
        // Positive where the ground rises to the south-east, so it faces the light.
        float facing = 0.5f * (s - n + e - w);
        float shade =
                SurfaceData.FLAT_SHADE / 255.0f
                        + SurfaceData.LIGHT_PER_BLOCK * facing
                        - (around > 0 ? SurfaceData.FOOT_PER_BLOCK : SurfaceData.BROW_PER_BLOCK)
                                * around;
        if (w * e == -1 || n * s == -1) {
            shade += (h & 1) == 0 ? SurfaceData.STAIR_BANDING : -SurfaceData.STAIR_BANDING;
        }
        return shade
                + SurfaceData.HEIGHT_PER_BLOCK
                        * Math.clamp(h - SurfaceData.SEA_LEVEL, 0, SurfaceData.HEIGHT_ABOVE);
    }

    private static int step(short neighbor, int h) {
        return neighbor == SurfaceData.NO_HEIGHT
                ? 0
                : Math.clamp(neighbor - h, -SurfaceData.MAX_STEP, SurfaceData.MAX_STEP);
    }

    private static int level(float shade) {
        return Math.round(Math.clamp(shade, 0.5f, 1.0f) * 255);
    }

    private static int stateMapColor(int stateId) {
        if (stateId <= 0) return 0;
        try {
            MapColor color =
                    Block.stateById(stateId).getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            return color == MapColor.NONE ? 0 : 0xFF000000 | color.col;
        } catch (RuntimeException exception) {
            return 0;
        }
    }

    /** The classic map palette ({@link SurfaceData#MAP_COLORS}), column by column. */
    static void classicColors(
            byte[] packed,
            int[] blocks,
            int[] columns,
            int[] layers,
            int blockOff,
            int[] shade,
            int[] floorShade,
            int[] out) {
        int at = 0;
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            int count = SurfaceData.layerCount(columns[blockOff + i]);
            int first = at;
            at += count;
            byte p = packed[i];
            if (p == 0) {
                out[i] = 0;
                continue;
            }
            int color = SurfaceData.baseArgb(p);
            if ((p & 0xFF) >> 2 == MapColor.WATER.id) {
                // Water over the first colored thing under it (a plant, the seabed).
                int under = 0;
                int depth = SurfaceData.MAX_WATER_DEPTH;
                for (int k = first; k < first + count; k++) {
                    int ground = stateMapColor(SurfaceData.layerState(layers[k]));
                    if (ground == 0) continue;
                    under = SurfaceData.multiply(ground, floorShade[i]);
                    depth = SurfaceData.layerDepth(layers[k]);
                    break;
                }
                out[i] = SurfaceData.overWater(under, color, depth);
                continue;
            }
            // A clear surface (glass, a torch...) shades like what lies under it.
            boolean clear =
                    count > 0 && SurfaceData.isClear(SurfaceData.blockState(blocks[blockOff + i]));
            out[i] = SurfaceData.multiply(color, clear ? floorShade[i] : shade[i]);
        }
    }

    /**
     * A whole tile as ARGB pixels, its edge columns shaded by the tiles {@code around} it. Colored
     * with {@code with}, or with {@link #classicColors} when that is {@code null}.
     */
    static int[] draw(
            MapTile tile, MapTile.@Nullable Tiles around, SurfaceData.@Nullable Colorizer with) {
        int[] out = new int[MapTile.TILE_PIXELS * MapTile.TILE_PIXELS];
        int[] blocks = tile.blockWordsCopy();
        int[] columns = tile.columnWordsCopy();
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        int[] shade = new int[SurfaceData.COLUMNS];
        int[] floorShade = new int[SurfaceData.COLUMNS];
        int[] pixels = new int[SurfaceData.COLUMNS];
        byte[] packed = new byte[SurfaceData.COLUMNS];
        for (int local = 0; local < MapTile.CHUNKS_PER_TILE; local++) {
            int off = tile.chunkDataOffset(local);
            if (off < 0) continue;
            int lcx = local & MapTile.TILE_MASK;
            int lcz = local >>> MapTile.TILE_SHIFT;
            tile.reliefWindows(local, around, surface, floor);
            relief(surface, shade);
            SurfaceData.levelGlass(surface, blocks, off, shade, null);
            relief(floor, floorShade);
            System.arraycopy(tile.colorsArray(), off, packed, 0, SurfaceData.COLUMNS);
            int[] layers = tile.layersOf(local);
            if (with == null) {
                classicColors(packed, blocks, columns, layers, off, shade, floorShade, pixels);
            } else {
                with.colorChunk(
                        packed,
                        blocks,
                        columns,
                        layers,
                        off,
                        shade,
                        floorShade,
                        ((tile.tileX << MapTile.TILE_SHIFT) + lcx) << 4,
                        ((tile.tileZ << MapTile.TILE_SHIFT) + lcz) << 4,
                        pixels);
            }
            for (int i = 0; i < SurfaceData.COLUMNS; i++) {
                int p = pixels[i];
                if ((p & 0xFF000000) != 0) {
                    int light = SurfaceData.columnLight(columns[off + i]);
                    p = SurfaceData.lightAlpha(light) << 24 | (p & 0xFFFFFF);
                }
                out[((lcz << 4) + (i >>> 4)) * MapTile.TILE_PIXELS + (lcx << 4) + (i & 15)] = p;
            }
        }
        return out;
    }
}
