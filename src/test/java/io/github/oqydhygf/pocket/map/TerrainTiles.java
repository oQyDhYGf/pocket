package io.github.oqydhygf.pocket.map;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * Tiles shaped like saved terrain rather than noise: smooth hills, flat plains and oceans, plants
 * and trees over the ground, a few biomes in large patches. {@link TileColumnsTest#randomTile}
 * covers what a file may hold at all; these cover what files mostly hold, which is where the format
 * and the drawing take their shortcuts.
 *
 * <p>Terrain comes in patches of 4×4 chunks, each of one of the kinds a tile was asked for, so that
 * a tile holds whole chunks of each kind as well as the borders between them. The block registry
 * must be loaded.
 */
final class TerrainTiles {
    /** Flat grass at one height: whole chunks of one state, height and biome. */
    static final int PLAINS = 1;

    /** Rolling grass, stone and snow with nothing over them: no layers and no gaps. */
    static final int HILLS = 1 << 1;

    /** Water at sea level over a sloping bed of sand and gravel. */
    static final int OCEAN = 1 << 2;

    /** Hills with short grass and flowers standing on some columns, one block over the ground. */
    static final int MEADOW = 1 << 3;

    /** Hills with trees: leaves a few blocks over the ground and trunks through them. */
    static final int FOREST = 1 << 4;

    /** Hills crossed by a band of shallow water, so only some rows of a chunk have layers. */
    static final int RIVER = 1 << 5;

    /** Glass roofs over stone floors and columns of water, with one to three layers. */
    static final int BUILT = 1 << 6;

    /** Kelp between the surface and the bed of some ocean columns, and trenches without a bed. */
    static final int KELP = 1 << 7;

    /** A few columns never sampled, scattered over some patches. */
    static final int HOLES = 1 << 8;

    /** Block light falling off around torches in some patches. */
    static final int LIT = 1 << 9;

    /** Whole patches and single chunks left out. */
    static final int GAPS = 1 << 10;

    /** Three biomes meeting along curved borders, on the game's grid of 4×4 columns. */
    static final int BIOMES = 1 << 11;

    /** Every kind of terrain and every extra at once. */
    static final int EVERYTHING = (1 << 12) - 1;

    private static final int TERRAIN_KINDS =
            PLAINS | HILLS | OCEAN | MEADOW | FOREST | RIVER | BUILT;
    private static final int SEA_LEVEL = 62;

    private TerrainTiles() {}

    private static int id(Block block) {
        return Block.getId(block.defaultBlockState());
    }

    private static int hash(long seed, int a, int b, int salt) {
        long h =
                seed * 0x9E3779B97F4A7C15L
                        + a * 0xC2B2AE3D27D4EB4FL
                        + b * 0x165667B19E3779F9L
                        + salt;
        h ^= h >>> 29;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 32;
        return (int) h & Integer.MAX_VALUE;
    }

    /** The ground at a block, the same whichever chunk or tile asks: hills join across borders. */
    private static int ground(long seed, int x, int z) {
        double phase = (seed & 0xFF) * 0.1;
        double h =
                7 * Math.sin(x / 37.0 + phase)
                        + 6 * Math.cos(z / 29.0 - phase)
                        + 2.5 * Math.sin((x + z) / 9.0)
                        + 1.5 * Math.cos((x - 2 * z) / 6.0);
        return 68 + (int) Math.round(h);
    }

    private static int biome(long seed, int features, int x, int z) {
        if ((features & BIOMES) == 0) return 1;
        // Biomes are sampled once per 4×4 columns.
        int qx = x >> 2;
        int qz = z >> 2;
        double v =
                Math.sin(qx / 21.0 + (seed & 7)) + Math.cos(qz / 17.0) + Math.sin((qx - qz) / 9.0);
        return v < -0.6 ? 3 : v < 0.7 ? 1 : 7;
    }

    /** The kind of terrain of the patch a chunk is in, or 0 for a patch left out. */
    private static int patchKind(long seed, int features, int chunkX, int chunkZ) {
        int px = chunkX >> 2;
        int pz = chunkZ >> 2;
        if ((features & GAPS) != 0 && hash(seed, px, pz, 1) % 9 == 0) return 0;
        int kinds = features & TERRAIN_KINDS;
        if (kinds == 0) kinds = HILLS;
        int pick = hash(seed, px, pz, 2) % Integer.bitCount(kinds);
        for (int bit = 1; ; bit <<= 1) {
            if ((kinds & bit) != 0 && pick-- == 0) return bit;
        }
    }

    /**
     * A tile of the kinds of terrain in {@code features}, the same for the same seed. Tiles of one
     * seed and set of features join seamlessly, as a world's tiles do.
     */
    static MapTile tile(int tx, int tz, long seed, int features) {
        int grass = id(Blocks.GRASS_BLOCK);
        int stone = id(Blocks.STONE);
        int snowBlock = id(Blocks.SNOW_BLOCK);
        int dirt = id(Blocks.DIRT);
        int sand = id(Blocks.SAND);
        int gravel = id(Blocks.GRAVEL);
        int water = id(Blocks.WATER);
        int kelp = id(Blocks.KELP);
        int kelpPlant = id(Blocks.KELP_PLANT);
        int shortGrass = id(Blocks.SHORT_GRASS);
        int poppy = id(Blocks.POPPY);
        int leaves = id(Blocks.OAK_LEAVES);
        int log = id(Blocks.OAK_LOG);
        int glass = id(Blocks.GLASS);
        int planks = id(Blocks.OAK_PLANKS);

        MapTile tile = new MapTile(tx, tz);
        byte[] colors = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] columns = new int[SurfaceData.COLUMNS];
        int[] column = new int[1 + SurfaceData.MAX_LAYERS];
        for (int local = 0; local < MapTile.CHUNKS_PER_TILE; local++) {
            int chunkX = (tx << MapTile.TILE_SHIFT) + (local & MapTile.TILE_MASK);
            int chunkZ = (tz << MapTile.TILE_SHIFT) + (local >>> MapTile.TILE_SHIFT);
            int kind = patchKind(seed, features, chunkX, chunkZ);
            if (kind == 0) continue;
            if ((features & GAPS) != 0 && hash(seed, chunkX, chunkZ, 3) % 23 == 0) continue;
            int px = chunkX >> 2;
            int pz = chunkZ >> 2;
            boolean holes = (features & HOLES) != 0 && hash(seed, px, pz, 4) % 3 == 0;
            boolean lit = (features & LIT) != 0 && hash(seed, px, pz, 5) % 3 == 0;
            int plainsHeight = 63 + hash(seed, px, pz, 6) % 5;
            int riverLevel = 58 + hash(seed, px, pz, 7) % 3;
            IntArrayList layers = new IntArrayList();
            for (int c = 0; c < SurfaceData.COLUMNS; c++) {
                int x = (chunkX << 4) + (c & 15);
                int z = (chunkZ << 4) + (c >>> 4);
                int roll = hash(seed, x, z, 8) % 1000;
                if (holes && roll < 15) {
                    heights[c] = SurfaceData.NO_HEIGHT;
                    blocks[c] = 0;
                    columns[c] = 0;
                    colors[c] = 0;
                    continue;
                }
                int g = ground(seed, x, z);
                // What the column holds: its surface, then each layer's state and depth below it.
                int height = g;
                int surface = g >= 78 ? snowBlock : (g + x) % 11 == 0 ? stone : grass;
                int count = 0;
                boolean unknownBelow = false;
                switch (kind) {
                    case PLAINS -> {
                        height = plainsHeight;
                        surface = grass;
                    }
                    case OCEAN -> {
                        double slope = Math.sin(x / 19.0) + Math.cos(z / 13.0);
                        int depth = 1 + (int) Math.round(9 + 8 * slope / 2);
                        height = SEA_LEVEL;
                        surface = water;
                        int bed = (x / 5 + z / 7) % 4 == 0 ? gravel : sand;
                        if ((features & KELP) != 0 && depth >= 17) {
                            // A trench: the bed is out of reach, so nothing is known under water.
                            unknownBelow = true;
                        } else {
                            if ((features & KELP) != 0 && depth >= 4 && roll % 9 == 0) {
                                if (roll % 2 == 0) {
                                    column[count++] = SurfaceData.packLayer(depth - 3, kelp);
                                    column[count++] = SurfaceData.packLayer(depth - 2, kelpPlant);
                                }
                                column[count++] = SurfaceData.packLayer(depth - 1, kelpPlant);
                            }
                            column[count++] = SurfaceData.packLayer(depth, bed);
                        }
                    }
                    case MEADOW -> {
                        surface = grass;
                        if (roll % 4 == 0) {
                            height = g + 1;
                            surface = roll % 28 == 0 ? poppy : shortGrass;
                            column[count++] = SurfaceData.packLayer(1, grass);
                        }
                    }
                    case FOREST -> {
                        surface = grass;
                        // One tree per 6×6 columns, its crown two columns around the trunk.
                        int cellX = Math.floorDiv(x, 6);
                        int cellZ = Math.floorDiv(z, 6);
                        int trunkX = cellX * 6 + 2 + hash(seed, cellX, cellZ, 9) % 2;
                        int trunkZ = cellZ * 6 + 2 + hash(seed, cellX, cellZ, 10) % 2;
                        int far = Math.max(Math.abs(x - trunkX), Math.abs(z - trunkZ));
                        int crown = 4 + hash(seed, cellX, cellZ, 11) % 3;
                        if (far == 0) {
                            height = g + crown;
                            surface = log;
                        } else if (far <= 2 && hash(seed, cellX, cellZ, 12) % 5 != 0) {
                            int over = crown - far + roll % 2;
                            height = g + over;
                            surface = leaves;
                            column[count++] =
                                    SurfaceData.packLayer(over, roll % 6 == 0 ? dirt : grass);
                        }
                    }
                    case RIVER -> {
                        int across =
                                Math.floorMod(z + (int) Math.round(3 * Math.sin(x / 11.0)), 64);
                        if (across >= 28 && across < 34) {
                            int depth = 1 + Math.min(across - 28, 33 - across);
                            height = riverLevel;
                            surface = water;
                            column[count++] =
                                    SurfaceData.packLayer(depth, across % 2 == 0 ? sand : gravel);
                        }
                    }
                    case BUILT -> {
                        int room = Math.floorMod(x, 9) < 7 && Math.floorMod(z, 9) < 7 ? 1 : 0;
                        if (room == 1 && roll % 3 != 0) {
                            height = plainsHeight + 6;
                            surface = glass;
                            if (roll % 5 == 0) {
                                column[count++] = SurfaceData.packLayer(2, glass);
                                column[count++] = SurfaceData.packLayer(4, water);
                            } else if (roll % 7 == 0) {
                                column[count++] = SurfaceData.packLayer(3, shortGrass);
                            }
                            column[count++] =
                                    SurfaceData.packLayer(6, roll % 4 == 0 ? planks : stone);
                        } else {
                            height = plainsHeight + (room == 1 ? 0 : 7);
                            surface = room == 1 ? planks : stone;
                        }
                    }
                    default -> {
                        // HILLS: the bare ground.
                    }
                }
                int light = 0;
                if (lit) {
                    int torchX = (x & ~15) + 8;
                    int torchZ = (z & ~31) + 12;
                    light = Math.max(0, 14 - Math.abs(x - torchX) - Math.abs(z - torchZ));
                }
                heights[c] = (short) height;
                blocks[c] = SurfaceData.packBlock(surface, biome(seed, features, x, z));
                int word = SurfaceData.packColumn(count, light);
                columns[c] = unknownBelow ? SurfaceData.withUnknownBelow(word) : word;
                // The map color is the surface's, or that of the first layer that has one.
                int color = SurfaceNames.CURRENT.mapColor(surface);
                for (int k = 0; k < count; k++) {
                    layers.add(column[k]);
                    if (color == 0) {
                        color = SurfaceNames.CURRENT.mapColor(SurfaceData.layerState(column[k]));
                    }
                }
                short north = c < 16 ? SurfaceData.NO_HEIGHT : heights[c - 16];
                colors[c] = SurfaceData.packColor(color, (short) height, north);
            }
            long stamp = 1_700_000_000_000L + (long) hash(seed, chunkX, chunkZ, 13) % 100_000;
            tile.putChunk(
                    local,
                    colors,
                    0,
                    heights,
                    0,
                    blocks,
                    columns,
                    0,
                    layers.toIntArray(),
                    stamp,
                    true);
        }
        return tile;
    }
}
