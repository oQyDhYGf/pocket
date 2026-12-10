package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

final class MapServerServiceTest {
    @Test
    void voxelAreaClampDropsFarChunksButKeepsHonestRequests() {
        long[] honest = new long[49];
        int n = 0;
        for (int dz = -3; dz <= 3; dz++) {
            for (int dx = -3; dx <= 3; dx++) honest[n++] = ChunkPos.pack(100 + dx, 50 + dz);
        }
        assertEquals(49, MapServerService.clampToArea(honest, 256).length);

        long[] spread = {ChunkPos.pack(0, 0), ChunkPos.pack(5, 5), ChunkPos.pack(500, 0)};
        long[] clamped = MapServerService.clampToArea(spread, 256);
        assertEquals(2, clamped.length);
        assertFalse(Arrays.stream(clamped).anyMatch(p -> ChunkPos.getX(p) == 500));
    }

    @Test
    void voxelAreaEnforcementBlocksWideSingleAndCrossRequestSweeps() {
        // Single request: (0,0) and (20,0) exceed maxSpan=16 for maxArea=256 (even though
        // 21*1<256).
        long[] wide = {ChunkPos.pack(0, 0), ChunkPos.pack(20, 0), ChunkPos.pack(10, 0)};
        long[] clamped = MapServerService.clampToArea(wide, 256);
        assertEquals(2, clamped.length);
        assertFalse(Arrays.stream(clamped).anyMatch(p -> ChunkPos.getX(p) == 20));

        // Cross-request: second request far away within the rolling window must be rejected.
        Map<Long, Long> recent = new LinkedHashMap<>();
        long t0 = 1_000_000_000L;
        long[] req1 = {ChunkPos.pack(0, 0), ChunkPos.pack(1, 0)};
        long[] accepted1 = MapServerService.filterAreaWindow(new long[0], recent, req1, 64, t0);
        assertEquals(2, accepted1.length);

        long[] req2Far = {ChunkPos.pack(50, 50), ChunkPos.pack(51, 50)};
        long[] accepted2 =
                MapServerService.filterAreaWindow(new long[0], recent, req2Far, 64, t0 + 100_000L);
        assertEquals(0, accepted2.length);

        // After the rolling window expires, a new area is accepted again.
        long[] acceptedAfterExpiry =
                MapServerService.filterAreaWindow(
                        new long[0], recent, req2Far, 64, t0 + 3_000_000_000L);
        assertEquals(2, acceptedAfterExpiry.length);
    }

    @Test
    void selectiveCollectorSkipsEntitiesBlockEntitiesAndSkyLight() throws Exception {
        CompoundTag full = new CompoundTag();
        full.putInt("DataVersion", 9999);
        full.putString("Status", "minecraft:full");

        CompoundTag hms = new CompoundTag();
        hms.putLongArray("WORLD_SURFACE", new long[] {1L, 2L});
        hms.putLongArray("OCEAN_FLOOR", new long[] {9L, 9L});
        full.put("Heightmaps", hms);

        ListTag entities = new ListTag();
        CompoundTag e = new CompoundTag();
        e.putString("id", "minecraft:pig");
        entities.add(e);
        full.put("entities", entities);
        full.put("block_entities", entities.copy());

        ListTag sections = new ListTag();
        CompoundTag sec = new CompoundTag();
        sec.putByte("Y", (byte) 4);
        CompoundTag bs = new CompoundTag();
        ListTag pal = new ListTag();
        CompoundTag stone = new CompoundTag();
        stone.putString("Name", "minecraft:stone");
        pal.add(stone);
        bs.put("palette", pal);
        sec.put("block_states", bs);
        sec.putByteArray("BlockLight", new byte[2048]);
        sec.putByteArray("SkyLight", new byte[2048]);
        sec.put("biomes", new CompoundTag());
        sections.add(sec);
        full.put("sections", sections);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            NbtIo.write(full, out);
        }

        MapServerService.SelectiveChunkCollector collector =
                new MapServerService.SelectiveChunkCollector();
        try (DataInputStream in =
                new DataInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
            NbtIo.parse(in, collector, NbtAccounter.unlimitedHeap());
        }

