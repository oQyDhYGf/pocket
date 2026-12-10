package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.map.MapPayloads;
import io.github.oqydhygf.pocket.map.MapRegions;
import io.github.oqydhygf.pocket.map.MapStorageAccess;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.function.BooleanSupplier;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MapSyncTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final Identifier OVERWORLD_ID = Identifier.parse(OVERWORLD);
    private static final long SECOND = 1_000_000_000L;

    @TempDir Path tempDir;

    private static long stamp(int n) {
        return MapStorageAccess.diskStamp((n + 2) << 8 | 1, 1_700_000_000 + n);
    }

    private static int index(int chunkX, int chunkZ) {
        return MapTile.localIndex(chunkX, chunkZ);
    }

    private static void put(MapTile tile, int chunkX, int chunkZ, long stamp, int seed) {
        byte[] colors = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        colors[0] = (byte) seed;
        heights[0] = (short) seed;
        tile.putChunk(index(chunkX, chunkZ), colors, 0, heights, 0, stamp, true);
    }

    @Test
    void planAsksOnlyForWhatTheMapLacksOrMayHaveOutdated() {
        MapTile tile = new MapTile(1, -1);
        put(tile, 32, -32, stamp(1), 1);
        put(tile, 33, -32, stamp(2), 2);
        put(tile, 34, -32, stamp(3), 3);
        long[] server = new long[MapRegions.CHUNKS];
        server[index(32, -32)] = stamp(1); // same save: nothing to do
        server[index(33, -32)] = stamp(9); // saved again since
        server[index(34, -32)] = MapStorageAccess.STAMP_PENDING; // about to be saved
        server[index(35, -32)] = stamp(4); // never seen
        server[index(36, -32)] = stamp(5); // loaded by the client
        server[index(40, -1)] = stamp(6); // never seen, last row

        MapSync.Plan plan = MapSync.plan(1, -1, server, tile, (cx, cz) -> cx == 36);

        assertEquals(1, plan.upToDate());
        assertArrayEquals(
                new long[] {ChunkPos.pack(35, -32), ChunkPos.pack(40, -1)}, plan.unseen());
        assertArrayEquals(
                new long[] {ChunkPos.pack(33, -32), ChunkPos.pack(34, -32)}, plan.checks());
        assertArrayEquals(
                new long[] {tile.hash(index(33, -32)), tile.hash(index(34, -32))}, plan.hashes());
        assertArrayEquals(new long[] {stamp(2), stamp(3)}, plan.stamps());

        MapSync.Plan fresh = MapSync.plan(1, -1, server, null, (cx, cz) -> false);
        assertEquals(6, fresh.unseen().length, "Without a tile every saved chunk is unseen");
        assertEquals(0, fresh.checks().length);
    }

    @Test
    void syncsRegionByRegionAndFinishes() throws Exception {
        try (MapTileStore store = new MapTileStore(tempDir, "world", 4L * 1024 * 1024, w -> {})) {
            FakeHost host = new FakeHost(store);
            MapSync sync = new MapSync(host);
            long now = 0;

            assertTrue(sync.start(OVERWORLD, OVERWORLD_ID, false, now));
            assertFalse(sync.start(OVERWORLD, OVERWORLD_ID, false, now), "Already running");
            var listing = host.last(MapPayloads.SyncRegionsRequest.class);
            sync.onRegions(
                    new MapPayloads.SyncRegions(
                            OVERWORLD_ID,
                            listing.requestId(),
                            MapPayloads.DENY_NONE,
                            new long[] {ChunkPos.pack(0, 0), ChunkPos.pack(5, 5)},
                            new int[2]));
            assertEquals(MapSync.Phase.SYNCING, sync.phase());

            sync.tick(now);
            var headers = host.last(MapPayloads.SyncHeadersRequest.class);
            assertArrayEquals(
                    new long[] {ChunkPos.pack(0, 0), ChunkPos.pack(5, 5)}, headers.regions());
            long[] region = new long[MapRegions.CHUNKS];
            region[index(0, 0)] = stamp(1);
            region[index(1, 0)] = stamp(2);
            sync.onHeaders(
                    new MapPayloads.SyncHeaders(
                            OVERWORLD_ID,
                            headers.requestId(),
                            new long[] {ChunkPos.pack(0, 0), ChunkPos.pack(5, 5), 99L},
                            new long[][] {region, null, new long[MapRegions.CHUNKS]}),
                    now);

            // The map has no tile here yet: both chunks are unseen, asked for in one batch.
            pump(store, sync, now, () -> host.count(MapPayloads.SyncSurfaceRequest.class) > 0);
            var asked = host.last(MapPayloads.SyncSurfaceRequest.class).request();
            assertArrayEquals(
                    new long[] {ChunkPos.pack(0, 0), ChunkPos.pack(1, 0)}, asked.chunks());
            assertArrayEquals(new long[2], asked.hashes(), "Unseen chunks carry no hash");
            assertEquals(0.5, sync.progress(), 0.001, "The unreadable region is done");

            MapSync.Sent sent = sync.claim(asked.requestId());
            assertNotNull(sent);
            assertNull(sync.claim(asked.requestId()), "Claimed once");
            sync.answered(sent, answer(2, new BitSet(), new BitSet()), 2, now);
            sync.tick(now);

            assertEquals(MapSync.Phase.DONE, sync.phase());
            assertEquals(1, host.finished);
            assertEquals(2, sync.regionsDone());
            assertEquals(1, sync.failedRegions(), "The unreadable region");
            assertEquals(2, sync.newChunks());
            assertEquals(1.0, sync.progress());
            assertEquals(
                    1,
                    host.count(MapPayloads.SyncHeadersRequest.class),
                    "Headers asked for once; the stray region in the answer is ignored");
        }
    }

    @Test
    void aFastSyncKeepsMoreRequestsWaitingAndAsksForSpeed() throws Exception {
        for (boolean fast : new boolean[] {false, true}) {
            try (MapTileStore store =
                    new MapTileStore(tempDir, "world-" + fast, 4L * 1024 * 1024, w -> {})) {
                FakeHost host = new FakeHost(store);
                host.fast = fast;
                MapSync sync = new MapSync(host);
                long now = 0;
                assertTrue(sync.start(OVERWORLD, OVERWORLD_ID, false, now));
                var listing = host.last(MapPayloads.SyncRegionsRequest.class);
                sync.onRegions(
                        new MapPayloads.SyncRegions(
                                OVERWORLD_ID,
                                listing.requestId(),
                                MapPayloads.DENY_NONE,
                                new long[] {ChunkPos.pack(0, 0)},
                                new int[1]));
                sync.tick(now);
                var headers = host.last(MapPayloads.SyncHeadersRequest.class);
                assertEquals(fast, headers.fast());
                // A whole region saved and unseen: far more batches than are ever in flight.
                long[] region = new long[MapRegions.CHUNKS];
                java.util.Arrays.fill(region, stamp(1));
                sync.onHeaders(
                        new MapPayloads.SyncHeaders(
                                OVERWORLD_ID,
                                headers.requestId(),
                                new long[] {ChunkPos.pack(0, 0)},
                                new long[][] {region}),
                        now);
                pump(store, sync, now, () -> host.count(MapPayloads.SyncSurfaceRequest.class) > 0);
                assertEquals(
                        fast ? MapSync.FAST_IN_FLIGHT : MapSync.MAX_IN_FLIGHT,
                        host.count(MapPayloads.SyncSurfaceRequest.class));
                int expectedBatch = fast ? MapSync.FAST_UNSEEN_BATCH : MapSync.UNSEEN_BATCH;
                assertTrue(
                        host.sent.stream()
                                .filter(MapPayloads.SyncSurfaceRequest.class::isInstance)
                                .allMatch(
                                        p -> {
                                            var req = (MapPayloads.SyncSurfaceRequest) p;
                                            return req.fast() == fast
                                                    && req.request().chunks().length
                                                            == expectedBatch;
                                        }));
                if (fast) {
                    int before = host.count(MapPayloads.SyncSurfaceRequest.class);
                    var first = host.first(MapPayloads.SyncSurfaceRequest.class).request();
                    sync.answered(
                            sync.claim(first.requestId()),
                            answer(first.chunks().length, new BitSet(), new BitSet()),
                            first.chunks().length,
                            now);
                    assertEquals(
                            before + 1,
                            host.count(MapPayloads.SyncSurfaceRequest.class),
                            "Fast sync refills immediately on response without waiting for tick");
                }
                sync.cancel();
            }
        }
    }

    @Test
    void upToDateRegionsCostNoSurfaceRequests() throws Exception {
        try (MapTileStore store = new MapTileStore(tempDir, "world", 4L * 1024 * 1024, w -> {})) {
            byte[] colors = new byte[SurfaceData.COLUMNS];
            short[] heights = new short[SurfaceData.COLUMNS];
            store.putChunk(OVERWORLD, 3, 4, colors, 0, heights, 0, stamp(7));
            store.putChunk(OVERWORLD, 4, 4, colors, 0, heights, 0, stamp(8));
            FakeHost host = new FakeHost(store);
            MapSync sync = new MapSync(host);
            sync.start(OVERWORLD, OVERWORLD_ID, false, 0);
            sync.onRegions(
                    new MapPayloads.SyncRegions(
                            OVERWORLD_ID,
                            host.last(MapPayloads.SyncRegionsRequest.class).requestId(),
                            MapPayloads.DENY_NONE,
                            new long[] {ChunkPos.pack(0, 0)},
                            new int[1]));
            sync.tick(0);
            long[] region = new long[MapRegions.CHUNKS];
            region[index(3, 4)] = stamp(7);
            region[index(4, 4)] = stamp(9);
            sync.onHeaders(
                    new MapPayloads.SyncHeaders(
                            OVERWORLD_ID,
                            host.last(MapPayloads.SyncHeadersRequest.class).requestId(),
                            new long[] {ChunkPos.pack(0, 0)},
                            new long[][] {region}),
                    0);

            pump(store, sync, 0, () -> host.count(MapPayloads.SyncSurfaceRequest.class) > 0);
            var asked = host.last(MapPayloads.SyncSurfaceRequest.class).request();
            assertArrayEquals(new long[] {ChunkPos.pack(4, 4)}, asked.chunks(), "Only the resaved");
            assertArrayEquals(new long[] {stamp(8)}, asked.stamps());
            assertNotEquals(0L, asked.hashes()[0]);

            BitSet unchanged = new BitSet();
            unchanged.set(0);
            sync.answered(sync.claim(asked.requestId()), answer(1, unchanged, new BitSet()), 0, 0);
            sync.tick(0);
            assertEquals(MapSync.Phase.DONE, sync.phase());
            assertEquals(2, sync.unchangedChunks(), "One by stamp, one by hash");
            assertEquals(0, sync.newChunks() + sync.updatedChunks());
        }
    }

    @Test
    void unreadableChunksAreRetriedAFewTimesThenCountedAsFailed() throws Exception {
        try (MapTileStore store = new MapTileStore(tempDir, "world", 4L * 1024 * 1024, w -> {})) {
            FakeHost host = new FakeHost(store);
            MapSync sync = startWithOneChunk(store, host);
            long now = 0;
            BitSet unavailable = new BitSet();
            unavailable.set(0);
            for (int attempt = 1; attempt < MapSync.MAX_ATTEMPTS; attempt++) {
                var asked = host.last(MapPayloads.SyncSurfaceRequest.class).request();
                sync.answered(
                        sync.claim(asked.requestId()),
                        answer(1, new BitSet(), unavailable),
                        0,
                        now);
                int before = host.count(MapPayloads.SyncSurfaceRequest.class);
                sync.tick(now);
                assertEquals(before, host.count(MapPayloads.SyncSurfaceRequest.class), "Not yet");
                now += MapSync.RETRY_DELAY_NANOS * attempt;
                sync.tick(now);
                assertEquals(before + 1, host.count(MapPayloads.SyncSurfaceRequest.class));
            }
            // Unanswered: it times out, which counts as the last attempt.
            now += MapSync.ANSWER_TIMEOUT_NANOS;
            sync.tick(now);
            assertEquals(MapSync.Phase.DONE, sync.phase());
            assertEquals(1, sync.failedChunks());
            assertEquals(0, sync.inFlightCount());
        }
    }

    @Test
    void estimatesTheTimeLeftFromTheWorkLeftAndTheRecentPace() throws Exception {
        try (MapTileStore store = new MapTileStore(tempDir, "world", 4L * 1024 * 1024, w -> {})) {
            FakeHost host = new FakeHost(store);
            MapSync sync = new MapSync(host);
            sync.start(OVERWORLD, OVERWORLD_ID, false, 0);
            // Sixteen regions of 32 saved chunks in 80 sectors each, and a bigger one beyond.
            long[] regions = new long[17];
            int[] sectors = new int[17];
            for (int i = 0; i < 17; i++) {
                regions[i] = ChunkPos.pack(i, 0);
                sectors[i] = 2 + (i < 16 ? 80 : 200);
            }
            sync.onRegions(
                    new MapPayloads.SyncRegions(
                            OVERWORLD_ID,
                            host.last(MapPayloads.SyncRegionsRequest.class).requestId(),
                            MapPayloads.DENY_NONE,
                            regions,
                            sectors));
            sync.tick(0);
            var headers = host.last(MapPayloads.SyncHeadersRequest.class);
            assertEquals(16, headers.regions().length);
            long[][] stamps = new long[16][MapRegions.CHUNKS];
            for (long[] region : stamps) {
                for (int c = 0; c < 32; c++) region[c] = stamp(c);
            }
            sync.onHeaders(
                    new MapPayloads.SyncHeaders(
                            OVERWORLD_ID, headers.requestId(), headers.regions(), stamps),
                    0);
            pump(store, sync, 0, () -> host.count(MapPayloads.SyncSurfaceRequest.class) > 0);

            // 512 chunks to send, 0.4 of a chunk per sector: the last region holds about 80
            // more, and its header is still to read.
            assertEquals(1 + 80 + 512, sync.workLeft(), 1e-9);
            assertEquals(-1, sync.secondsLeft(5 * SECOND), "Too early to tell");

            var asked = host.last(MapPayloads.SyncSurfaceRequest.class).request();
            assertEquals(32, asked.chunks().length);
            long now = 20 * SECOND;
            sync.answered(
                    sync.claim(asked.requestId()), answer(32, new BitSet(), new BitSet()), 32, now);
            sync.tick(now);
            // 16 headers and 32 chunks done in 20 s: 2.4 a second, for 561 left.
            assertEquals(1 + 80 + 480, sync.workLeft(), 1e-9);
            assertEquals(Math.round(561 / 2.4), sync.secondsLeft(now));
            assertEquals(48.0 / (48 + 561), sync.progress(), 1e-9);
        }
    }

    @Test
    void aBusyServerIsWaitedOnAndLateAnswersAreStillSaved() throws Exception {
        try (MapTileStore store = new MapTileStore(tempDir, "world", 4L * 1024 * 1024, w -> {})) {
            FakeHost host = new FakeHost(store);
            MapSync sync = startWithOneChunk(store, host);
            int asked = host.last(MapPayloads.SyncSurfaceRequest.class).request().requestId();
            int sent = host.count(MapPayloads.SyncSurfaceRequest.class);
            // The map view keeps the server busy: it answers, just not the sync yet.
            long now = 0;
            while (now < 3 * MapSync.ANSWER_TIMEOUT_NANOS) {
                now += 10 * SECOND;
                sync.serverAnswered(now);
                sync.tick(now);
            }
            assertEquals(sent, host.count(MapPayloads.SyncSurfaceRequest.class), "Not asked again");
            assertEquals(1, sync.inFlightCount());

            // The server goes quiet: the request is asked again, but its answer is still taken.
            now += MapSync.ANSWER_TIMEOUT_NANOS;
            sync.tick(now);
            assertEquals(MapSync.Phase.SYNCING, sync.phase());
            now += MapSync.RETRY_DELAY_NANOS;
            sync.tick(now);
            assertEquals(sent + 1, host.count(MapPayloads.SyncSurfaceRequest.class));
            assertNull(sync.claim(asked));
            MapSync.Sent late = sync.claimLate(asked);
            assertNotNull(late, "A late answer is still saved");
            assertArrayEquals(new long[] {ChunkPos.pack(64, 64)}, late.chunks());
            assertNull(sync.claimLate(asked), "Claimed once");
        }
    }

    @Test
    void requestsWaitingTooLongAreAskedAgainEvenWhileTheServerAnswers() throws Exception {
        try (MapTileStore store = new MapTileStore(tempDir, "world", 4L * 1024 * 1024, w -> {})) {
            FakeHost host = new FakeHost(store);
            MapSync sync = startWithOneChunk(store, host);
            int sent = host.count(MapPayloads.SyncSurfaceRequest.class);
            long now = 0;
            while (now < MapSync.MAX_WAIT_NANOS + MapSync.RETRY_DELAY_NANOS) {
                now += 10 * SECOND;
                sync.serverAnswered(now);
                sync.tick(now);
            }
            assertEquals(sent + 1, host.count(MapPayloads.SyncSurfaceRequest.class));
        }
    }

    @Test
    void deniedOrCancelledSyncsStop() throws Exception {
        try (MapTileStore store = new MapTileStore(tempDir, "world", 4L * 1024 * 1024, w -> {})) {
            FakeHost host = new FakeHost(store);
            MapSync sync = startWithOneChunk(store, host);
            int first = host.first(MapPayloads.SyncRegionsRequest.class).requestId();

            sync.onRegions(
                    new MapPayloads.SyncRegions(
                            OVERWORLD_ID, first - 1, MapPayloads.DENY_OPS_ONLY));
            assertTrue(sync.running(), "A denial from before this sync is stale");

            sync.onRegions(
                    new MapPayloads.SyncRegions(
                            OVERWORLD_ID, first + 5, MapPayloads.DENY_OPS_ONLY));
            assertEquals(MapSync.Phase.FAILED, sync.phase());
            assertEquals(MapSync.Failure.OPERATORS_ONLY, sync.failure());
            assertEquals(1, host.finished);
            assertEquals(0, sync.inFlightCount());

            assertTrue(sync.start(OVERWORLD, OVERWORLD_ID, false, 0), "Can start again");
            sync.cancel();
            assertEquals(MapSync.Phase.CANCELLED, sync.phase());
            var cancel = host.last(MapPayloads.CancelRequest.class);
            assertEquals(MapPayloads.CANCEL_SYNC, cancel.kind());
            assertTrue(
                    cancel.minKeepRequestId()
                            > host.last(MapPayloads.SyncRegionsRequest.class).requestId());
            assertEquals(1, host.finished, "Cancelling is not announced");
        }
    }

    @Test
    void aSilentServerFailsTheSync() throws Exception {
        try (MapTileStore store = new MapTileStore(tempDir, "world", 4L * 1024 * 1024, w -> {})) {
            FakeHost host = new FakeHost(store);
            MapSync sync = new MapSync(host);
            sync.start(OVERWORLD, OVERWORLD_ID, false, 0);
            sync.tick(MapSync.ANSWER_TIMEOUT_NANOS - 1);
            assertEquals(MapSync.Phase.LISTING, sync.phase());
            sync.tick(MapSync.ANSWER_TIMEOUT_NANOS + 1);
            assertEquals(MapSync.Phase.FAILED, sync.phase());
            assertEquals(MapSync.Failure.NO_ANSWER, sync.failure());
        }
    }

    @Test
    void anEmptyDimensionIsDoneAtOnce() throws Exception {
        try (MapTileStore store = new MapTileStore(tempDir, "world", 4L * 1024 * 1024, w -> {})) {
            FakeHost host = new FakeHost(store);
            MapSync sync = new MapSync(host);
            sync.start(OVERWORLD, OVERWORLD_ID, false, 0);
            sync.onRegions(
                    new MapPayloads.SyncRegions(
                            OVERWORLD_ID,
                            host.last(MapPayloads.SyncRegionsRequest.class).requestId(),
                            MapPayloads.DENY_NONE));
            sync.tick(0);
            assertEquals(MapSync.Phase.DONE, sync.phase());
            assertEquals(1.0, sync.progress());
        }
    }

    /** A sync whose only work is one unseen chunk, asked for already. */
    private MapSync startWithOneChunk(MapTileStore store, FakeHost host) throws Exception {
        MapSync sync = new MapSync(host);
        sync.start(OVERWORLD, OVERWORLD_ID, false, 0);
        sync.onRegions(
                new MapPayloads.SyncRegions(
                        OVERWORLD_ID,
                        host.last(MapPayloads.SyncRegionsRequest.class).requestId(),
                        MapPayloads.DENY_NONE,
                        new long[] {ChunkPos.pack(2, 2)},
                        new int[1]));
        sync.tick(0);
        long[] region = new long[MapRegions.CHUNKS];
        region[0] = stamp(1);
        sync.onHeaders(
                new MapPayloads.SyncHeaders(
                        OVERWORLD_ID,
                        host.last(MapPayloads.SyncHeadersRequest.class).requestId(),
                        new long[] {ChunkPos.pack(2, 2)},
                        new long[][] {region}),
                0);
        pump(store, sync, 0, () -> host.count(MapPayloads.SyncSurfaceRequest.class) > 0);
        assertArrayEquals(
                new long[] {ChunkPos.pack(64, 64)},
                host.last(MapPayloads.SyncSurfaceRequest.class).request().chunks());
        return sync;
    }

    /** Ticks the sync at {@code now} while the store loads tiles, until {@code done}. */
    private static void pump(MapTileStore store, MapSync sync, long now, BooleanSupplier done)
            throws InterruptedException {
        long deadline = System.nanoTime() + 10 * SECOND;
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "Timed out");
            store.drainCompleted();
            sync.tick(now);
            Thread.sleep(2);
        }
    }

    private static MapPayloads.SurfaceResponse answer(
            int count, BitSet unchanged, BitSet unavailable) {
        return new MapPayloads.SurfaceResponse(
                OVERWORLD_ID,
                0,
                count,
                unchanged,
                unavailable,
                new short[0],
                new long[0],
                new byte[0]);
    }

    private static final class FakeHost implements MapSync.Host {
        final MapTileStore store;
        final List<CustomPacketPayload> sent = new ArrayList<>();
        int nextId = 100;
        int finished;
        boolean fast;

        FakeHost(MapTileStore store) {
            this.store = store;
        }

        @Override
        public MapTileStore store() {
            return store;
        }

        @Override
        public int nextRequestId() {
            return nextId++;
        }

        @Override
        public void send(CustomPacketPayload payload) {
            sent.add(payload);
        }

        @Override
        public boolean loadedByClient(String key, int chunkX, int chunkZ) {
            return false;
        }

        @Override
        public void finished(MapSync sync) {
            finished++;
        }

        @Override
        public boolean fast() {
            return fast;
        }

        int count(Class<?> type) {
            return (int) sent.stream().filter(type::isInstance).count();
        }

        <T> T last(Class<T> type) {
            for (int i = sent.size() - 1; i >= 0; i--) {
                if (type.isInstance(sent.get(i))) return type.cast(sent.get(i));
            }
            throw new AssertionError("Nothing of " + type.getSimpleName() + " sent");
        }

        <T> T first(Class<T> type) {
            for (CustomPacketPayload payload : sent) {
                if (type.isInstance(payload)) return type.cast(payload);
            }
            throw new AssertionError("Nothing of " + type.getSimpleName() + " sent");
        }
    }
}
