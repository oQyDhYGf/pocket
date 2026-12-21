package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.map.MapPayloads;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.BitSet;
import net.minecraft.SharedConstants;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MapClientServiceTest {
    private static final String OVERWORLD = "minecraft:overworld";

    @TempDir Path tempDir;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void answersApplyOnlyToTheAwaitedRequestsChunksAndDimension() throws IOException {
        Path root = tempDir.resolve("maps");
        MapClientService map =
                new MapClientService(
                        root,
                        new PocketSettings(
                                new ConfigStore(tempDir.resolve("settings.json"), ignored -> {})));
        try (MapTileStore store =
                new MapTileStore(root, "test-world", 4L * 1024 * 1024, ignored -> {})) {
            map.useStoreForTest(store);
            long c0 = ChunkPos.pack(0, 0);
            long c2 = ChunkPos.pack(2, 0);
            Identifier other = Identifier.parse("example:elsewhere");

            map.onSurfaceResponse(notGenerated(other, 5, 0));
            assertFalse(map.reportedNotGenerated(OVERWORLD, 0, 0), "Nothing was requested");

            int reqId = map.track(OVERWORLD, new long[] {c0, c2}, true);
            assertTrue(map.filling());
            // The answer names another dimension; the request decides where it applies.
            map.onSurfaceResponse(notGenerated(other, reqId, 0));
            assertEquals(0, map.inFlightCount());
            assertTrue(map.reportedNotGenerated(OVERWORLD, 0, 0));
            assertFalse(map.reportedNotGenerated("example:elsewhere", 0, 0));
            assertFalse(map.reportedNotGenerated(OVERWORLD, 2, 0), "Not answered");
            assertFalse(
                    store.knownDimensions().contains(OVERWORLD),
                    "Chunks that are not generated are not saved");

            map.onSurfaceResponse(notGenerated(other, reqId, 1));
            assertFalse(
                    map.reportedNotGenerated(OVERWORLD, 2, 0),
                    "An answered request takes nothing more");
        } finally {
            map.close();
        }
    }

    @Test
    void forgettingChunksDeletesThemFromTheTopAndTheCaverns() {
        Path root = tempDir.resolve("maps");
        MapClientService map =
                new MapClientService(
                        root,
                        new PocketSettings(
                                new ConfigStore(tempDir.resolve("settings.json"), ignored -> {})));
        String nether = "minecraft:the_nether";
        String caves = MapTileStore.cavesKey(nether);
        try (MapTileStore store =
                new MapTileStore(root, "test-world", 4L * 1024 * 1024, ignored -> {})) {
            map.useStoreForTest(store);
            byte[] colors = new byte[SurfaceData.COLUMNS];
            java.util.Arrays.fill(colors, (byte) 5);
            short[] heights = new short[SurfaceData.COLUMNS];
            java.util.Arrays.fill(heights, (short) 64);
            for (String key : new String[] {nether, caves, OVERWORLD}) {
                store.putChunk(key, 1, 2, colors, 0, heights, 0, null, null, 0, null, 1L);
            }
            store.flush();
            int idx = io.github.oqydhygf.pocket.map.MapTile.localIndex(1, 2);

            assertTrue(
                    map.forgetChunks(
                            nether, it.unimi.dsi.fastutil.longs.LongList.of(ChunkPos.pack(1, 2))));
            store.flush();
            for (String key : new String[] {nether, caves}) {
                assertNotEquals(
                        SurfaceData.STATUS_PRESENT,
                        store.getLoadedTile(key, 0, 0).status(idx),
                        key + " forgot it");
            }
            assertEquals(
                    SurfaceData.STATUS_PRESENT,
                    store.getLoadedTile(OVERWORLD, 0, 0).status(idx),
                    "Another dimension keeps it");

            map.forgetChunks(
                    OVERWORLD, it.unimi.dsi.fastutil.longs.LongList.of(ChunkPos.pack(1, 2)));
            assertFalse(
                    store.knownDimensions().contains(MapTileStore.cavesKey(OVERWORLD)),
                    "No caverns map is made for a dimension without one");
        } finally {
            map.close();
        }
    }

    @Test
    void minimapVisibilityAndEpochRulesFollowActiveRenderer() {
        assertTrue(MapClientService.minimapVisible(true, false, false, true, true));
        assertFalse(MapClientService.minimapVisible(false, false, false, true, true));
        assertFalse(MapClientService.minimapVisible(true, true, false, true, true));
        assertFalse(MapClientService.minimapVisible(true, false, true, true, true));
        assertFalse(MapClientService.minimapVisible(true, false, false, false, true));
        assertFalse(MapClientService.minimapVisible(true, false, false, true, false));

        assertTrue(MapClientService.shouldAdvanceEpochOnTick(false, false));
        assertFalse(MapClientService.shouldAdvanceEpochOnTick(true, false));
        assertFalse(MapClientService.shouldAdvanceEpochOnTick(false, true));
        assertFalse(MapClientService.shouldAdvanceEpochOnTick(true, true));
    }

    @Test
    void minimapViewportClearsWhenHiddenWithoutOverwritingMapScreen() throws Exception {
        Path root = tempDir.resolve("maps");
        String world = "minimap-viewport-test";
        byte[] colors = new byte[SurfaceData.COLUMNS];
        java.util.Arrays.fill(colors, (byte) 5);
        short[] heights = new short[SurfaceData.COLUMNS];
        java.util.Arrays.fill(heights, (short) 64);
        int[] blocks = new int[SurfaceData.COLUMNS];
        java.util.Arrays.fill(blocks, SurfaceData.packBlock(1, 1));
        io.github.oqydhygf.pocket.map.SurfaceNames.Blocks testBlocks =
                new io.github.oqydhygf.pocket.map.SurfaceNames.Blocks() {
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
        io.github.oqydhygf.pocket.map.SurfaceNames.Biomes named =
                new io.github.oqydhygf.pocket.map.SurfaceNames.Biomes() {
                    @Override
                    public int id(String name) {
                        return "minecraft:plains".equals(name) ? 1 : -1;
                    }

                    @Override
                    public String name(int id) {
                        return id == 1 ? "minecraft:plains" : null;
                    }
                };
        try (MapTileStore writer =
                new MapTileStore(root, world, 4L * 1024 * 1024, ignored -> {}, testBlocks, named)) {
            writer.putChunk(OVERWORLD, 0, 0, colors, 0, heights, 0, blocks, null, 0, null, 1L);
            writer.putChunk(OVERWORLD, 32, 0, colors, 0, heights, 0, blocks, null, 0, null, 1L);
            writer.flush();
        }
        var reading = new java.util.concurrent.CountDownLatch(2);
        var release = new java.util.concurrent.CountDownLatch(1);
        io.github.oqydhygf.pocket.map.SurfaceNames.Biomes held =
                new io.github.oqydhygf.pocket.map.SurfaceNames.Biomes() {
                    @Override
                    public int id(String name) {
                        reading.countDown();
                        try {
                            release.await();
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                        }
                        return 1;
                    }

                    @Override
                    public String name(int id) {
                        return "minecraft:plains";
                    }
                };
        MapClientService map =
                new MapClientService(
                        root,
                        new PocketSettings(
                                new ConfigStore(tempDir.resolve("settings.json"), ignored -> {})));
        try (MapTileStore store =
                new MapTileStore(root, world, 4L * 1024 * 1024, ignored -> {}, testBlocks, held)) {
            try {
                map.useStoreForTest(store);
                // Hold both reader threads so queued view reads are inspected deterministically.
                store.requestTileAsync(OVERWORLD, 0, 0, 0);
                store.requestTileAsync(OVERWORLD, 0, 1, 0);
                assertTrue(reading.await(5, java.util.concurrent.TimeUnit.SECONDS));

                MapTileStore.Viewport minimapVp =
                        new MapTileStore.Viewport(OVERWORLD, 0, 0, 48, 48, 0, 0, 48, 48, 0);
                MapTileStore.Viewport mapScreenVp =
                        new MapTileStore.Viewport(
                                OVERWORLD, 50_000, 50_000, 500, 500, 50_000, 50_000, 500, 500, 0);

                // Setting the minimap viewport claims ownership and drops out-of-range view reads.
                map.setMinimapViewport(minimapVp, false);
                assertTrue(map.minimapOwnsViewport());
                store.requestViewTileAsync(OVERWORLD, 0, 100, 100);
                assertEquals(1, store.queuedReads());
                map.setMinimapViewport(minimapVp, false);
                assertEquals(0, store.queuedReads(), "out-of-range read dropped by minimap");

                // Hiding while MapScreen is closed releases the minimap viewport.
                map.setMinimapViewport(null, false);
                assertFalse(map.minimapOwnsViewport());
                store.requestViewTileAsync(OVERWORLD, 0, 100, 100);
                assertEquals(1, store.queuedReads(), "cleared viewport keeps queued reads");

                // Setting an external viewport without minimap ownership must never be cleared.
                store.setViewport(mapScreenVp);
                map.setMinimapViewport(null, false);
                assertFalse(map.minimapOwnsViewport());
                store.requestViewTileAsync(OVERWORLD, 0, 100, 100);
                assertEquals(1, store.queuedReads());

                // When MapScreen opens after minimap owned the viewport, drop ownership without
                // clearing MapScreen's viewport; subsequent hidden ticks must leave it alone too.
                map.setMinimapViewport(minimapVp, false);
                assertTrue(map.minimapOwnsViewport());
                store.setViewport(mapScreenVp);
                map.setMinimapViewport(null, true);
                assertFalse(map.minimapOwnsViewport());
                map.setMinimapViewport(null, false);
                store.requestViewTileAsync(OVERWORLD, 0, 100, 100);
                assertEquals(
                        1,
                        store.queuedReads(),
                        "tile (100,100) stays queued because MapScreen's viewport is near it");
            } finally {
                release.countDown();
            }
        } finally {
            map.close();
        }
    }

    /** An answer reporting the request's chunks at {@code indices} as not generated. */
    private static MapPayloads.SurfaceResponse notGenerated(
            Identifier dimension, int requestId, int... indices) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(raw)) {
            out.writeInt(indices.length);
            for (int index : indices) {
                out.writeShort(index);
                out.writeByte(SurfaceData.STATUS_NOT_GENERATED);
            }
        }
        return new MapPayloads.SurfaceResponse(
                dimension,
                requestId,
                2,
                new BitSet(),
                new BitSet(),
                new short[0],
                new long[0],
                SurfaceData.deflate(raw.toByteArray(), raw.size()));
    }
}
