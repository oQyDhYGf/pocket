package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Saved map tiles survive unreadable files, failed writes and lost LOD parents. */
final class MapTileStoreRecoveryTest {
    private static final String DIM = "minecraft:overworld";
    private static final long CAP = 4L * 1024 * 1024;
    private static final byte[] GRASS = solid(MapColor.GRASS);
    private static final byte[] STONE = solid(MapColor.STONE);
    private static final short[] H64 = flat((short) 64);

    @TempDir Path tempDir;
    private final List<String> warnings = new CopyOnWriteArrayList<>();

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static byte[] solid(MapColor color) {
        byte[] colors = new byte[SurfaceData.COLUMNS];
        Arrays.fill(colors, color.getPackedId(MapColor.Brightness.NORMAL));
        return colors;
    }

    private static short[] flat(short y) {
        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, y);
        return heights;
    }

    private MapTileStore open(String world) {
        return new MapTileStore(tempDir, world, CAP, warnings::add);
    }

    private static MapTile awaitTile(MapTileStore store, int tx, int tz)
            throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        MapTile tile;
        while ((tile = store.getLoadedTile(DIM, tx, tz)) == null && System.nanoTime() < deadline) {
            store.requestTileAsync(DIM, 0, tx, tz);
            store.drainCompleted();
            Thread.sleep(2);
        }
        return tile;
    }

    private static List<Path> backups(Path file) throws IOException {
        try (Stream<Path> siblings = Files.list(file.getParent())) {
            return siblings.filter(
                            p ->
                                    p.getFileName()
                                            .toString()
                                            .startsWith(file.getFileName() + ".broken-"))
                    .toList();
        }
    }

    @Test
    void chunksPutIntoASavedTileThatIsNotLoadedKeepTheSavedChunks() throws Exception {
        try (MapTileStore store = open("merge")) {
            store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, 1L);
            store.putChunk(DIM, 0, 3, GRASS, 0, H64, 0, 3L);
            store.flush();
        }
        try (MapTileStore store = open("merge")) {
            store.putChunk(DIM, 1, 0, STONE, 0, H64, 0, 2L);
            store.removeChunk(DIM, 0, 3);
            store.flush();
            MapTile saved = MapTile.readFile(store.tilePath(DIM, 0, 0), 0, 0);
            assertEquals(1L, saved.stamp(MapTile.localIndex(0, 0)));
            assertEquals(2L, saved.stamp(MapTile.localIndex(1, 0)));
            assertEquals(SurfaceData.STATUS_ABSENT, saved.status(MapTile.localIndex(0, 3)));
        }
        assertEquals(List.of(), warnings);
    }

    @Test
    void dimensionListFailuresAreReported() throws Exception {
        Path index = MapTileStore.worldDirectory(tempDir, "index").resolve("dimensions.txt");
        Files.createDirectories(index.getParent());
        Files.write(index, new byte[] {(byte) 0xFF, (byte) 0xFE, 'x'});
        try (MapTileStore store = open("index")) {
            assertEquals(1, warnings.size(), warnings.toString());
            assertTrue(warnings.getFirst().contains("dimension list"), warnings.toString());

            // A directory in the index's place makes saving it fail.
            Files.delete(index);
            Files.createDirectories(index.resolve("blocker"));
            store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, 1L);
            store.flush();
        }
        assertEquals(2, warnings.size(), warnings.toString());
        assertTrue(warnings.get(1).contains("dimension list"), warnings.toString());
    }

    @Test
    void failedDimensionListWriteIsRetried() throws Exception {
        Path index = MapTileStore.worldDirectory(tempDir, "index-retry").resolve("dimensions.txt");
        try (MapTileStore store = open("index-retry")) {
            // A directory in the index's place makes saving it fail.
            Path blocker = index.resolve("blocker");
            Files.createDirectories(blocker);
            store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, 1L);
            store.flush();
            store.flush();
            assertEquals(1, warnings.size(), warnings.toString());

            Files.delete(blocker);
            Files.delete(index);
            store.flush();
            assertEquals(List.of(DIM), Files.readAllLines(index));
        }
    }

    @Test
    void unreadableTileIsBackedUpBeforeItIsReplaced() throws Exception {
        try (MapTileStore store = open("broken")) {
            Path file = store.tilePath(DIM, 0, 0);
            Files.createDirectories(file.getParent());
            byte[] garbage = "not a map tile".getBytes();
            Files.write(file, garbage);

            store.putChunk(DIM, 5, 5, GRASS, 0, H64, 0, 3L);
            store.flush();
            store.putChunk(DIM, 6, 5, GRASS, 0, H64, 0, 4L);
            store.flush();

            List<Path> backups = backups(file);
            assertEquals(1, backups.size());
            assertArrayEquals(garbage, Files.readAllBytes(backups.get(0)));
            MapTile saved = MapTile.readFile(file, 0, 0);
            assertEquals(3L, saved.stamp(MapTile.localIndex(5, 5)));
            assertEquals(4L, saved.stamp(MapTile.localIndex(6, 5)));
            assertFalse(store.isLoading(DIM, 0, 0, 0));
        }
        assertEquals(1, warnings.size(), warnings.toString());
    }

    @Test
    void tileThatFailsToDecodeDoesNotWedgeLoading() throws Exception {
        int stone = Block.getId(Blocks.STONE.defaultBlockState());
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(stone, 1));
        SurfaceNames.Biomes named = MalformedMapDataTest.biomes("minecraft:plains", 1);
        try (MapTileStore store =
                new MapTileStore(
                        tempDir, "decode", CAP, warnings::add, SurfaceNames.CURRENT, named)) {
            store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, blocks, null, 0, null, 1L);
            store.flush();
        }
        // A biome lookup that throws stands in for any unchecked failure while decoding.
        SurfaceNames.Biomes throwing =
                new SurfaceNames.Biomes() {
                    @Override
                    public int id(String name) {
                        throw new IllegalStateException("registry unavailable");
                    }

                    @Override
                    public String name(int id) {
                        return null;
                    }
                };
        try (MapTileStore store =
                new MapTileStore(
                        tempDir, "decode", CAP, warnings::add, SurfaceNames.CURRENT, throwing)) {
            store.requestTileAsync(DIM, 0, 0, 0);
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (store.isLoading(DIM, 0, 0, 0) && System.nanoTime() < deadline) {
                store.drainCompleted();
                Thread.sleep(2);
            }
            assertFalse(store.isLoading(DIM, 0, 0, 0));
            assertEquals(1, backups(store.tilePath(DIM, 0, 0)).size());
            store.putChunk(DIM, 1, 0, GRASS, 0, H64, 0, 2L);
            assertNotNull(store.getLoadedTile(DIM, 0, 0));
        }
    }

    @Test
    void tileWhoseReadEndsInAnErrorIsNotReadOverAndOver() throws Exception {
        int stone = Block.getId(Blocks.STONE.defaultBlockState());
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(stone, 1));
        SurfaceNames.Biomes named = MalformedMapDataTest.biomes("minecraft:plains", 1);
        byte[] saved;
        try (MapTileStore store =
                new MapTileStore(
                        tempDir, "error", CAP, warnings::add, SurfaceNames.CURRENT, named)) {
            store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, blocks, null, 0, null, 1L);
            store.flush();
            saved = Files.readAllBytes(store.tilePath(DIM, 0, 0));
        }
        // Out of memory inflating the file, a codec class that does not load: not exceptions.
        SurfaceNames.Biomes failing =
                new SurfaceNames.Biomes() {
                    @Override
                    public int id(String name) {
                        throw new OutOfMemoryError("no room for the tile");
                    }

                    @Override
                    public String name(int id) {
                        return null;
                    }
                };
        try (MapTileStore store =
                new MapTileStore(
                        tempDir, "error", CAP, warnings::add, SurfaceNames.CURRENT, failing)) {
            for (int attempt = 0; attempt < 3; attempt++) {
                store.requestTileAsync(DIM, 0, 0, 0);
                long deadline = System.nanoTime() + 5_000_000_000L;
                while (store.isLoading(DIM, 0, 0, 0) && System.nanoTime() < deadline) {
                    store.drainCompleted();
                    Thread.sleep(2);
                }
                assertFalse(store.isLoading(DIM, 0, 0, 0));
            }
            assertEquals(1, warnings.size(), warnings.toString());
            // Shown as empty for this session, with the file left as it is.
            store.putChunk(DIM, 1, 0, GRASS, 0, H64, 0, 2L);
            assertNotNull(store.getLoadedTile(DIM, 0, 0));
            store.flush();
            assertArrayEquals(saved, Files.readAllBytes(store.tilePath(DIM, 0, 0)));
            assertEquals(List.of(), backups(store.tilePath(DIM, 0, 0)));
        }
    }

    @Test
    void aViewReadSomethingElseAsksForTooIsNotDroppedWithTheView() throws Exception {
        int stone = Block.getId(Blocks.STONE.defaultBlockState());
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(stone, 1));
        SurfaceNames.Biomes named = MalformedMapDataTest.biomes("minecraft:plains", 1);
        long cap = 64L * 1024 * 1024;
        try (MapTileStore store =
                new MapTileStore(
                        tempDir, "kept", cap, warnings::add, SurfaceNames.CURRENT, named)) {
            for (int tx = 0; tx < 3; tx++) {
                store.putChunk(DIM, tx * 32, 0, GRASS, 0, H64, 0, blocks, null, 0, null, 1L);
            }
            store.flush();
        }
        // Both readers are held on a tile each, so what is asked next waits to be read.
        CountDownLatch reading = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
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
                new MapTileStore(tempDir, "kept", cap, warnings::add, SurfaceNames.CURRENT, held)) {
            try {
                store.requestTileAsync(DIM, 0, 0, 0);
                store.requestTileAsync(DIM, 0, 1, 0);
                assertTrue(reading.await(5, TimeUnit.SECONDS));
                // The view asks for a tile, then something else does, then the view moves away.
                store.setViewport(new MapTileStore.Viewport(DIM, 1280, 256, 300, 200));
                store.requestViewTileAsync(DIM, 0, 2, 0);
                store.requestTileAsync(DIM, 0, 2, 0);
                store.setViewport(new MapTileStore.Viewport(DIM, 100_000, 100_000, 300, 200));
                assertEquals(1, store.queuedReads(), "still to be read");
            } finally {
                release.countDown();
            }
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (store.peekLoadedTile(DIM, 2, 0) == null && System.nanoTime() < deadline) {
                store.drainCompleted();
                Thread.sleep(2);
            }
            assertNotNull(store.peekLoadedTile(DIM, 2, 0), "read without being asked for again");
            store.setViewport(null);
        }
        assertEquals(List.of(), warnings);
    }

    @Test
    void switchingLodPalettePurgesQueuedLodReadsWithoutDuplicatingThem() throws Exception {
        int stone = Block.getId(Blocks.STONE.defaultBlockState());
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(stone, 1));
        SurfaceNames.Biomes named = MalformedMapDataTest.biomes("minecraft:plains", 1);
        long cap = 64L * 1024 * 1024;
        try (MapTileStore store =
                new MapTileStore(
                        tempDir, "lod-switch", cap, warnings::add, SurfaceNames.CURRENT, named)) {
            for (int tx = 0; tx < 2; tx++) {
                store.putChunk(DIM, tx * 32, 0, GRASS, 0, H64, 0, blocks, null, 0, null, 1L);
            }
            store.flush();
        }
        CountDownLatch reading = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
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
                        tempDir, "lod-switch", cap, warnings::add, SurfaceNames.CURRENT, held)) {
            try {
                store.requestTileAsync(DIM, 0, 0, 0);
                store.requestTileAsync(DIM, 0, 1, 0);
                assertTrue(reading.await(5, TimeUnit.SECONDS));
                // Queue a LOD read while both reader threads are occupied.
                store.requestViewTileAsync(DIM, 1, 0, 0);
                assertEquals(1, store.queuedReads());
                assertTrue(store.isLoading(DIM, 1, 0, 0));

                // Switching palette must purge the queued LOD read from both readQueue and loading.
                store.setLodSignature(SurfaceData.MAP_COLORS.signature() ^ 0x55AA);
                assertEquals(0, store.queuedReads(), "stale LOD read removed from queue");
                assertFalse(store.isLoading(DIM, 1, 0, 0), "stale LOD read cleared from loading");

                // Re-requesting queues exactly one fresh read (no leftover duplicate).
                store.requestViewTileAsync(DIM, 1, 0, 0);
                assertEquals(1, store.queuedReads());
            } finally {
                release.countDown();
            }
            long deadline = System.nanoTime() + 5_000_000_000L;
            while ((store.isLoading(DIM, 0, 0, 0)
                            || store.isLoading(DIM, 0, 1, 0)
                            || store.isLoading(DIM, 1, 0, 0))
                    && System.nanoTime() < deadline) {
                store.drainCompleted();
                Thread.sleep(2);
            }
            assertFalse(store.isLoading(DIM, 1, 0, 0));
            assertEquals(0, store.queuedReads());
        }
        assertEquals(List.of(), warnings);
    }

    @Test
    void tileThatCannotBeBackedUpIsNeverOverwritten() throws Exception {
        Assumptions.assumeTrue(
                FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        try (MapTileStore store = open("locked")) {
            Path file = store.tilePath(DIM, 0, 0);
            Files.createDirectories(file.getParent());
            byte[] original = "saved by a locked file".getBytes();
            Files.write(file, original);
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));
            try {
                Assumptions.assumeFalse(Files.isReadable(file), "running with superuser rights");
                store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, 1L);
                store.flush();
                // Shown for this session, but the original stays untouched on disk.
                assertNotNull(store.getLoadedTile(DIM, 0, 0));
                store.putChunk(DIM, 1, 0, GRASS, 0, H64, 0, 2L);
                store.flush();
            } finally {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            }
            assertArrayEquals(original, Files.readAllBytes(file));
            assertEquals(List.of(), backups(file));
        }
        assertEquals(1, warnings.size(), warnings.toString());
    }

    @Test
    void failedWriteOfAResidentTileIsRetried() throws Exception {
        try (MapTileStore store = open("retry")) {
            store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, 1L);
            assertNotNull(awaitTile(store, 0, 0));
            Path file = store.tilePath(DIM, 0, 0);
            Path blocker = file.resolve("blocker");
            Files.createDirectories(file);
            Files.writeString(blocker, "x");
            store.flush();
            assertFalse(Files.isRegularFile(file));
            assertEquals(1, warnings.size(), warnings.toString());

            Files.delete(blocker);
            Files.delete(file);
            store.flush();
            assertEquals(1L, MapTile.readFile(file, 0, 0).stamp(MapTile.localIndex(0, 0)));
        }
    }

    @Test
    void failedWriteOfAnEvictedTileKeepsItsDataAndIsRetried() throws Exception {
        try (MapTileStore store = open("evicted")) {
            store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, 1L);
            assertNotNull(awaitTile(store, 0, 0));
            Path file = store.tilePath(DIM, 0, 0);
            Path blocker = file.resolve("blocker");
            Files.createDirectories(file);
            Files.writeString(blocker, "x");
            store.flush();

            // Three full tiles overflow the 4 MiB cache and evict the failed tile.
            for (int tx = 1; tx <= 3; tx++) {
                for (int i = 0; i < MapTile.CHUNKS_PER_TILE; i++) {
                    store.putChunk(DIM, tx * 32 + (i & 31), i >>> 5, STONE, 0, H64, 0, 5L);
                }
            }
            store.flush();
            assertNull(store.peekLoadedTile(DIM, 0, 0), "the failed tile should be evicted");
            assertFalse(Files.isRegularFile(file));

            Files.delete(blocker);
            Files.delete(file);
            store.flush();
            assertEquals(1L, MapTile.readFile(file, 0, 0).stamp(MapTile.localIndex(0, 0)));
        }
    }

    @Test
    void stashedChunksOfEveryTileAreSavedOnCloseDespiteABrokenTile() throws Exception {
        Path good;
        Path broken;
        try (MapTileStore store = open("close")) {
            store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, 1L);
            store.putChunk(DIM, 32, 0, GRASS, 0, H64, 0, 1L);
            store.flush();
            good = store.tilePath(DIM, 0, 0);
            broken = store.tilePath(DIM, 1, 0);
        }
        Files.write(broken, "torn".getBytes());
        try (MapTileStore store = open("close")) {
            store.putChunk(DIM, 1, 0, STONE, 0, H64, 0, 2L);
            store.putChunk(DIM, 33, 0, STONE, 0, H64, 0, 2L);
        }
        MapTile merged = MapTile.readFile(good, 0, 0);
        assertEquals(1L, merged.stamp(MapTile.localIndex(0, 0)));
        assertEquals(2L, merged.stamp(MapTile.localIndex(1, 0)));
        assertEquals(2L, MapTile.readFile(broken, 1, 0).stamp(MapTile.localIndex(33, 0)));
        // The closing writer and a still-running read may each have made the copy.
        assertFalse(backups(broken).isEmpty());
    }

    @Test
    void unreadableLodParentIsRebuiltFromAllItsChildren() throws Exception {
        int grass = unlit(MapColor.GRASS);
        int stone = unlit(MapColor.STONE);
        try (MapTileStore store = open("lod")) {
            for (int tx = 0; tx < 2; tx++) {
                for (int tz = 0; tz < 2; tz++) {
                    store.putChunk(DIM, tx * 32, tz * 32, GRASS, 0, H64, 0, 1L);
                }
            }
            store.flush();
            Path lod1 = store.lodPath(DIM, 1, 0, 0);
            for (boolean corrupt : new boolean[] {true, false}) {
                if (corrupt) {
                    Files.write(lod1, "corrupt".getBytes());
                } else {
                    Files.delete(lod1);
                }
                store.putChunk(DIM, 0, 0, corrupt ? STONE : GRASS, 0, H64, 0, 2L);
                store.flush();
                int[] argb = MapTile.readLodFile(lod1, 1, 0, 0);
                LodImagesTest.assertSameLook(corrupt ? stone : grass, argb[0], "changed child");
                LodImagesTest.assertSameLook(grass, argb[256], "east sibling");
                LodImagesTest.assertSameLook(grass, argb[256 * 512], "south sibling");
                LodImagesTest.assertSameLook(grass, argb[256 * 512 + 256], "south-east sibling");
            }
        }
        assertEquals(List.of(), warnings);
    }

    @Test
    void negativeTileAndLodCoordinatesRoundTrip() throws Exception {
        int grass = unlit(MapColor.GRASS);
        try (MapTileStore store = open("negative")) {
            store.putChunk(DIM, -1, -1, GRASS, 0, H64, 0, 1L);
            store.putChunk(DIM, -33, -1, GRASS, 0, H64, 0, 2L);
            store.flush();
            for (int level = 1; level <= MapTileStore.MAX_LOD; level++) {
                assertTrue(Files.isRegularFile(store.lodPath(DIM, level, -1, -1)));
            }
        }
        try (MapTileStore store = open("negative")) {
            MapTile tile = awaitTile(store, -1, -1);
            assertNotNull(tile);
            assertEquals(1L, tile.stamp(MapTile.localIndex(-1, -1)));
            assertEquals(2L, awaitTile(store, -2, -1).stamp(MapTile.localIndex(-33, -1)));
            int[] lod1 = MapTile.readLodFile(store.lodPath(DIM, 1, -1, -1), 1, -1, -1);
            // Tile (-1,-1) is the south-east child; its last chunk is the bottom-right corner.
            LodImagesTest.assertSameLook(grass, lod1[511 * 512 + 511], "south-east child");
            // Tile (-2,-1), the south-west child.
            LodImagesTest.assertSameLook(grass, lod1[511 * 512 + 255], "south-west child");
            assertEquals(0, lod1[0]);
        }
        assertEquals(List.of(), warnings);
    }

    @Test
    void failedFullLodWriteIsRetriedOnOpen() throws Exception {
        checkLodWriteRecovery(true);
    }

    @Test
    void failedIncrementalLodWriteInvalidatesAnExistingMarker() throws Exception {
        checkLodWriteRecovery(false);
    }

    private void checkLodWriteRecovery(boolean full) throws Exception {
        Path lod;
        Path marker;
        try (MapTileStore store = open("retry")) {
            store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, 1L);
            store.flush();
            lod = store.lodPath(DIM, 1, 0, 0);
            marker =
                    store.worldDirectory()
                            .resolve(MapTileStore.dimensionFolderName(DIM))
                            .resolve("lod-palette.txt");
        }
        try (MapTileStore store = open("retry")) {
            store.flush();
            assertTrue(Files.isRegularFile(marker));
        }
        // A nonempty directory cannot be replaced by the writer, even as root.
        Files.delete(lod);
        Files.createDirectory(lod);
        Path obstacle = Files.createFile(lod.resolve("block"));
        if (full) Files.delete(marker);
        try (MapTileStore store = open("retry")) {
            if (!full) {
                assertNotNull(awaitTile(store, 0, 0));
                store.putChunk(DIM, 0, 0, STONE, 0, H64, 0, 2L);
            }
            store.flush();
            assertTrue(warnings.stream().anyMatch(w -> w.contains("Could not save LOD")));
        }
        Files.delete(obstacle);
        Files.delete(lod);
        try (MapTileStore store = open("retry")) {
            store.flush();
            int[] pixels = MapTile.readLodFile(lod, 1, 0, 0);
            LodImagesTest.assertSameLook(
                    unlit(full ? MapColor.GRASS : MapColor.STONE), pixels[0], "recovered child");
            assertTrue(Files.isRegularFile(marker));
        }
    }

    @Test
    void lodsOfATileSavedJustBeforeACrashAreRedrawnOnTheNextOpen() throws Exception {
        Path tile;
        Path marker;
        try (MapTileStore store = open("crash")) {
            store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, 1L);
            store.flush();
            tile = store.tilePath(DIM, 0, 0);
            marker =
                    store.worldDirectory()
                            .resolve(MapTileStore.dimensionFolderName(DIM))
                            .resolve("lod-palette.txt");
        }
        try (MapTileStore store = open("crash")) {
            store.flush();
            assertTrue(Files.isRegularFile(marker));
        }
        // The tile is saved, and the game stops before its LOD parents are drawn: the store is
        // left as it is, never flushed or closed.
        byte[] before = Files.readAllBytes(tile);
        MapTileStore crashed = open("crash");
        assertNotNull(awaitTile(crashed, 0, 0));
        crashed.putChunk(DIM, 0, 0, STONE, 0, H64, 0, 2L);
        crashed.saveDirtyAsync(Integer.MAX_VALUE);
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (Arrays.equals(before, Files.readAllBytes(tile)) && System.nanoTime() < deadline) {
            Thread.sleep(2);
        }
        assertEquals(1, crashed.pendingLodTiles(), "Its LOD parents wait for the usual delay");
        assertFalse(Files.exists(marker), "The marker is off disk while they wait");

        try (MapTileStore store = open("crash")) {
            store.flush();
            int[] pixels = MapTile.readLodFile(store.lodPath(DIM, 1, 0, 0), 1, 0, 0);
            LodImagesTest.assertSameLook(unlit(MapColor.STONE), pixels[0], "tile saved last");
            assertTrue(Files.isRegularFile(marker));
        }
        assertEquals(List.of(), warnings);
    }

    @Test
    void fullLodRebuildRedrawsEveryTileWithTheNewPalette() throws Exception {
        try (MapTileStore store = open("palette")) {
            for (int tx = 0; tx < 40; tx++) store.putChunk(DIM, tx * 32, 0, GRASS, 0, H64, 0, 1L);
            store.flush();
            store.setLodSignature(0x1234);
            store.flush();
            for (int tx = 0; tx < 20; tx++) {
                assertNotNull(MapTile.readLodFile(store.lodPath(DIM, 1, tx, 0), 1, tx, 0, 0x1234));
            }
            Path marker =
                    store.worldDirectory()
                            .resolve(MapTileStore.dimensionFolderName(DIM))
                            .resolve("lod-palette.txt");
            assertEquals(MapTileStore.lodMarker(0x1234), Files.readString(marker).trim());
        }
    }

    @Test
    void tilesSampledWithAnotherFormatAreReadWithNoServerStamp() throws Exception {
        int sand = Block.getId(Blocks.SAND.defaultBlockState());
        int[] columns = new int[SurfaceData.COLUMNS];
        Arrays.fill(columns, SurfaceData.packColumn(1, 0));
        int[] layers = new int[SurfaceData.COLUMNS];
        Arrays.fill(layers, SurfaceData.packLayer(5, sand));
        // A previous format, and the current one.
        for (int format : new int[] {SurfaceData.FORMAT - 1, SurfaceData.FORMAT}) {
            String world = "format-" + format;
            Path file;
            try (MapTileStore store = open(world)) {
                store.putChunk(DIM, 3, 4, GRASS, 0, H64, 0, null, columns, 0, layers, 42L);
                store.flush();
                file = store.tilePath(DIM, 0, 0);
            }
            setFormat(file, format);
            try (MapTileStore store = open(world)) {
                MapTile tile = awaitTile(store, 0, 0);
                assertNotNull(tile, world);
                int idx = MapTile.localIndex(3, 4);
                assertEquals(SurfaceData.STATUS_PRESENT, tile.status(idx));
                // Checked by hash on a server when it was sampled another way.
                assertEquals(format == SurfaceData.FORMAT ? 42L : 0L, tile.stamp(idx), world);
                assertEquals(GRASS[7], tile.colorAt(idx, 7, 0));
                assertArrayEquals(layers, tile.layersOf(idx));
            }
            assertEquals(List.of(), backups(file), world);
        }
        assertEquals(List.of(), warnings);
    }

    @Test
    void tilesOfOlderLayoutsAreSavedAgainInTheCurrentOneOnTheFullRedraw() throws Exception {
        Path kept;
        Path moved;
        MapTile tile;
        try (MapTileStore store = open("migrate")) {
            store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, 1L);
            store.putChunk(DIM, 40, 0, STONE, 0, H64, 0, 2L);
            store.flush();
            moved = store.tilePath(DIM, 0, 0);
            kept = store.tilePath(DIM, 1, 0);
            tile = MapTile.readFile(moved, 0, 0);
        }
        TileColumnsTest.writeLayout7(
                moved, tile.snapshot(), SurfaceNames.CURRENT, SurfaceNames.NO_BIOMES);
        // A tile naming a block the game no longer has would lose its name: it is left alone.
        SurfaceNames.Blocks withModBlock =
                new SurfaceNames.Blocks() {
                    @Override
                    public String name(int stateId) {
                        return "somemod:gone_block";
                    }

                    @Override
                    public int id(String name) {
                        return 0;
                    }
                };
        int[] words = new int[SurfaceData.COLUMNS];
        Arrays.fill(words, SurfaceData.packBlock(1, -1));
        MapTile modded = new MapTile(1, 0);
        modded.putChunk(
                MapTile.localIndex(40, 0), STONE, 0, H64, 0, words, null, 0, null, 2L, true);
        TileColumnsTest.writeLayout7(kept, modded.snapshot(), withModBlock, SurfaceNames.NO_BIOMES);
        byte[] keptBefore = Files.readAllBytes(kept);
        assertEquals(7, layoutOf(moved));
        // Images drawn by another version (or not known to be drawn by this one) are all
        // redrawn when the store opens.
        Files.deleteIfExists(
                MapTileStore.worldDirectory(tempDir, "migrate")
                        .resolve(MapTileStore.dimensionFolderName(DIM))
                        .resolve("lod-palette.txt"));
        try (MapTileStore store = open("migrate")) {
            store.flush();
        }
        assertEquals(9, layoutOf(moved));
        TileColumnsTest.assertSameTile(tile, MapTile.readFile(moved, 0, 0));
        assertArrayEquals(keptBefore, Files.readAllBytes(kept));
        assertEquals(List.of(), warnings);
    }

    /** The layout a tile file was saved in. */
    private static int layoutOf(Path file) throws IOException {
        byte[] raw = Files.readAllBytes(file);
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B) {
            try (InputStream in = new GZIPInputStream(Files.newInputStream(file))) {
                return ByteBuffer.wrap(in.readNBytes(8)).getInt(4);
            }
        }
        return ByteBuffer.wrap(raw).getInt(4);
    }

    @Test
    void tilesOfOlderLayoutsReadTheirFloorAsALayer() throws Exception {
        int sand = Block.getId(Blocks.SAND.defaultBlockState());
        // Pocket 1.0.0 (layout 1), layout 5 and Pocket 1.1.0 (layout 6, format 5).
        int[][] headers = {{1, -1}, {5, -1}, {6, 5}};
        for (int[] header : headers) {
            String world = "layout-" + header[0];
            Path file;
            try (MapTileStore store = open(world)) {
                store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, 1L);
                store.flush();
                file = store.tilePath(DIM, 0, 0);
            }
            writeFloorTile(file, header[0], header[1], MapTile.localIndex(3, 4), 5, sand, 9);
            try (MapTileStore store = open(world)) {
                MapTile tile = awaitTile(store, 0, 0);
                assertNotNull(tile, world);
                int idx = MapTile.localIndex(3, 4);
                assertEquals(SurfaceData.STATUS_PRESENT, tile.status(idx));
                assertEquals(0L, tile.stamp(idx), "Sampled another way: checked by hash");
                assertEquals(GRASS[7], tile.colorAt(idx, 7, 0));
                int column = tile.columnWordsCopy()[tile.chunkDataOffset(idx)];
                assertEquals(1, SurfaceData.layerCount(column));
                assertEquals(9, SurfaceData.columnLight(column));
                assertTrue(
                        SurfaceData.isUnknownBelow(column),
                        "What lies under the floor was never recorded");
                int layer = tile.layersOf(idx)[0];
                assertEquals(5, SurfaceData.layerDepth(layer));
                assertEquals(sand, SurfaceData.layerState(layer));
            }
            assertEquals(List.of(), backups(file), world);
        }
        assertEquals(List.of(), warnings);
    }

    /**
     * Writes a tile file as older layouts did (no format field before layout 6): one chunk at
     * {@code idx} whose every column has a floor of {@code floorState}, {@code depth} blocks down,
     * under light {@code light}.
     */
    private static void writeFloorTile(
            Path file, int layout, int format, int idx, int depth, int floorState, int light)
            throws IOException {
        try (DataOutputStream out =
                new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(file)))) {
            out.writeInt(0x554D4150);
            out.writeInt(layout);
            if (format >= 0) out.writeInt(format);
            out.writeInt(0);
            out.writeInt(0);
            out.writeInt(1);
            out.writeUTF(SurfaceNames.stateName(floorState));
            out.writeUTF("");
            out.writeInt(1);
            out.writeShort(idx);
            out.writeLong(42L);
            SurfaceData.writeCompactChunk(out, GRASS, 0, H64, 0);
            SurfaceData.writeBlockLayer(out, new int[SurfaceData.COLUMNS], 0);
            int[] depthsAndLight = new int[SurfaceData.COLUMNS];
            Arrays.fill(depthsAndLight, light << 8 | depth);
            SurfaceData.writeBlockLayer(out, depthsAndLight, 0);
            int[] floorWords = new int[SurfaceData.COLUMNS];
            Arrays.fill(floorWords, 1);
            SurfaceData.writeBlockLayer(out, floorWords, 0);
        }
    }

    /** Rewrites the sampling format in a saved tile's header. */
    private static void setFormat(Path file, int format) throws IOException {
        byte[] raw = Files.readAllBytes(file);
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B) {
            try (InputStream in = new GZIPInputStream(Files.newInputStream(file))) {
                raw = in.readAllBytes();
            }
            ByteBuffer.wrap(raw).putInt(8, format);
            try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
                out.write(raw);
            }
        } else {
            ByteBuffer.wrap(raw).putInt(8, format);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(raw, 0, raw.length - 4);
            ByteBuffer.wrap(raw).putInt(raw.length - 4, (int) crc.getValue());
            Files.write(file, raw);
        }
    }

    @Test
    void lodsDrawnByPocket100AreRedrawnOnOpen() throws Exception {
        Path lod1;
        Path marker;
        try (MapTileStore store = open("legacy-lod")) {
            store.putChunk(DIM, 0, 0, GRASS, 0, H64, 0, 1L);
            store.flush();
            lod1 = store.lodPath(DIM, 1, 0, 0);
            marker =
                    store.worldDirectory()
                            .resolve(MapTileStore.dimensionFolderName(DIM))
                            .resolve("lod-palette.txt");
        }
        // As 1.0.0 left them: version 1 images, and a marker naming the palette alone.
        LodImagesTest.writeLegacyLod(
                lod1,
                1,
                0,
                0,
                1,
                SurfaceData.MAP_COLORS.signature(),
                new int[MapTile.TILE_PIXELS * MapTile.TILE_PIXELS]);
        Files.writeString(marker, Integer.toHexString(SurfaceData.MAP_COLORS.signature()));
        assertThrows(MapTile.StaleLodException.class, () -> MapTile.readLodFile(lod1, 1, 0, 0));
        try (MapTileStore store = open("legacy-lod")) {
            store.flush();
        }
        LodImagesTest.assertSameLook(
                unlit(MapColor.GRASS), MapTile.readLodFile(lod1, 1, 0, 0)[0], "redrawn");
        assertEquals(
                MapTileStore.lodMarker(SurfaceData.MAP_COLORS.signature()),
                Files.readString(marker).trim());
        assertEquals(List.of(), warnings);
    }

    @Test
    void staleTempFilesAreDeletedOnOpen() throws Exception {
        Path world = MapTileStore.worldDirectory(tempDir, "temps");
        Path folder = world.resolve(MapTileStore.dimensionFolderName(DIM));
        Path dims = world.resolve("dims-1.txt.tmp");
        Path tile = folder.resolve("tile-1.umap.tmp");
        Path lod = folder.resolve("lod3").resolve("lod-1.ulod.tmp");
        Path fresh = folder.resolve("tile-2.umap.tmp");
        Path keep = folder.resolve("notes.tmp");
        Files.createDirectories(lod.getParent());
        FileTime old = FileTime.fromMillis(System.currentTimeMillis() - 24L * 3600 * 1000);
        for (Path p : List.of(dims, tile, lod, fresh, keep)) {
            Files.writeString(p, "x");
            if (p != fresh) Files.setLastModifiedTime(p, old);
        }
        try (MapTileStore store = open("temps")) {
            store.flush();
        }
        assertFalse(Files.exists(dims));
        assertFalse(Files.exists(tile));
        assertFalse(Files.exists(lod));
        assertTrue(Files.exists(fresh), "a temp file of a running write is kept");
        assertTrue(Files.exists(keep));
    }

    /** A map color as drawn images keep it: at its normal shade, with no block light on it. */
    private static int unlit(MapColor color) {
        return SurfaceData.lightAlpha(0) << 24
                | (color.calculateARGBColor(MapColor.Brightness.NORMAL) & 0xFFFFFF);
    }
}
