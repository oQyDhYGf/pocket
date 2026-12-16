package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MapTileStoreTest {
    @TempDir Path tempDir;

    private static byte[] solidColors(MapColor color) {
        byte[] arr = new byte[SurfaceData.COLUMNS];
        Arrays.fill(arr, color.getPackedId(MapColor.Brightness.NORMAL));
        return arr;
    }

    private static short[] flatHeights(short y) {
        short[] arr = new short[SurfaceData.COLUMNS];
        Arrays.fill(arr, y);
        return arr;
    }

    @Test
    void tileFileRoundTripPreservesChunksAndStampsButNotRemovedChunks() throws Exception {
        MapTile tile = new MapTile(-2, 3);
        byte[] grass = solidColors(MapColor.GRASS);
        short[] h64 = flatHeights((short) 64);
        byte[] stone = solidColors(MapColor.STONE);
        short[] h80 = flatHeights((short) 80);

        int idxA = MapTile.localIndex(-64, 96);
        int idxB = MapTile.localIndex(-33, 127);
        int idxGone = MapTile.localIndex(-50, 100);

        assertTrue(tile.putChunk(idxA, grass, 0, h64, 0, 123456789L, true));
        assertTrue(tile.putChunk(idxB, stone, 0, h80, 0, 987654321L, true));
        assertTrue(tile.putChunk(idxGone, grass, 0, h80, 0, 5L, true));
        assertTrue(tile.removeChunk(idxGone, true));
        assertFalse(tile.removeChunk(idxGone, true), "Only a saved chunk can be removed");

        Path file = tempDir.resolve("t.-2.3.umap");
        MapTile.writeFile(file, tile.snapshot());
        assertTrue(Files.isRegularFile(file));

        MapTile loaded = MapTile.readFile(file, -2, 3);
        assertEquals(2, loaded.presentCount());
        assertEquals(SurfaceData.STATUS_PRESENT, loaded.status(idxA));
        assertEquals(123456789L, loaded.stamp(idxA));
        assertEquals(
                SurfaceData.hashCanonical(grass, 0, h64, 0, null, null, 0, null),
                loaded.hash(idxA));
        assertEquals(64, loaded.heightAt(idxA, 5, 7));

        assertEquals(SurfaceData.STATUS_PRESENT, loaded.status(idxB));
        assertEquals(987654321L, loaded.stamp(idxB));
        assertEquals(80, loaded.heightAt(idxB, 15, 15));

        assertEquals(SurfaceData.STATUS_ABSENT, loaded.status(idxGone));
    }

    @Test
    void loadedTilesHashTheirChunksOnlyWhenAsked() throws Exception {
        MapTile tile = new MapTile(0, 0);
        byte[] grass = solidColors(MapColor.GRASS);
        short[] h64 = flatHeights((short) 64);
        short[] h70 = flatHeights((short) 70);
        int idx = MapTile.localIndex(3, 4);
        int other = MapTile.localIndex(5, 4);
        tile.putChunk(idx, grass, 0, h64, 0, 7L, true);
        tile.putChunk(other, grass, 0, h70, 0, 8L, true);
        Path file = tempDir.resolve("t.0.0.umap");
        MapTile.writeFile(file, tile.snapshot());

        MapTile loaded = MapTile.readFile(file, 0, 0);
        assertFalse(loaded.isHashed(idx), "Loading a tile to draw it hashes nothing");
        assertFalse(loaded.isHashed(other));
        long expected = SurfaceData.hashCanonical(grass, 0, h64, 0, null, null, 0, null);
        assertEquals(expected, loaded.hash(idx));
        assertTrue(loaded.isHashed(idx));
        assertFalse(loaded.isHashed(other), "Only the chunk asked for");
        assertEquals(0L, loaded.hash(MapTile.localIndex(9, 9)), "Absent chunks hash to 0");

        // The same chunk again, before its hash was worked out, is no change.
        int before = loaded.version();
        assertFalse(loaded.putChunk(other, grass, 0, h70, 0, 8L, true));
        assertEquals(before, loaded.version());
        assertFalse(loaded.isDirtyDisk());
        assertEquals(
                SurfaceData.hashCanonical(grass, 0, h70, 0, null, null, 0, null),
                loaded.hash(other));

        // Copies of a snapshot hash lazily too, and an in-place change is hashed afresh.
        MapTile copy = MapTile.fromSnapshot(loaded.snapshot());
        assertFalse(copy.isHashed(idx));
        assertEquals(expected, copy.hash(idx));
        SurfaceData.Column column = new SurfaceData.Column();
        column.color = MapColor.STONE.id;
        column.height = 90;
        assertTrue(copy.updateColumn(idx, 17, column));
        copy.commitInPlaceChange(idx);
        assertFalse(copy.isHashed(idx));
        int off = copy.chunkDataOffset(idx);
        assertEquals(
                SurfaceData.hashCanonical(
                        copy.colorsArray(),
                        off,
                        copy.heightsArray(),
                        off,
                        copy.blockWordsCopy(),
                        copy.columnWordsCopy(),
                        off,
                        copy.layersOf(idx)),
                copy.hash(idx));
        assertNotEquals(expected, copy.hash(idx));
    }

    @Test
    void revisionsFollowChangesButNotReloads() throws Exception {
        String dim = "minecraft:overworld";
        byte[] grass = solidColors(MapColor.GRASS);
        byte[] stone = solidColors(MapColor.STONE);
        short[] h64 = flatHeights((short) 64);
        try (MapTileStore store =
                new MapTileStore(
                        tempDir,
                        "singleplayer:/tmp/revisions",
                        4L * 1024 * 1024,
                        msg -> fail(msg))) {
            MapTileStore.TileKey key = new MapTileStore.TileKey(dim, 0, 0, 0);
            store.putChunk(dim, 5, 5, grass, 0, h64, 0, 1L);
            // The first chunk waits for the store to find the tile is not saved yet.
            awaitTile(store, dim, 0, 0);
            long first = store.revision(key);
            long edge = store.edgeRevision(dim, 0, 0);
            assertEquals(first, store.revision(key), "Asking again changes nothing");

            // The same chunk again is no change; an inner chunk changes the tile, not its edges.
            store.putChunk(dim, 5, 5, grass, 0, h64, 0, 1L);
            assertEquals(first, store.revision(key));
            store.putChunk(dim, 5, 5, stone, 0, h64, 0, 2L);
            long second = store.revision(key);
            assertNotEquals(first, second);
            assertEquals(edge, store.edgeRevision(dim, 0, 0));
            // A chunk on its edge changes both.
            store.putChunk(dim, 31, 7, stone, 0, h64, 0, 3L);
            long third = store.revision(key);
            assertNotEquals(second, third);
            assertEquals(third, store.edgeRevision(dim, 0, 0));

            // Dropped from RAM and read again, it holds what it did: same revision.
            store.saveDirtyAsync(Integer.MAX_VALUE);
            for (int i = 1; i <= 200 && store.peekLoadedTile(dim, 0, 0) != null; i++) {
                store.advanceEpoch();
                store.advanceEpoch();
                store.putChunk(dim, i * 32, 64, grass, 0, h64, 0, 1L);
                awaitTile(store, dim, i, 2);
            }
            assertNull(store.peekLoadedTile(dim, 0, 0), "evicted");
            store.flush();
            MapTile reloaded = awaitTile(store, dim, 0, 0);
            assertEquals(third, store.revision(key));

            // Changed while it was away (a chunk stashed while it loads): a new revision.
            for (int i = 201; i <= 400 && store.peekLoadedTile(dim, 0, 0) != null; i++) {
                store.advanceEpoch();
                store.advanceEpoch();
                store.putChunk(dim, i * 32, 64, grass, 0, h64, 0, 1L);
                awaitTile(store, dim, i, 2);
            }
            assertNull(store.peekLoadedTile(dim, 0, 0), "evicted again");
            store.flush();
            store.putChunk(dim, 6, 6, stone, 0, h64, 0, 4L);
            assertNotNull(reloaded);
            awaitTile(store, dim, 0, 0);
            assertNotEquals(third, store.revision(key));

            // Redrawn zoomed-out images change; a new palette changes them all.
            MapTileStore.TileKey lod = new MapTileStore.TileKey(dim, 1, 0, 0);
            long lodBefore = store.revision(lod);
            store.flush();
            store.drainCompleted();
            long lodAfter = store.revision(lod);
            assertNotEquals(lodBefore, lodAfter);
            assertEquals(lodAfter, store.revision(lod));
            store.setLodSignature(0x5151);
            assertNotEquals(lodAfter, store.revision(lod));
        }
    }

    @Test
    void aTileChangedRightAfterItIsReadAgainGetsANewRevision() throws Exception {
        String dim = "minecraft:overworld";
        byte[] grass = solidColors(MapColor.GRASS);
        byte[] stone = solidColors(MapColor.STONE);
        short[] h64 = flatHeights((short) 64);
        try (MapTileStore store =
                new MapTileStore(
                        tempDir,
                        "singleplayer:/tmp/revisions-reread",
                        4L * 1024 * 1024,
                        msg -> fail(msg))) {
            MapTileStore.TileKey key = new MapTileStore.TileKey(dim, 0, 0, 0);
            store.putChunk(dim, 5, 5, grass, 0, h64, 0, 1L);
            awaitTile(store, dim, 0, 0);
            long drawn = store.revision(key);
            long drawnEdge = store.edgeRevision(dim, 0, 0);

            store.saveDirtyAsync(Integer.MAX_VALUE);
            for (int i = 1; i <= 200 && store.peekLoadedTile(dim, 0, 0) != null; i++) {
                store.advanceEpoch();
                store.advanceEpoch();
                store.putChunk(dim, i * 32, 64, grass, 0, h64, 0, 1L);
                awaitTile(store, dim, i, 2);
            }
            assertNull(store.peekLoadedTile(dim, 0, 0), "evicted");
            store.flush();

            // Read again with nothing waiting on it, then changed before anyone asks its revision.
            assertNotNull(awaitTile(store, dim, 0, 0));
            store.putChunk(dim, 31, 7, stone, 0, h64, 0, 2L);
            assertNotEquals(drawn, store.revision(key), "the change is not taken as the reload");
            assertNotEquals(drawnEdge, store.edgeRevision(dim, 0, 0));
        }
    }

    @Test
    void viewReadsGoNearestFirstAndAreDroppedOnceOutOfView() throws Exception {
        String dim = "minecraft:overworld";
        byte[] grass = solidColors(MapColor.GRASS);
        short[] h64 = flatHeights((short) 64);
        String world = "singleplayer:/tmp/view-reads";
        try (MapTileStore store =
                new MapTileStore(tempDir, world, 64L * 1024 * 1024, msg -> fail(msg))) {
            for (int tx = 0; tx < 4; tx++)
                store.putChunk(dim, tx * 32 + 40 * 32, 0, grass, 0, h64, 0, 1L);
            store.putChunk(dim, 0, 0, grass, 0, h64, 0, 1L);
            store.flush();
        }
        try (MapTileStore store =
                new MapTileStore(tempDir, world, 64L * 1024 * 1024, msg -> fail(msg))) {
            // A view around tile (0, 0): tiles far east of it are not read, only skipped.
            store.setViewport(new MapTileStore.Viewport(dim, 256, 256, 600, 400));
            for (int tx = 40; tx < 44; tx++) store.requestViewTileAsync(dim, 0, tx, 0);
            store.requestViewTileAsync(dim, 0, 0, 0);
            long deadline = System.nanoTime() + 5_000_000_000L;
            while ((store.isLoading(dim, 0, 0, 0) || store.isLoading(dim, 0, 40, 0))
                    && System.nanoTime() < deadline) {
                store.drainCompleted();
                Thread.sleep(2);
            }
            assertNotNull(store.getLoadedTile(dim, 0, 0), "in view: read");
            for (int tx = 40; tx < 44; tx++) {
                assertNull(store.peekLoadedTile(dim, tx, 0), "out of view: not read");
                assertFalse(store.isLoading(dim, 0, tx, 0));
                assertFalse(store.isKnownMissing(dim, 0, tx, 0), "nor taken as missing");
            }
            // Moving the view away drops what it asked for and has not read yet.
            store.setViewport(new MapTileStore.Viewport(dim, 100_000, 100_000, 600, 400));
            assertEquals(0, store.queuedReads());

            // Reads asked for anything else, and those chunks wait on, are never dropped.
            store.requestTileAsync(dim, 0, 41, 0);
            store.putChunk(dim, 42 * 32 + 3, 5, grass, 0, h64, 0, 2L);
            assertNotNull(awaitTile(store, dim, 41, 0));
            MapTile merged = awaitTile(store, dim, 42, 0);
            assertNotNull(merged);
            assertEquals(1L, merged.stamp(MapTile.localIndex(42 * 32, 0)), "saved chunk kept");
            assertEquals(2L, merged.stamp(MapTile.localIndex(42 * 32 + 3, 5)), "new chunk merged");
            store.setViewport(null);
        }
    }

    @Test
    void viewsRankTilesFromTheirCenterOut() {
        String dim = "minecraft:overworld";
        // 1024 x 512 blocks around (0, 0), zooming towards (5000, 0).
        MapTileStore.Viewport view =
                new MapTileStore.Viewport(dim, 0, 0, 512, 256, 5000, 0, 512, 256);
        double center = view.distance(new MapTileStore.TileKey(dim, 0, 0, 0));
        double near = view.distance(new MapTileStore.TileKey(dim, 0, 1, 0));
        double edge = view.distance(new MapTileStore.TileKey(dim, 0, -3, 0));
        assertEquals(0.0, center, "the tile at the center first");
        assertTrue(near > center && edge > near, near + " then " + edge);
        assertEquals(0.0, view.distance(new MapTileStore.TileKey(dim, 3, 0, 0)), "coarse: center");
        assertEquals(-1.0, view.distance(new MapTileStore.TileKey(dim, 0, 0, 3)), "out of view");
        assertEquals(
                -1.0, view.distance(new MapTileStore.TileKey("minecraft:the_nether", 0, 0, 0)));
        // One tile beyond the view, for panning ahead, still counts.
        assertTrue(view.distance(new MapTileStore.TileKey(dim, 0, 2, 0)) > 0);
        // The area the zoom ends on counts too.
        assertEquals(0.0, view.distance(new MapTileStore.TileKey(dim, 0, 9, 0)));

        // Zoomed out, finer levels below minLevel are excluded while coarser levels remain valid.
        MapTileStore.Viewport zoomedOut =
                new MapTileStore.Viewport(dim, 0, 0, 8192, 8192, 0, 0, 8192, 8192, 3);
        assertEquals(-1.0, zoomedOut.distance(new MapTileStore.TileKey(dim, 0, 0, 0)));
        assertEquals(-1.0, zoomedOut.distance(new MapTileStore.TileKey(dim, 2, 0, 0)));
        assertEquals(0.0, zoomedOut.distance(new MapTileStore.TileKey(dim, 3, 0, 0)));
        assertEquals(0.0, zoomedOut.distance(new MapTileStore.TileKey(dim, 4, 0, 0)));
    }

    @Test
    void zoomingOutDropsQueuedFinerViewReadsAtTheCenter() throws Exception {
        String dim = "minecraft:overworld";
        byte[] grass = solidColors(MapColor.GRASS);
        short[] h64 = flatHeights((short) 64);
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(1, 1));
        SurfaceNames.Blocks testBlocks =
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
        SurfaceNames.Biomes named = MalformedMapDataTest.biomes("minecraft:plains", 1);
        String world = "singleplayer:/tmp/zoom-out-drops-fine";
        try (MapTileStore store =
                new MapTileStore(
                        tempDir, world, 64L * 1024 * 1024, msg -> fail(msg), testBlocks, named)) {
            for (int tx = 0; tx < 4; tx++) {
                store.putChunk(dim, tx * 32, 0, grass, 0, h64, 0, blocks, null, 0, null, 1L);
            }
            store.flush();
        }
        var reading = new java.util.concurrent.CountDownLatch(2);
        var release = new java.util.concurrent.CountDownLatch(1);
        SurfaceNames.Biomes held =
                new SurfaceNames.Biomes() {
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
        try (MapTileStore store =
                new MapTileStore(
                        tempDir, world, 64L * 1024 * 1024, msg -> fail(msg), testBlocks, held)) {
            try {
                // Hold both reader threads so subsequent reads wait in readQueue.
                store.requestTileAsync(dim, 0, 0, 0);
                store.requestTileAsync(dim, 0, 1, 0);
                assertTrue(reading.await(5, java.util.concurrent.TimeUnit.SECONDS));

                // Queue level-0 view reads at the center, plus a background read and a LOD-3 read.
                store.setViewport(new MapTileStore.Viewport(dim, 1280, 256, 2000, 2000));
                store.requestViewTileAsync(dim, 0, 2, 0);
                store.requestTileAsync(dim, 0, 3, 0);
                store.requestViewTileAsync(dim, 3, 0, 0);
                assertEquals(3, store.queuedReads());

                // Zoom out to level 3 over the exact same center: level-0 view read must be dropped
                // while the background level-0 read and level-3 view read remain queued.
                store.setViewport(
                        new MapTileStore.Viewport(
                                dim, 1280, 256, 8192, 8192, 1280, 256, 8192, 8192, 3));
                assertEquals(2, store.queuedReads());
                assertFalse(store.isLoading(dim, 0, 2, 0), "finer view read dropped");
                assertTrue(store.isLoading(dim, 0, 3, 0), "background read kept");
                assertTrue(store.isLoading(dim, 3, 0, 0), "target-level read kept");
            } finally {
                release.countDown();
            }
            store.setViewport(null);
        }
    }

    private static MapTile awaitTile(MapTileStore store, String dim, int tx, int tz)
            throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        MapTile tile;
        while ((tile = store.getLoadedTile(dim, tx, tz)) == null && System.nanoTime() < deadline) {
            store.requestTileAsync(dim, 0, tx, tz);
            store.drainCompleted();
            Thread.sleep(2);
        }
        return tile;
    }

    @Test
    void storeSeparatesDimensionsPropagatesLodsAndReloadsAfterEviction() throws Exception {
        String world = "singleplayer:/tmp/test-world";
        byte[] grass = solidColors(MapColor.GRASS);
        byte[] netherrack = solidColors(MapColor.NETHER);
        short[] h64 = flatHeights((short) 64);
        short[] h127 = flatHeights((short) 127);

        // Use a small 4 MiB cap and fill enough tiles + LODs to force eviction.
        try (MapTileStore store =
                new MapTileStore(
                        tempDir, world, 4L * 1024 * 1024, msg -> fail("Unexpected: " + msg))) {
            store.putChunk("minecraft:overworld", 0, 0, grass, 0, h64, 0, 111L);
            store.putChunk("minecraft:the_nether", 0, 0, netherrack, 0, h127, 0, 222L);
            store.putChunk("minecraft:overworld", 1, 0, grass, 0, h64, 0, 333L);
            store.removeChunk("minecraft:overworld", 1, 0);
            store.removeChunk("minecraft:overworld", 2, 0);
            store.flush();

            assertTrue(store.knownDimensions().contains("minecraft:overworld"));
            assertTrue(store.knownDimensions().contains("minecraft:the_nether"));
            assertTrue(Files.isRegularFile(store.tilePath("minecraft:overworld", 0, 0)));
            assertTrue(Files.isRegularFile(store.tilePath("minecraft:the_nether", 0, 0)));
            for (int lod = 1; lod <= MapTileStore.MAX_LOD; lod++) {
                assertTrue(
                        Files.isRegularFile(store.lodPath("minecraft:overworld", lod, 0, 0)),
                        "Missing LOD" + lod + " file");
            }
        }

        // Reopen in a fresh store instance (empty RAM) and verify async load & dimension isolation.
        try (MapTileStore reopened =
                new MapTileStore(
                        tempDir, world, 4L * 1024 * 1024, msg -> fail("Unexpected: " + msg))) {
            assertTrue(reopened.knownDimensions().contains("minecraft:overworld"));
            assertTrue(reopened.knownDimensions().contains("minecraft:the_nether"));

            reopened.requestTileAsync("minecraft:overworld", 0, 0, 0);
            reopened.requestTileAsync("minecraft:the_nether", 0, 0, 0);
            reopened.requestTileAsync("minecraft:overworld", 1, 0, 0);

            long deadline = System.nanoTime() + 5_000_000_000L;
            while ((reopened.getLoadedTile("minecraft:overworld", 0, 0) == null
                            || reopened.getLoadedTile("minecraft:the_nether", 0, 0) == null
                            || reopened.getLoadedLod("minecraft:overworld", 1, 0, 0) == null)
                    && System.nanoTime() < deadline) {
                reopened.drainCompleted();
                Thread.sleep(5);
            }

            MapTile ow = reopened.getLoadedTile("minecraft:overworld", 0, 0);
            MapTile nether = reopened.getLoadedTile("minecraft:the_nether", 0, 0);
            MapTileStore.LodTile lod1 = reopened.getLoadedLod("minecraft:overworld", 1, 0, 0);
            assertNotNull(ow);
            assertNotNull(nether);
            assertNotNull(lod1);
            assertEquals(111L, ow.stamp(MapTile.localIndex(0, 0)));
            assertEquals(SurfaceData.STATUS_ABSENT, ow.status(MapTile.localIndex(1, 0)));
            assertEquals(SurfaceData.STATUS_ABSENT, ow.status(MapTile.localIndex(2, 0)));
            assertEquals(222L, nether.stamp(MapTile.localIndex(0, 0)));
            // Read back from disk: its colors as near as the JPEG keeps them.
            LodImagesTest.assertSameLook(unlit(MapColor.GRASS), lod1.argb[0], "lod1");
            assertEquals(0, lod1.argb[511 * 512 + 511]);
        }
    }

    @Test
    void zoomedOutLevelsKnowWhatTheyMissAndCatchUpWhenAsked() throws Exception {
        String dim = "minecraft:overworld";
        byte[] grass = solidColors(MapColor.GRASS);
        short[] h64 = flatHeights((short) 64);
        try (MapTileStore store =
                new MapTileStore(
                        tempDir,
                        "singleplayer:/tmp/lod-world",
                        16L * 1024 * 1024,
                        msg -> fail("Unexpected: " + msg))) {
            assertFalse(store.hasPendingLodWork());
            store.putChunk(dim, 3, 5, grass, 0, h64, 0, 1L);
            MapTileStore.TileKey changed = new MapTileStore.TileKey(dim, 0, 0, 0);
            // Every level above the changed tile misses it; others and other dimensions do not.
            assertTrue(store.hasPendingLodWork());
            assertEquals(List.of(changed), store.staleUnder(dim, 1, 0, 0));
            assertEquals(List.of(changed), store.staleUnder(dim, 3, 0, 0));
            assertTrue(store.staleUnder(dim, 1, 1, 0).isEmpty());
            assertTrue(store.staleUnder("minecraft:the_nether", 1, 0, 0).isEmpty());

            // Asked (as a zoomed-out map keeps doing), the levels catch up without the usual
            // delay, once the tile the chunk went into has loaded.
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (store.hasPendingLodWork() && System.nanoTime() < deadline) {
                store.drainCompleted();
                store.rebuildLodsSoon(32);
                Thread.sleep(5);
            }
            assertFalse(store.hasPendingLodWork());
            assertTrue(store.staleUnder(dim, 1, 0, 0).isEmpty());
            store.requestTileAsync(dim, 1, 0, 0);
            while (store.getLoadedLod(dim, 1, 0, 0) == null && System.nanoTime() < deadline) {
                store.drainCompleted();
                Thread.sleep(5);
            }
            MapTileStore.LodTile lod1 = store.getLoadedLod(dim, 1, 0, 0);
            assertNotNull(lod1);
            // Chunk (3, 5) covers level-1 pixels 24-31 across and 40-47 down.
            LodImagesTest.assertSameLook(
                    unlit(MapColor.GRASS), lod1.argb[44 * MapTile.TILE_PIXELS + 28], "lod1");
        }
    }

    @Test
    void dimensionFolderNamesStayInsideTheWorldFolderAndNeverCollide() {
        // Existing maps of plain identifiers keep their folders.
        assertEquals(
                "minecraft__overworld", MapTileStore.dimensionFolderName("minecraft:overworld"));
        assertEquals(
                "minecraft__the_nether", MapTileStore.dimensionFolderName("minecraft:the_nether"));
        assertEquals("mod-x__sky.v2", MapTileStore.dimensionFolderName("mod-x:sky.v2"));

        Path world = tempDir.resolve("world");
        List<String> odd =
                List.of(
                        "",
                        ".",
                        "..",
                        "a_:b",
                        "a:_b",
                        "a__b",
                        "a:b",
                        "con",
                        "nul.x",
                        "com1",
                        "end.",
                        "../../escape",
                        "Mixed:Case",
                        "x".repeat(300),
                        "x".repeat(300) + "y");
        Set<String> names = new HashSet<>();
        for (String dimension : odd) {
            String name = MapTileStore.dimensionFolderName(dimension);
            assertTrue(names.add(name), "collision for " + dimension + ": " + name);
            assertTrue(name.length() <= 80, name);
            assertFalse(name.endsWith("."), name);
            assertFalse(name.contains("/") || name.contains("\\"), name);
            assertNotEquals("con", name.split("\\.")[0]);
            assertNotEquals("nul", name.split("\\.")[0]);
            assertNotEquals("com1", name.split("\\.")[0]);
            assertEquals(world, world.resolve(name).normalize().getParent(), name);
            assertEquals(name, MapTileStore.dimensionFolderName(dimension));
        }
        assertEquals("a__b", MapTileStore.dimensionFolderName("a:b"));
    }

    @Test
    void lruEvictionFlushesDirtyTilesAndEnforcesMemoryCap() throws Exception {
        String world = "server:example.test:25565";
        byte[] grass = solidColors(MapColor.GRASS);
        short[] h64 = flatHeights((short) 64);

        try (MapTileStore store =
                new MapTileStore(
                        tempDir, world, 4L * 1024 * 1024, msg -> fail("Unexpected: " + msg))) {
            // Write 10 tiles with 256 chunks each (~216 KiB each, plus LODs of 1 MiB each -> > 4
            // MiB)
            for (int tx = 0; tx < 10; tx++) {
                for (int i = 0; i < 256; i++) {
                    store.putChunk(
                            "minecraft:overworld",
                            tx * 32 + (i & 31),
                            i >>> 5,
                            grass,
                            0,
                            h64,
                            0,
                            tx + 1);
                }
                store.saveDirtyAsync(1);
                store.drainCompleted();
            }
            assertTrue(
                    store.usedBytes() <= store.maxBytes(),
                    "RAM cache exceeded cap: " + store.usedBytes() + " > " + store.maxBytes());
            store.flush();
            // Every tile must exist on disk even if evicted from RAM.
            for (int tx = 0; tx < 10; tx++) {
                assertTrue(
                        Files.isRegularFile(store.tilePath("minecraft:overworld", tx, 0)),
                        "Evicted tile " + tx + " was not saved to disk");
            }
        }
    }

    @Test
    void lodRebuildIsBatchedAndMatchesChildren() throws Exception {
        byte[] grass = solidColors(MapColor.GRASS);
        short[] h64 = flatHeights((short) 64);
        try (MapTileStore store =
                new MapTileStore(tempDir, "lod-world", 64L * 1024 * 1024, msg -> fail(msg))) {
            // Four sibling tiles share every LOD parent.
            for (int tx = 0; tx < 2; tx++) {
                for (int tz = 0; tz < 2; tz++) {
                    store.putChunk("minecraft:overworld", tx * 32, tz * 32, grass, 0, h64, 0, 1L);
                }
            }
            store.flush();
            assertEquals(0, store.pendingLodTiles());
            for (int level = 1; level <= MapTileStore.MAX_LOD; level++) {
                assertTrue(Files.isRegularFile(store.lodPath("minecraft:overworld", level, 0, 0)));
            }
            int[] lod1 =
                    MapTile.readLodFile(store.lodPath("minecraft:overworld", 1, 0, 0), 1, 0, 0);
            int grassArgb = unlit(MapColor.GRASS);
            // Chunk (0,0) of each child lands in its own quadrant of the parent.
            LodImagesTest.assertSameLook(grassArgb, lod1[0], "north-west child");
            LodImagesTest.assertSameLook(grassArgb, lod1[256], "north-east child");
            LodImagesTest.assertSameLook(grassArgb, lod1[256 * 512], "south-west child");
            LodImagesTest.assertSameLook(grassArgb, lod1[256 * 512 + 256], "south-east child");
            assertEquals(0, lod1[100 * 512 + 100]);
        }
    }

    @Test
    void unchangedQuadrantsKeepTheirColorsThroughManyRebuilds() throws Exception {
        // Thin lines over empty columns, as glass over the void draws: the worst case for the
        // JPEG the zoomed-out images keep their colors in.
        MapColor[] lines = {
            MapColor.SNOW, MapColor.COLOR_YELLOW, MapColor.COLOR_LIGHT_GREEN, MapColor.COLOR_PURPLE
        };
        short[] h64 = flatHeights((short) 64);
        String dim = "minecraft:overworld";
        try (MapTileStore store =
                new MapTileStore(tempDir, "glass-world", 64L * 1024 * 1024, msg -> fail(msg))) {
            for (int cx = 0; cx < 8; cx++) {
                for (int cz = 0; cz < 8; cz++) {
                    byte[] colors = new byte[SurfaceData.COLUMNS];
                    byte line = lines[(cx + cz) & 3].getPackedId(MapColor.Brightness.NORMAL);
                    for (int i = 0; i < 16; i++) {
                        colors[i] = line; // the chunk's north row
                        colors[i << 4] = line; // its west column
                    }
                    store.putChunk(dim, cx, cz, colors, 0, h64, 0, 1L);
                }
            }
            store.flush();
            int[] first = MapTile.readLodFile(store.lodPath(dim, 1, 0, 0), 1, 0, 0);
            // Changes to the tile beside it, each redrawing the parent they share.
            for (int i = 0; i < 40; i++) {
                MapColor color = (i & 1) == 0 ? MapColor.GRASS : MapColor.STONE;
                store.putChunk(dim, 32, 0, solidColors(color), 0, h64, 0, 2L + i);
                store.flush();
            }
            int[] last = MapTile.readLodFile(store.lodPath(dim, 1, 0, 0), 1, 0, 0);
            for (int y = 0; y < 64; y++) {
                for (int x = 0; x < 64; x++) {
                    int i = y * 512 + x;
                    LodImagesTest.assertSameLook(first[i], last[i], 2, "pixel " + x + "," + y);
                }
            }
        }
    }

    @Test
    void pinnedTilesSurviveEvictionUntilTheyLeaveTheFrame() throws Exception {
        byte[] grass = solidColors(MapColor.GRASS);
        short[] h64 = flatHeights((short) 64);
        try (MapTileStore store =
                new MapTileStore(tempDir, "pin-world", 4L * 1024 * 1024, msg -> fail(msg))) {
            // Create 10 tiles of ~800 KiB each (far above the 4 MiB cap).
            for (int tx = 0; tx < 10; tx++) {
                for (int i = 0; i < 1024; i++) {
                    store.putChunk(
                            "minecraft:overworld",
                            tx * 32 + (i & 31),
                            i >>> 5,
                            grass,
                            0,
                            h64,
                            0,
                            1L);
                }
            }
            store.flush();
            // A frame that draws all 10 tiles: load them and touch them every frame.
            for (int tx = 0; tx < 10; tx++) store.requestTileAsync("minecraft:overworld", 0, tx, 0);
            long deadline = System.nanoTime() + 5_000_000_000L;
            int resident = 0;
            while (resident < 10 && System.nanoTime() < deadline) {
                store.advanceEpoch();
                store.drainCompleted();
                resident = 0;
                for (int tx = 0; tx < 10; tx++) {
                    if (store.getLoadedTile("minecraft:overworld", tx, 0) != null) {
                        resident++;
                    } else {
                        store.requestTileAsync("minecraft:overworld", 0, tx, 0);
                    }
                }
                Thread.sleep(2);
            }
            assertEquals(10, resident, "Visible tiles must all stay resident while drawn");
            assertTrue(store.usedBytes() > store.maxBytes());
            assertTrue(store.usedBytes() <= store.maxBytes() + store.pinnedBytes());

            // Once the frame stops drawing them, the next insertion shrinks back under the cap.
            store.advanceEpoch();
            store.advanceEpoch();
            store.putChunk("minecraft:overworld", 0, 0, grass, 0, h64, 0, 2L);
            assertTrue(store.usedBytes() <= store.maxBytes() + store.pinnedBytes());
            assertTrue(store.usedBytes() <= store.maxBytes() + 1024 * 1024);
        }
    }

    @Test
    void removedChunksHideStaleSlotData() {
        MapTile tile = new MapTile(0, 0);
        int idx = MapTile.localIndex(3, 4);
        tile.putChunk(idx, solidColors(MapColor.GRASS), 0, flatHeights((short) 72), 0, 1L, true);
        assertEquals(72, tile.heightAt(idx, 5, 5));
        assertTrue(tile.chunkDataOffset(idx) >= 0);

        assertTrue(tile.removeChunk(idx, true));
        assertEquals(SurfaceData.NO_HEIGHT, tile.heightAt(idx, 5, 5));
        assertEquals(0, tile.colorAt(idx, 5, 5));
        assertEquals(-1, tile.chunkDataOffset(idx));
    }

    @Test
    void layersShortOfWhatTheColumnsCountAreRefusedWhetherOrNotTheTileIsLoaded() throws Exception {
        byte[] grass = solidColors(MapColor.GRASS);
        short[] h64 = flatHeights((short) 64);
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] columns = new int[SurfaceData.COLUMNS];
        columns[0] = SurfaceData.packColumn(2, 0);
        int[] shortLayers = {SurfaceData.packLayer(1, 1)};
        try (MapTileStore store =
                new MapTileStore(tempDir, "test", 1L << 24, msg -> fail("Unexpected: " + msg))) {
            // Before the tile is read: kept aside for the reader thread.
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            store.putChunk(
                                    "minecraft:overworld",
                                    0,
                                    0,
                                    grass,
                                    0,
                                    h64,
                                    0,
                                    blocks,
                                    columns,
                                    0,
                                    shortLayers,
                                    1L));
            // Once the tile is in memory.
            int[] noColumns = new int[SurfaceData.COLUMNS];
            store.putChunk(
                    "minecraft:overworld",
                    1,
                    0,
                    grass,
                    0,
                    h64,
                    0,
                    blocks,
                    noColumns,
                    0,
                    SurfaceData.NO_LAYERS,
                    1L);
            store.flush();
            assertNotNull(store.getLoadedTile("minecraft:overworld", 0, 0));
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            store.putChunk(
                                    "minecraft:overworld",
                                    2,
                                    0,
                                    grass,
                                    0,
                                    h64,
                                    0,
                                    blocks,
                                    columns,
                                    0,
                                    shortLayers,
                                    1L));
        }
    }

    @Test
    void forgottenChunksLeaveTheStoreItsFileAndItsZoomedOutLevels() throws Exception {
        String dim = "minecraft:overworld";
        byte[] grass = solidColors(MapColor.GRASS);
        short[] h64 = flatHeights((short) 64);
        int forgotten = MapTile.localIndex(3, 5);
        int kept = MapTile.localIndex(4, 5);
        try (MapTileStore store =
                new MapTileStore(tempDir, "forget", 1L << 24, msg -> fail("Unexpected: " + msg))) {
            store.putChunk(dim, 3, 5, grass, 0, h64, 0, 1L);
            store.putChunk(dim, 4, 5, grass, 0, h64, 0, 1L);
            store.flush();
            Path file = store.tilePath(dim, 0, 0);
            assertEquals(
                    SurfaceData.STATUS_PRESENT, MapTile.readFile(file, 0, 0).status(forgotten));
            assertTrue(store.staleUnder(dim, 1, 0, 0).isEmpty());

            store.removeChunk(dim, 3, 5);
            MapTile tile = store.getLoadedTile(dim, 0, 0);
            assertEquals(SurfaceData.STATUS_ABSENT, tile.status(forgotten));
            assertEquals(SurfaceData.NO_HEIGHT, tile.heightAt(forgotten, 5, 5));
            assertEquals(
                    List.of(new MapTileStore.TileKey(dim, 0, 0, 0)),
                    store.staleUnder(dim, 1, 0, 0),
                    "The zoomed-out levels are drawn again without it");
            store.flush();
            MapTile saved = MapTile.readFile(file, 0, 0);
            assertEquals(SurfaceData.STATUS_ABSENT, saved.status(forgotten), "Gone from the file");
            assertEquals(SurfaceData.STATUS_PRESENT, saved.status(kept));

            // A fill brings it back.
            store.putChunk(dim, 3, 5, grass, 0, h64, 0, 2L);
            assertEquals(SurfaceData.STATUS_PRESENT, tile.status(forgotten));
        }
    }

    /** A map color as drawn images keep it: at its normal shade, with no block light on it. */
    private static int unlit(MapColor color) {
        return SurfaceData.lightAlpha(0) << 24
                | (color.calculateARGBColor(MapColor.Brightness.NORMAL) & 0xFFFFFF);
    }
}
