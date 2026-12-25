package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MapTileTexturesTest {
    private static final long MIB = 1024L * 1024L;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final class FakeTexture extends GpuTexture {
        boolean closed;

        FakeTexture(String label) {
            super(
                    USAGE_COPY_DST | USAGE_TEXTURE_BINDING,
                    label,
                    GpuFormat.RGBA8_UNORM,
                    MapTile.TILE_PIXELS,
                    MapTile.TILE_PIXELS,
                    1,
                    1);
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }
    }

    private static final class FakeView extends GpuTextureView {
        boolean closed;

        FakeView(FakeTexture texture) {
            super(texture, 0, 1);
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }
    }

    @Test
    void capacityFollowsTheCacheSizeSplitBetweenCloseAndCoarseLevels() {
        MapTileTextures textures = new MapTileTextures();
        // By default, as the default 64 MiB cache: 40 close-up textures and 24 coarser ones.
        assertEquals(40, textures.capacity(0));
        assertEquals(24, textures.capacity(3));
        assertEquals(64, textures.capacity(0) + textures.capacity(1));
        // One texture (1 MiB) per MiB of cache, with no cap on big caches...
        textures.setTargetBudgetBytes(512 * MIB);
        assertEquals(320, textures.capacity(0));
        assertEquals(192, textures.capacity(1));
        assertEquals(192, textures.capacity(5), "every coarser level shares one pool");
        // ...and at least a few of each on small ones.
        textures.setTargetBudgetBytes(4 * MIB);
        assertEquals(8, textures.capacity(0));
        assertEquals(8, textures.capacity(2));
        textures.setTargetBudgetBytes(32 * MIB);
        assertEquals(20, textures.capacity(0));
        assertEquals(12, textures.capacity(1));
    }

    @Test
    void activeOffThreadDrawStaysPinnedBeforeItsFirstUpload(@TempDir Path tempDir)
            throws Exception {
        String dim = "minecraft:overworld";
        byte[] grass = new byte[SurfaceData.COLUMNS];
        Arrays.fill(grass, MapColor.GRASS.getPackedId(MapColor.Brightness.NORMAL));
        short[] h64 = new short[SurfaceData.COLUMNS];
        Arrays.fill(h64, (short) 64);

        List<FakeTexture> created = new ArrayList<>();
        AtomicInteger uploads = new AtomicInteger();
        MapTileTextures textures =
                new MapTileTextures(
                        new MapTileTextures.Backend() {
                            @Override
                            public GpuTextureView createTexture(String label) {
                                FakeTexture tex = new FakeTexture(label);
                                created.add(tex);
                                return new FakeView(tex);
                            }

                            @Override
                            public void uploadWhole(GpuTexture texture, int[] abgr) {
                                uploads.incrementAndGet();
                            }
                        });
        // Start with room for 21 textures so all 20 fillers and the slow tile coexist.
        textures.setTargetBudgetBytes(64 * MIB);

        SurfaceData.Colorizer previous = SurfaceData.colorizer();
        CountDownLatch slowStarted = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);
        AtomicInteger slowDrawCount = new AtomicInteger();
        try (MapTileStore store =
                new MapTileStore(
                        tempDir,
                        "singleplayer:/tmp/textures-pin",
                        64L * 1024 * 1024,
                        msg -> fail(msg))) {
            for (int tx = 0; tx <= 20; tx++) {
                store.putChunk(dim, tx * 32, 0, grass, 0, h64, 0, 1L);
            }
            for (int tx = 0; tx <= 20; tx++) {
                long deadline = System.nanoTime() + 5_000_000_000L;
                while (store.getLoadedTile(dim, tx, 0) == null && System.nanoTime() < deadline) {
                    store.requestTileAsync(dim, 0, tx, 0);
                    store.drainCompleted();
                    Thread.sleep(2);
                }
                assertNotNull(store.getLoadedTile(dim, tx, 0));
            }

            // Populate 20 completed filler textures before blocking the drawer thread (works even
            // when DRAW_THREADS == 1 on small runners).
            for (int tx = 1; tx <= 20; tx++) {
                textures.beginFrame();
                MapTileStore.TileKey key = new MapTileStore.TileKey(dim, 0, tx, 0);
                textures.textureForLevel0(store, key, store.getLoadedTile(dim, tx, 0));
                long deadline = System.nanoTime() + 5_000_000_000L;
                while (textures.isDrawing() && System.nanoTime() < deadline) {
                    Thread.sleep(2);
                    textures.beginFrame();
                }
            }
            int uploadsBefore = uploads.get();
            assertEquals(20, uploadsBefore);

            // Hold tile (0, 0)'s off-thread draw open while shrinking the cache below 21 entries.
            SurfaceData.setColorizer(
                    new SurfaceData.Colorizer() {
                        @Override
                        public void colorChunk(
                                byte[] packed,
                                int[] blocks,
                                int[] columns,
                                int[] layers,
                                int blockOff,
                                int[] shade,
                                int[] floorShade,
                                int originX,
                                int originZ,
                                int[] out) {
                            if (originX == 0 && originZ == 0) {
                                slowDrawCount.incrementAndGet();
                                slowStarted.countDown();
                                try {
                                    releaseSlow.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException exception) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                            SurfaceData.MAP_COLORS.colorChunk(
                                    packed,
                                    blocks,
                                    columns,
                                    layers,
                                    blockOff,
                                    shade,
                                    floorShade,
                                    originX,
                                    originZ,
                                    out);
                        }

                        @Override
                        public int signature() {
                            return SurfaceData.MAP_COLORS.signature();
                        }
                    });

            MapTileStore.TileKey slowKey = new MapTileStore.TileKey(dim, 0, 0, 0);
            MapTile slowTile = store.getLoadedTile(dim, 0, 0);
            textures.beginFrame();
            assertNull(textures.textureForLevel0(store, slowKey, slowTile));
            assertTrue(slowStarted.await(5, TimeUnit.SECONDS));
            FakeTexture slowTex = created.getLast();

            // Access all 20 fillers so slowKey sits at the very head of the LRU eviction order,
            // then drop the budget so evictIfNeeded must evict down to 8 textures.
            for (int tx = 1; tx <= 20; tx++) {
                assertNotNull(textures.peekTextureView(new MapTileStore.TileKey(dim, 0, tx, 0)));
            }
            textures.setTargetBudgetBytes(4 * MIB);

            // Across 20 frames capacity decays past 21 down to 9 and evictIfNeeded evicts over half
            // the pool, inspecting slowKey first. Because slowKey is requested every frame, its
            // active draw must remain pinned and never be closed or restarted.
            for (int f = 0; f < 20; f++) {
                textures.beginFrame();
                assertNull(textures.textureForLevel0(store, slowKey, slowTile));
                assertFalse(slowTex.isClosed(), "active draw evicted on frame " + f);
            }
            assertEquals(1, slowDrawCount.get(), "draw must not be restarted while still active");
            assertTrue(
                    created.stream().filter(t -> t != slowTex && t.isClosed()).count() >= 10,
                    "eviction actually ran on the pool");

            releaseSlow.countDown();
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (textures.isDrawing() && System.nanoTime() < deadline) {
                Thread.sleep(2);
                textures.beginFrame();
            }
            assertFalse(slowTex.isClosed());
            assertNotNull(textures.cleanView(store, slowKey), "uploaded cleanly once finished");
            assertEquals(uploadsBefore + 1, uploads.get());
        } finally {
            releaseSlow.countDown();
            SurfaceData.setColorizer(previous);
            textures.closeAll();
        }
    }
}
