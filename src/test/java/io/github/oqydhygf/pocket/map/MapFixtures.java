package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import net.minecraft.world.level.material.MapColor;

/** Chunks, names and waits shared by the map store's tests. */
public final class MapFixtures {
    /** One block, {@code test:stone}, with ID 1. */
    public static final SurfaceNames.Blocks BLOCKS =
            new SurfaceNames.Blocks() {
                @Override
                public String name(int stateId) {
                    return stateId == 1 ? "test:stone" : "";
                }

                @Override
                public int id(String name) {
                    return "test:stone".equals(name) ? 1 : 0;
                }

                @Override
                public int mapColor(int stateId) {
                    return 0;
                }
            };

    /** One biome, plains, with ID 1. */
    public static final SurfaceNames.Biomes PLAINS = biomes("minecraft:plains", 1);

    private MapFixtures() {}

    /** One biome. */
    static SurfaceNames.Biomes biomes(String name, int id) {
        return new SurfaceNames.Biomes() {
            @Override
            public int id(String biome) {
                return biome.equals(name) ? id : -1;
            }

            @Override
            public String name(int biome) {
                return biome == id ? name : null;
            }
        };
    }

    public static byte[] solidColors(MapColor color) {
        byte[] colors = new byte[SurfaceData.COLUMNS];
        Arrays.fill(colors, color.getPackedId(MapColor.Brightness.NORMAL));
        return colors;
    }

    public static short[] flatHeights(short y) {
        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, y);
        return heights;
    }

    /** The same block, in the same biome, in every column. */
    public static int[] solidBlocks(int stateId, int biomeId) {
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(stateId, biomeId));
        return blocks;
    }

    /** A map color as drawn images keep it: at its normal shade, with no block light on it. */
    static int unlit(MapColor color) {
        return SurfaceData.lightAlpha(0) << 24
                | (color.calculateARGBColor(MapColor.Brightness.NORMAL) & 0xFFFFFF);
    }

    static MapTile awaitTile(MapTileStore store, String dim, int tx, int tz)
            throws InterruptedException {
        MapTile[] tile = new MapTile[1];
        drainUntil(
                store,
                () -> {
                    if ((tile[0] = store.getLoadedTile(dim, tx, tz)) != null) return true;
                    store.requestTileAsync(dim, 0, tx, tz);
                    return false;
                });
        return tile[0];
    }

    /** Takes in what the store has read until {@code done}, for at most five seconds. */
    static void drainUntil(MapTileStore store, BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            store.drainCompleted();
            Thread.sleep(2);
        }
    }

    /**
     * Biomes that hold each of the store's two reader threads on the tile it is reading, so what is
     * asked for next waits in the queue. The writer, which reads tiles of its own, is not held.
     */
    public static final class HeldReaders implements SurfaceNames.Biomes {
        /** The biomes looked up by the readers, one for each tile of a single biome. */
        final List<String> names = new CopyOnWriteArrayList<>();

        private final Semaphore reading = new Semaphore(0);
        private final Semaphore released = new Semaphore(0);

        @Override
        public int id(String name) {
            if (!Thread.currentThread().getName().startsWith("pocket-map-read-")) return 1;
            names.add(name);
            reading.release();
            released.acquireUninterruptibly();
            return 1;
        }

        @Override
        public String name(int id) {
            return "minecraft:plains";
        }

        /** Waits until {@code tiles} more tiles are being read. */
        public void awaitReading(int tiles) throws InterruptedException {
            assertTrue(reading.tryAcquire(tiles, 5, TimeUnit.SECONDS), "Not read in time");
        }

        /** Lets one of the held readers go on. */
        void releaseOne() {
            released.release();
        }

        /** Lets every reader go on, from now on. */
        public void release() {
            released.release(1 << 20);
        }
    }
}