        CompoundTag parsed = (CompoundTag) collector.getResult();
        assertNotNull(parsed);
        assertEquals(9999, parsed.getIntOr("DataVersion", 0));
        assertEquals("minecraft:full", parsed.getStringOr("Status", ""));
        assertFalse(parsed.contains("entities"));
        assertFalse(parsed.contains("block_entities"));
        CompoundTag parsedHm = parsed.getCompound("Heightmaps").orElseThrow();
        assertTrue(parsedHm.contains("WORLD_SURFACE"));
        assertFalse(parsedHm.contains("OCEAN_FLOOR"));
        CompoundTag parsedSec = parsed.getListOrEmpty("sections").getCompound(0).orElseThrow();
        assertEquals(4, parsedSec.getByteOr("Y", (byte) 0));
        assertTrue(parsedSec.contains("block_states"));
        // Block light is kept: the map shows what is lit.
        assertTrue(parsedSec.contains("BlockLight"));
        assertFalse(parsedSec.contains("SkyLight"));
        // Biomes are kept: the map tints grass, foliage and water by them.
        assertTrue(parsedSec.contains("biomes"));
    }

    @Test
    void aFastSyncPaysTokensFromTheChunkItIsNoLongerAllowed() {
        AtomicBoolean allowed = new AtomicBoolean(true);
        MapServerService.PlayerState player =
                new MapServerService.PlayerState(null, new MapServerConfig(), allowed::get);
        MapServerService.SurfaceBatch batch =
                new MapServerService.SurfaceBatch(
                        player,
                        Identifier.parse("minecraft:overworld"),
                        1,
                        new long[] {0L, 1L, 2L},
                        new long[3],
                        new long[3],
                        false,
                        true,
                        true);
        ArrayDeque<MapServerService.SurfaceBatch> queue = new ArrayDeque<>();
        queue.add(batch);
        MapTokenBucket tokens = player.surfaceTokens;
        tokens.take(tokens.tokens());

        // Allowed: served with no tokens, and ahead of the map view.
        assertTrue(MapServerService.fastSyncNext(queue));
        assertSame(batch, MapServerService.claimSlot(queue, true, tokens, CHECK, true));
        batch.count(0, MapServerService.SurfaceResult.present(1L, new byte[8]));
        assertEquals(0.0, tokens.tokens(), 1e-9, "A free chunk costs nothing, even a full one");

        // The setting is turned off mid-sync: the rest waits for tokens instead of failing.
        allowed.set(false);
        assertFalse(MapServerService.fastSyncNext(queue), "No longer ahead of the map view");
        assertNull(MapServerService.claimSlot(queue, true, tokens, CHECK, true));
        assertFalse(batch.cancelled());
        assertEquals(1, batch.cursor, "Nothing was skipped");
        tokens.refill(System.nanoTime() + 1_000_000_000L, 1);
        double before = tokens.tokens();
        assertSame(batch, MapServerService.claimSlot(queue, true, tokens, CHECK, true));
        assertEquals(before - CHECK, tokens.tokens(), 1e-9);
        // A paid chunk that sends its surface pays for the rest of it.
        batch.count(1, MapServerService.SurfaceResult.present(1L, new byte[8]));
        assertEquals(before - MapTokenBucket.SURFACE_COST, tokens.tokens(), 1e-6);
    }

    @Test
    void ioReadLimiterCapsInFlightPrioritizesViewAndSkipsCancelled() {
        MapServerService.IoReadLimiter limiter = new MapServerService.IoReadLimiter(2);
        List<String> started = new ArrayList<>();
        AtomicBoolean cancelledFlag = new AtomicBoolean(false);
        AtomicInteger cancels = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();

        // Fill the 2 in-flight slots with sync reads.
        limiter.enqueue(
                true,
                new MapServerService.IoReadLimiter.QueuedRead(
                        () -> false, () -> {}, () -> started.add("sync1"), t -> {}));
        limiter.enqueue(
                true,
                new MapServerService.IoReadLimiter.QueuedRead(
                        () -> false, () -> {}, () -> started.add("sync2"), t -> {}));
        assertEquals(List.of("sync1", "sync2"), started);
        assertEquals(2, limiter.inFlight());

        // Queue more sync reads (one cancelled before dispatch, one failing synchronously), a
        // front-queued follow-up sync read, and a map-view read.
        limiter.enqueue(
                true,
                new MapServerService.IoReadLimiter.QueuedRead(
                        cancelledFlag::get,
                        cancels::incrementAndGet,
                        () -> started.add("syncCancelled"),
                        t -> {}));
        limiter.enqueue(
                true,
                new MapServerService.IoReadLimiter.QueuedRead(
                        () -> false,
                        () -> {},
                        () -> {
                            throw new RuntimeException("boom");
                        },
                        t -> failures.incrementAndGet()));
        limiter.enqueue(
                true,
                new MapServerService.IoReadLimiter.QueuedRead(
                        () -> false, () -> {}, () -> started.add("sync3"), t -> {}));
        limiter.enqueueFront(
                true,
                new MapServerService.IoReadLimiter.QueuedRead(
                        () -> false, () -> {}, () -> started.add("syncFollowUp"), t -> {}));
        limiter.enqueue(
                false,
                new MapServerService.IoReadLimiter.QueuedRead(
                        () -> false, () -> {}, () -> started.add("view1"), t -> {}));
        cancelledFlag.set(true);
        assertEquals(2, started.size(), "Nothing new starts while at maxInFlight");

        // Finishing one slot dispatches the view read first.
        limiter.completed();
        assertEquals(List.of("sync1", "sync2", "view1"), started);
        assertEquals(2, limiter.inFlight());

        // Next slot dispatches the front-queued follow-up sync read ahead of the rest.
        limiter.completed();
        assertEquals(List.of("sync1", "sync2", "view1", "syncFollowUp"), started);
        assertEquals(2, limiter.inFlight());

        // Next slot skips the cancelled read, handles the failing read, and starts sync3.
        limiter.completed();
        assertEquals(List.of("sync1", "sync2", "view1", "syncFollowUp", "sync3"), started);
        assertEquals(1, cancels.get());
        assertEquals(1, failures.get());
        assertEquals(2, limiter.inFlight());

        limiter.completed();
        limiter.completed();
        assertEquals(0, limiter.inFlight());
    }

    @Test
    void ioReadLimiterHandlesImmediateCompletionsClearAndConcurrency() throws Exception {
        // Immediate completions must drain iteratively without overflowing the stack.
        MapServerService.IoReadLimiter syncLimiter = new MapServerService.IoReadLimiter(1);
        AtomicInteger ran = new AtomicInteger();
        syncLimiter.enqueue(
                true,
                new MapServerService.IoReadLimiter.QueuedRead(
                        () -> false, () -> {}, () -> {}, t -> {}));
        for (int i = 0; i < 2000; i++) {
            syncLimiter.enqueue(
                    true,
                    new MapServerService.IoReadLimiter.QueuedRead(
                            () -> false,
                            () -> {},
                            () -> {
                                ran.incrementAndGet();
                                syncLimiter.completed();
                            },
                            t -> {}));
        }
        syncLimiter.completed();
        assertEquals(2000, ran.get());
        assertEquals(0, syncLimiter.inFlight());

        // clear() drops queued reads so they never start.
        MapServerService.IoReadLimiter clearLimiter = new MapServerService.IoReadLimiter(1);
        AtomicInteger startedAfterClear = new AtomicInteger();
        clearLimiter.enqueue(
                true,
                new MapServerService.IoReadLimiter.QueuedRead(
                        () -> false, () -> {}, () -> {}, t -> {}));
        clearLimiter.enqueue(
                true,
                new MapServerService.IoReadLimiter.QueuedRead(
                        () -> false, () -> {}, startedAfterClear::incrementAndGet, t -> {}));
        clearLimiter.clear();
        clearLimiter.completed();
        assertEquals(0, startedAfterClear.get());
        assertEquals(0, clearLimiter.inFlight());

        // Concurrent enqueue + async completion never exceeds maxInFlight or strands work.
        int total = 400;
        MapServerService.IoReadLimiter concurrent = new MapServerService.IoReadLimiter(8);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch done = new CountDownLatch(total);
        AtomicInteger peak = new AtomicInteger();
        try {
            for (int i = 0; i < total; i++) {
                boolean isSync = (i & 1) == 0;
                concurrent.enqueue(
                        isSync,
                        new MapServerService.IoReadLimiter.QueuedRead(
                                () -> false,
                                () -> {},
                                () -> {
                                    peak.accumulateAndGet(concurrent.inFlight(), Math::max);
                                    pool.execute(
                                            () -> {
                                                concurrent.completed();
                                                done.countDown();
                                            });
                                },
                                t -> done.countDown()));
            }
            assertTrue(done.await(10, TimeUnit.SECONDS), "All reads completed");
            assertTrue(peak.get() <= 8, "Never exceeded maxInFlight: " + peak.get());
            assertEquals(0, concurrent.inFlight());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void disconnectingAPlayerCancelsTheirBatches() {
        MapServerService.PlayerState player =
                new MapServerService.PlayerState(null, new MapServerConfig(), () -> true);
        MapServerService.SurfaceBatch batch =
                new MapServerService.SurfaceBatch(
                        player,
                        Identifier.parse("minecraft:overworld"),
                        1,
                        new long[] {0L},
                        new long[1],
                        new long[1],
                        false,
                        true,
                        true);
        player.syncSurfaces.add(batch);
        assertFalse(batch.cancelled());
        player.disconnect();
        assertTrue(batch.cancelled());
        assertFalse(player.hasWork());
    }

    private static final double CHECK = MapTokenBucket.CHECK_COST;
}
