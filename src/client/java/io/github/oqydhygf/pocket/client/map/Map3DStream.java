package io.github.oqydhygf.pocket.client.map;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.render.Map3DRenderState;
import io.github.oqydhygf.pocket.map.MapPayloads;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import io.github.oqydhygf.pocket.map.VoxelChunkData;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * Memory-only bounded LRU cache (default 96 MiB, never written to disk), off-thread decoder and
 * mesh builder, and GPU vertex buffer manager for 3D voxel chunks.
 *
 * <p>Data sources, in order: chunks the client has loaded are captured locally (no network); other
 * chunks are streamed from the server. Until a chunk's voxels arrive, a coarse preview built from
 * the 2D map surface is drawn, so the view is never empty.
 *
 * <p>Block edits never remove a chunk: it is marked stale, keeps drawing its current mesh, and is
 * rebuilt in place (locally when loaded, otherwise re-requested) — no holes or flicker. Rebuilds
 * wait until a chunk has been quiet for a moment and happen at most every few seconds per chunk, so
 * farms, redstone clocks or flowing water do not keep re-meshing it while the map is open. A
 * capture identical to what is drawn is dropped, and neighbors are only re-meshed when the chunk's
 * border columns changed.
 */
public final class Map3DStream {
    public static final long DEFAULT_MAX_BYTES = 96L * 1024 * 1024;
    private static final int MAX_IN_FLIGHT_BATCHES = 2;
    private static final int REQUEST_BATCH = 16;
    private static final int MAX_GPU_UPLOADS_PER_FRAME = 4;
    private static final int MAX_LOCAL_CAPTURES_PER_FRAME = 2;
    private static final int MAX_PREVIEW_BUILDS_PER_FRAME = 32;
    // Previews are small (one quad per column plus walls), so many can upload per frame.
    private static final int MAX_PREVIEW_UPLOADS_PER_FRAME = 32;
    private static final long REQUEST_TIMEOUT_NANOS = 20_000_000_000L;

    /**
     * How much longer a request is awaited per chunk asked about by it and the requests still
     * awaited before it: a server answers a request once all of it is done, and may be set to send
     * as little as one chunk a second.
     */
    private static final long TIMEOUT_NANOS_PER_AWAITED_CHUNK = 1_000_000_000L;

    private static final long UNAVAILABLE_RETRY_NANOS = 30_000_000_000L;

    /** A capture, mesh build or GPU upload that failed is retried after this long. */
    private static final long FAILED_RETRY_NANOS = 30_000_000_000L;

    /** Without a {@link #prepareFrame} for this long, the 3D view counts as closed. */
    private static final long HIDDEN_AFTER_NANOS = 1_000_000_000L;

    /** An edited chunk rebuilds once it has had no edits for this long... */
    private static final long STALE_QUIET_NANOS = 750_000_000L;

    /**
     * ...or, if it keeps changing, once it has been stale this long (the first change in a while)
     * or this long (while it goes on changing)...
     */
    private static final long STALE_FIRST_WAIT_NANOS = 1_000_000_000L;

    private static final long STALE_MAX_WAIT_NANOS = 5_000_000_000L;

    /** ...but never sooner than this after its previous rebuild. */
    private static final long MIN_REBUILD_INTERVAL_NANOS = 3_000_000_000L;

    /** Client-side data the stream can use without asking the server. */
    public interface LocalSource {
        /** A chunk the client currently has loaded in {@code dimension}, or {@code null}. */
        @Nullable LevelChunk loadedChunk(String dimension, int chunkX, int chunkZ);

        /** Copies the 2D map surface of a chunk if known; returns {@code false} otherwise. */
        boolean copySurface(
                String dimension,
                int chunkX,
                int chunkZ,
                byte[] colors,
                short[] heights,
                int[] blocks);

        /** Returns {@code true} if the 2D tile for this chunk is currently loading from disk. */
        default boolean isSurfaceLoading(String dimension, int chunkX, int chunkZ) {
            return false;
        }
    }

    private record ChunkKey(String dimension, long chunkPos) {}

    /** A finished mesh build; {@code mesh} is {@code null} when the build failed. */
    private record ReadyMesh(
            ChunkKey key,
            Entry entry,
            int dataVersion,
            int roofTop,
            boolean preview,
            VoxelMeshBuilder.@Nullable BuiltMesh mesh) {}

    /** A finished decode or capture; {@code voxels} is {@code null} when it failed. */
    private record ReadyVoxels(
            ChunkKey key,
            Entry entry,
            int staleVersion,
            boolean fromServer,
            @Nullable VoxelChunkData voxels) {}

    private static final class InFlight {
        final String dimension;
        final LongOpenHashSet remaining = new LongOpenHashSet();
        final long sentNanos;
        final long timeoutNanos;

        InFlight(String dimension, long[] chunks, long sentNanos, long timeoutNanos) {
            this.dimension = dimension;
            for (long c : chunks) remaining.add(c);
            this.sentNanos = sentNanos;
            this.timeoutNanos = timeoutNanos;
        }
    }

    private static final class Entry {
        VoxelChunkData voxels;
        boolean notGenerated;
        int dataVersion;
        int builtVersion;
        int builtRoofTop = Integer.MAX_VALUE;
        boolean meshing;
        // Staleness after block edits: keep drawing, rebuild in place.
        boolean stale;
        long staleSinceNanos;
        long lastEditNanos;
        long lastRebuildNanos;

        /** Changed while not drawn: refresh as soon as a capture slot is free, unthrottled. */
        boolean refreshOnShow;

        int staleVersion;
        int requestedStaleVersion;
        boolean capturing;
        long retryAfterNanos;
        long captureRetryAfterNanos;
        long meshRetryAfterNanos;
        // Preview from the 2D surface, drawn until real voxels are meshed.
        boolean previewTried;
        // The roof cut the preview was made for (it reads the caverns surface when cut).
        int previewRoofTop = Integer.MAX_VALUE;
        boolean previewMeshing;
        boolean previewOnGpu;
        long lastUsedFrame;
        GpuBuffer vertexBuffer;
        // Back-to-front order of its see-through quads, when it has any whose order matters.
        @Nullable TranslucentIndexBuffer translucent;
        int quadCount;
        int[] batches = new int[0];
        int gpuBytes;
        int minY = -64;
        int maxY = 320;

        boolean hasData() {
            return voxels != null || notGenerated;
        }

        int totalBytes() {
            return 96 + (voxels == null ? 0 : voxels.estimatedBytes()) + gpuBytes;
        }

        void closeGpu() {
            if (vertexBuffer != null) {
                if (!vertexBuffer.isClosed()) vertexBuffer.close();
                vertexBuffer = null;
            }
            if (translucent != null) {
                translucent.close();
                translucent = null;
            }
            quadCount = 0;
            batches = new int[0];
            gpuBytes = 0;
            previewOnGpu = false;
        }
    }

    private final ExecutorService mesher =
            Executors.newFixedThreadPool(
                    Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 2),
                    Thread.ofPlatform()
                            .daemon()
                            .priority(Thread.MIN_PRIORITY + 1)
                            .name("pocket-map-mesh-", 0)
                            .factory());

    private final LinkedHashMap<ChunkKey, Entry> cache = new LinkedHashMap<>(256, 0.75f, true);
    private final ConcurrentLinkedQueue<ReadyMesh> readyMeshes = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<ReadyMesh> readyPreviews = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<ReadyVoxels> readyVoxels = new ConcurrentLinkedQueue<>();
    private final AtomicInteger activeTasks = new AtomicInteger();
    private final Map<Integer, InFlight> inFlightRequests = new HashMap<>();
    private final LongOpenHashSet inFlightChunks = new LongOpenHashSet();
    private final byte[] surfaceColorsScratch = new byte[SurfaceData.COLUMNS];
    private final short[] surfaceHeightsScratch = new short[SurfaceData.COLUMNS];
    private final int[] surfaceBlocksScratch = new int[SurfaceData.COLUMNS];
    private volatile VoxelMeshBuilder.Appearance appearance;
    private boolean liveUpdates = true;
    private String inFlightDim;
    private int nextRequestId = 1;
    private int activeRoofTop = Integer.MAX_VALUE;

    private long maxBytes = DEFAULT_MAX_BYTES;
    private long usedBytes;
    private long frame;
    // Whether the 3D view is being drawn (prepareFrame ran recently); see tick().
    private boolean drawing;
    private long lastFrameNanos;
    private long meshesBuilt;
    private long localCaptures;
    private long chunksReceived;
    private int lastMissingCount = 1;
    // Whether chunks in view were left without 3D data last frame to stay within the budget.
    private boolean leftOut;

    /**
     * Sets how blocks look (models, textures, tints). A new appearance re-meshes every cached chunk
     * and redraws previews; nothing is meshed until one is set.
     */
    public void setAppearance(VoxelMeshBuilder.Appearance next) {
        if (next == appearance) return;
        appearance = next;
        for (Entry entry : cache.values()) {
            if (entry.voxels != null) entry.dataVersion++;
            if (entry.previewOnGpu || !entry.hasData()) {
                entry.previewTried = false;
            }
        }
    }

    /** Re-meshes every cached chunk with the current appearance (after a look setting changed). */
    public void invalidateMeshes() {
        for (Entry entry : cache.values()) {
            if (entry.voxels != null) entry.dataVersion++;
        }
    }

    /** When off, block edits no longer mark chunks for rebuilding while the 3D view is open. */
    public void setLiveUpdates(boolean enabled) {
        liveUpdates = enabled;
    }

    public void setMaxBytes(long maxBytes) {
        this.maxBytes = Math.max(8L * 1024 * 1024, maxBytes);
        evictIfNeeded();
    }

    /**
     * Cuts the roof off a ceiling dimension being viewed (The Nether's caverns): each column is
     * drawn only up to the floor under its first opening below {@code roofTop}, as {@link
     * VoxelChunkData#caveTop} picks it, which the 2D caverns view shows too. {@link
     * Integer#MAX_VALUE} draws everything. Only chunks drawn with another cut re-mesh, once they
     * are drawn, so switching dimensions keeps every other dimension's meshes.
     */
    public void setRoofCut(int roofTop) {
        this.activeRoofTop = roofTop;
    }

    public int roofCut() {
        return activeRoofTop;
    }

    public long usedBytes() {
        return usedBytes;
    }

    public long maxBytes() {
        return maxBytes;
    }

    public int cachedChunkCount() {
        return cache.size();
    }

    /** Meshes built from real voxel data (server-streamed or captured locally). */
    public long meshesBuilt() {
        return meshesBuilt;
    }

    public long localCaptures() {
        return localCaptures;
    }

    public long chunksReceived() {
        return chunksReceived;
    }

    public int inFlightCount() {
        return inFlightRequests.size();
    }

    /** Number of chunks in the current 3D view still awaiting voxels or meshes. */
    public int pendingVisibleCount() {
        return lastMissingCount;
    }

    /**
     * Whether the cache is full of chunks in view, so the last frame left others in view without 3D
     * data (shown from the 2D map) until some leave it or the cache grows.
     */
    public boolean leftOut() {
        return leftOut;
    }

    /**
     * Block state at a world position from cached voxels: -1 when the chunk has no voxel data, 0
     * for air, otherwise the global block state ID.
     */
    public int stateAt(String dimension, int x, int y, int z) {
        Entry entry = cache.get(new ChunkKey(dimension, ChunkPos.pack(x >> 4, z >> 4)));
        if (entry == null || entry.voxels == null) return -1;
        if (activeRoofTop != Integer.MAX_VALUE
                && y > entry.voxels.caveTop(x & 15, z & 15, activeRoofTop)) {
            return 0;
        }
        return entry.voxels.stateAt(x & 15, y, z & 15);
    }

    /** Whether a chunk currently has geometry (real or preview) on the GPU. */
    public boolean hasMesh(String dimension, int chunkX, int chunkZ) {
        Entry entry = cache.get(new ChunkKey(dimension, ChunkPos.pack(chunkX, chunkZ)));
        return entry != null
                && entry.vertexBuffer != null
                && !entry.vertexBuffer.isClosed()
                && entry.quadCount > 0;
    }

    /** The batches ({@code (key, quadCount)} pairs) of a chunk's mesh on the GPU, or none. */
    public int[] meshBatches(String dimension, int chunkX, int chunkZ) {
        Entry entry = cache.get(new ChunkKey(dimension, ChunkPos.pack(chunkX, chunkZ)));
        return entry == null || entry.vertexBuffer == null ? new int[0] : entry.batches.clone();
    }

    public boolean isSettled() {
        if (lastMissingCount > 0
                || !inFlightRequests.isEmpty()
                || !readyMeshes.isEmpty()
                || !readyPreviews.isEmpty()
                || !readyVoxels.isEmpty()
                || activeTasks.get() > 0) {
            return false;
        }
        long now = System.nanoTime();
        for (Entry entry : cache.values()) {
            if (entry.meshing || entry.capturing) return false;
            // Chunks out of view are re-meshed once they are drawn again, failed ones later.
            if (entry.voxels != null
                    && needsMesh(entry)
                    && entry.lastUsedFrame >= frame - 1
                    && now >= entry.meshRetryAfterNanos) {
                return false;
            }
        }
        return true;
    }

    private boolean needsMesh(Entry entry) {
        return entry.builtVersion < entry.dataVersion || entry.builtRoofTop != activeRoofTop;
    }

    /**
     * Marks a cached chunk stale after a live block edit. Its mesh keeps drawing until rebuilt data
     * replaces it, so edits never punch holes into the 3D view.
     */
    public void markStale(String dimension, int chunkX, int chunkZ) {
        markStale(dimension, chunkX, chunkZ, false);
    }

    /**
     * Marks a cached chunk stale. {@code reloaded} is for chunks that came back into range (always
     * refreshed); plain edits are ignored while live updates are off.
     */
    public void markStale(String dimension, int chunkX, int chunkZ, boolean reloaded) {
        if (dimension == null || cache.isEmpty() || (!reloaded && !liveUpdates)) return;
        Entry entry = cache.get(new ChunkKey(dimension, ChunkPos.pack(chunkX, chunkZ)));
        if (entry == null) return;
        long now = System.nanoTime();
        entry.staleVersion++;
        entry.lastEditNanos = now;
        if (!entry.stale) {
            entry.stale = true;
            entry.staleSinceNanos = now;
        }
    }

    /** Whether a stale chunk should be rebuilt now (quiet for a moment, rate limited). */
    static boolean staleDue(long now, long staleSince, long lastEdit, long lastRebuild) {
        if (lastRebuild != 0L && now - lastRebuild < MIN_REBUILD_INTERVAL_NANOS) return false;
        if (now - lastEdit >= STALE_QUIET_NANOS) return true;
        // Still changing (flowing water, a farm, a clock): the first rebuild in a while comes
        // quickly, later ones at most every few seconds.
        boolean rested = lastRebuild == 0L || now - lastRebuild >= STALE_MAX_WAIT_NANOS;
        return now - staleSince >= (rested ? STALE_FIRST_WAIT_NANOS : STALE_MAX_WAIT_NANOS);
    }

    /**
     * Registers an outgoing request (package-private for unit tests as well as {@link
     * #prepareFrame}).
     */
    int registerInFlight(String dimension, long[] batch, long nowNanos) {
        int reqId = nextRequestId++;
        inFlightDim = dimension;
        for (long p : batch) {
            inFlightChunks.add(p);
            Entry entry = cache.get(new ChunkKey(dimension, p));
            if (entry != null) entry.requestedStaleVersion = entry.staleVersion;
        }
        long timeout =
                REQUEST_TIMEOUT_NANOS + inFlightChunks.size() * TIMEOUT_NANOS_PER_AWAITED_CHUNK;
        inFlightRequests.put(reqId, new InFlight(dimension, batch, nowNanos, timeout));
        return reqId;
    }

    int inFlightChunkCount() {
        return inFlightChunks.size();
    }

    /** Handles a {@link MapPayloads.VoxelResponse} received on the client thread. */
    public void onVoxelResponse(MapPayloads.VoxelResponse payload) {
        InFlight sent = inFlightRequests.get(payload.requestId());
        // Only chunks still awaited from this request are taken: late answers to cancelled or
        // expired requests and anything a server sends unasked are dropped, so nothing piles up.
        if (sent == null || !sent.dimension.equals(payload.dimension().toString())) return;
        String dim = sent.dimension;
        long now = System.nanoTime();
        for (MapPayloads.VoxelEntry item : payload.entries()) {
            long packed = item.chunkPos();
            if (!sent.remaining.remove(packed)) continue;
            inFlightChunks.remove(packed);
            ChunkKey key = new ChunkKey(dim, packed);
            if (item.status() == SurfaceData.STATUS_NOT_GENERATED) {
                Entry entry = obtainEntry(key);
                usedBytes -= entry.totalBytes();
                entry.closeGpu();
                entry.voxels = null;
                entry.notGenerated = true;
                entry.dataVersion++;
                clearStaleIfAnswered(entry);
                usedBytes += entry.totalBytes();
                chunksReceived++;
                continue;
            }
            if (item.status() != SurfaceData.STATUS_PRESENT || item.compressedData().length == 0) {
                // Unavailable on the server: back off instead of re-requesting every frame, and
                // keep whatever (preview or stale mesh) is currently drawn. A stale chunk stays
                // stale, so it is asked for again after the wait.
                Entry entry = obtainEntry(key);
                entry.retryAfterNanos = now + UNAVAILABLE_RETRY_NANOS;
                continue;
            }
            // Inflate and unpack voxel data off the render thread to avoid frame stalls.
            Entry entry = obtainEntry(key);
            byte[] compressed = item.compressedData();
            int staleVer = entry.requestedStaleVersion;
            entry.capturing = true;
            boolean submitted =
                    submit(
                            () -> {
                                VoxelChunkData data = null;
                                try {
                                    data = VoxelChunkData.decodeDeflated(compressed);
                                } catch (IOException exception) {
                                    Pocket.LOGGER.warn(
                                            "Could not decode 3D voxel chunk: {}",
                                            exception.getMessage());
                                } finally {
                                    // Queued even on failure, so the chunk is never left capturing.
                                    readyVoxels.add(
                                            new ReadyVoxels(key, entry, staleVer, true, data));
                                }
                            });
            if (!submitted) {
                entry.capturing = false;
                entry.retryAfterNanos = now + UNAVAILABLE_RETRY_NANOS;
            }
        }
        if (sent.remaining.isEmpty()) {
            inFlightRequests.remove(payload.requestId());
        }
        evictIfNeeded();
    }

    /** Asks again about the chunks {@link MapClientService#forgetBackoffs} does. */
    void forgetBackoffs() {
        for (Entry entry : cache.values()) {
            entry.retryAfterNanos = 0L;
            if (!entry.notGenerated) continue;
            entry.notGenerated = false;
            entry.previewTried = false;
        }
    }

    private void clearStaleIfAnswered(Entry entry) {
        if (entry.stale && entry.staleVersion == entry.requestedStaleVersion) {
            entry.stale = false;
        }
    }

    private void applyVoxels(Entry entry, VoxelChunkData data) {
        usedBytes -= entry.totalBytes();
        entry.voxels = data;
        entry.notGenerated = false;
        entry.retryAfterNanos = 0L;
        entry.minY = data.minSectionY << 4;
        entry.maxY = (data.minSectionY + data.sectionCount) << 4;
        entry.dataVersion++;
        usedBytes += entry.totalBytes();
    }

    /**
     * Applies fresh voxels unless they match what is cached. Returns 0 when nothing changed, 1 when
     * only the chunk's interior changed, 2 when its border columns changed too.
     */
    private int applyChangedVoxels(Entry entry, VoxelChunkData data) {
        VoxelChunkData previous = entry.voxels;
        if (previous != null && previous.sameContent(data)) {
            entry.retryAfterNanos = 0L;
            return 0;
        }
        boolean bordersSame = previous != null && previous.sameBorders(data);
        applyVoxels(entry, data);
        return bordersSame ? 1 : 2;
    }

    /**
     * Meshes a batch of newly arrived chunks and their existing cached external neighbors once each
     * (never bumping dataVersion on siblings that arrived in the same batch).
     */
    private void scheduleBatchWithNeighbors(
            String dim, LongOpenHashSet arrived, LongOpenHashSet bordersChanged) {
        LongOpenHashSet externalNeighbors = new LongOpenHashSet();
        var it = bordersChanged.iterator();
        while (it.hasNext()) {
            long packed = it.nextLong();
            int cx = ChunkPos.getX(packed);
            int cz = ChunkPos.getZ(packed);
            long[] dirs = {
                ChunkPos.pack(cx - 1, cz),
                ChunkPos.pack(cx + 1, cz),
                ChunkPos.pack(cx, cz - 1),
                ChunkPos.pack(cx, cz + 1)
            };
            for (long nb : dirs) {
                if (!arrived.contains(nb)) externalNeighbors.add(nb);
            }
        }
        var ait = arrived.iterator();
        while (ait.hasNext()) {
            scheduleMesh(dim, ait.nextLong());
        }
        var nit = externalNeighbors.iterator();
        while (nit.hasNext()) {
            long nb = nit.nextLong();
            Entry entry = cache.get(new ChunkKey(dim, nb));
            if (entry != null && entry.voxels != null) {
                entry.dataVersion++;
                scheduleMesh(dim, nb);
            }
        }
    }

    /**
     * Runs a decode, capture or mesh task off-thread. Tasks queue their result in a {@code finally}
     * block (a {@code null} result when they fail), so a throwing task (e.g. a mod's block code)
     * never leaves its chunk marked busy.
     */
    private boolean submit(Runnable task) {
        activeTasks.incrementAndGet();
        try {
            mesher.execute(
                    () -> {
                        try {
                            task.run();
                        } catch (RuntimeException | LinkageError exception) {
                            Pocket.LOGGER.warn("3D map task failed: {}", exception.toString());
                        } finally {
                            activeTasks.decrementAndGet();
                        }
                    });
            return true;
        } catch (RejectedExecutionException exception) {
            activeTasks.decrementAndGet();
            return false;
        }
    }

    private void scheduleMesh(String dim, long packed) {
        // Nothing is meshed while the 3D view is closed; chunks re-mesh once drawn again.
        if (!drawing) return;
        ChunkKey key = new ChunkKey(dim, packed);
        Entry entry = cache.get(key);
        if (entry == null || entry.voxels == null || entry.meshing) return;
        int cx = ChunkPos.getX(packed);
        int cz = ChunkPos.getZ(packed);
        VoxelChunkData center = entry.voxels;
        VoxelChunkData[] around = new VoxelChunkData[9];
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx != 0 || dz != 0) {
                    around[VoxelMeshBuilder.aroundIndex(dx, dz)] = voxelsOf(dim, cx + dx, cz + dz);
                }
            }
        }
        VoxelMeshBuilder.Appearance look = appearance;
        if (look == null) return;
        int targetVersion = entry.dataVersion;
        int roofTop = activeRoofTop;
        // Looks that need the render thread (block entity models) are made ready first.
        for (int i = 0; i < center.sectionCount; i++) {
            VoxelChunkData.Section section = center.sectionByIndex(i);
            if (section == null) continue;
            for (int id : section.palette) look.prepare(id);
        }
        entry.meshing = true;
        boolean submitted =
                submit(
                        () -> {
                            VoxelMeshBuilder.BuiltMesh built = null;
                            try {
                                VoxelChunkData drawn = center;
                                if (roofTop != Integer.MAX_VALUE) {
                                    // Neighbors too: their border blocks decide which faces show.
                                    drawn = center.withoutRoof(roofTop);
                                    for (int i = 0; i < around.length; i++) {
                                        if (around[i] != null) {
                                            around[i] = around[i].withoutRoof(roofTop);
                                        }
                                    }
                                }
                                built =
                                        VoxelMeshBuilder.build(
                                                drawn, around, cx << 4, cz << 4, look);
                            } finally {
                                readyMeshes.add(
                                        new ReadyMesh(
                                                key, entry, targetVersion, roofTop, false, built));
                            }
                        });
        if (!submitted) entry.meshing = false;
    }

    private void schedulePreview(ChunkKey key, Entry entry, LocalSource source) {
        int cx = ChunkPos.getX(key.chunkPos);
        int cz = ChunkPos.getZ(key.chunkPos);
        VoxelMeshBuilder.Appearance look = appearance;
        if (look == null) return;
        // With the roof cut, the preview shows the 2D map's caverns surface.
        String surface =
                activeRoofTop == Integer.MAX_VALUE
                        ? key.dimension
                        : MapTileStore.cavesKey(key.dimension);
        entry.previewRoofTop = activeRoofTop;
        if (!source.copySurface(
                surface,
                cx,
                cz,
                surfaceColorsScratch,
                surfaceHeightsScratch,
                surfaceBlocksScratch)) {
            // Only stop retrying if the 2D tile is not currently loading from disk.
            if (!source.isSurfaceLoading(surface, cx, cz)) {
                entry.previewTried = true;
            }
            return;
        }
        entry.previewTried = true;
        byte[] colors = surfaceColorsScratch.clone();
        short[] heights = surfaceHeightsScratch.clone();
        int[] blocks = surfaceBlocksScratch.clone();
        int minH = Integer.MAX_VALUE;
        int maxH = Integer.MIN_VALUE;
        for (short h : heights) {
            if (h != SurfaceData.NO_HEIGHT) {
                if (h < minH) minH = h;
                if (h > maxH) maxH = h;
            }
        }
        if (minH <= maxH) {
            entry.minY = minH - 4;
            entry.maxY = maxH + 2;
        }
        entry.previewMeshing = true;
        boolean submitted =
                submit(
                        () -> {
                            VoxelMeshBuilder.BuiltMesh built = null;
                            try {
                                built =
                                        VoxelMeshBuilder.buildSurfacePreview(
                                                colors, 0, heights, 0, blocks, 0, cx << 4, cz << 4,
                                                look);
                            } finally {
                                readyPreviews.add(
                                        new ReadyMesh(
                                                key, entry, 0, Integer.MAX_VALUE, true, built));
                            }
                        });
        if (!submitted) entry.previewMeshing = false;
    }

    private void scheduleLocalCapture(ChunkKey key, Entry entry, LevelChunk chunk) {
        VoxelChunkData.LoadedSnapshot snap = VoxelChunkData.captureLoadedChunk(chunk);
        int version = entry.staleVersion;
        entry.capturing = true;
        localCaptures++;
        boolean submitted =
                submit(
                        () -> {
                            VoxelChunkData data = null;
                            try {
                                data = VoxelChunkData.fromLoadedSnapshot(snap);
                            } finally {
                                readyVoxels.add(new ReadyVoxels(key, entry, version, false, data));
                            }
                        });
        if (!submitted) entry.capturing = false;
    }

    private VoxelChunkData voxelsOf(String dim, int cx, int cz) {
        Entry e = cache.get(new ChunkKey(dim, ChunkPos.pack(cx, cz)));
        return e == null ? null : e.voxels;
    }

    private Entry obtainEntry(ChunkKey key) {
        Entry entry = cache.get(key);
        if (entry != null) return entry;
        return createEntry(key);
    }

    private Entry createEntry(ChunkKey key) {
        Entry entry = new Entry();
        entry.lastUsedFrame = frame;
        cache.put(key, entry);
        usedBytes += entry.totalBytes();
        return entry;
    }

    /**
     * Builds the frame's GPU draw list for the visible range: applies finished local captures and
     * decoded server chunks, uploads meshes, captures loaded chunks locally, requests the rest from
     * the server (closest to focus first, when {@code canRequest}), and shows surface previews for
     * chunks still on their way.
     */
    public List<Map3DRenderState.ChunkDraw> prepareFrame(
            String dimension,
            int minCx,
            int maxCx,
            int minCz,
            int maxCz,
            double focusChunkX,
            double focusChunkZ,
            boolean canRequest,
            LocalSource source) {
        frame++;
        long now = System.nanoTime();
        drawing = true;
        lastFrameNanos = now;
        applyReadyVoxels(now);
        uploadReadyMeshes(now);
        expireTimedOutRequests(now);
        // Chunks in view stay resident, so a view wider than the budget could fill memory with
        // them alone: once what cannot be evicted fills it, chunks without data get none.
        evictIfNeeded();
        boolean full = usedBytes > maxBytes;
        boolean skipped = false;

        // Cancel in-flight 3D requests if dimension changed or all scrolled out of view.
        if (!inFlightRequests.isEmpty()
                && (!dimension.equals(inFlightDim)
                        || !MapClientService.anyChunkInBounds(
                                inFlightChunks, minCx, maxCx, minCz, maxCz))) {
            cancelRequests();
        }

        List<Map3DRenderState.ChunkDraw> draws = new ArrayList<>();
        NearestChunks missing =
                canRequest ? new NearestChunks(REQUEST_BATCH, focusChunkX, focusChunkZ) : null;
        int totalMissing = 0;
        int captures = 0;
        int previews = 0;

        for (int cz = minCz; cz <= maxCz; cz++) {
            for (int cx = minCx; cx <= maxCx; cx++) {
                long packed = ChunkPos.pack(cx, cz);
                ChunkKey key = new ChunkKey(dimension, packed);
                Entry entry = cache.get(key);
                // A chunk that was not drawn last frame (3D just opened, or it scrolled into
                // view) shows changes made while unseen right away; the rebuild throttle is only
                // for chunks changing while you watch them.
                if (entry != null && entry.stale && entry.lastUsedFrame < frame - 1) {
                    entry.refreshOnShow = true;
                }
                if (entry != null) {
                    entry.lastUsedFrame = frame;
                    if (entry.vertexBuffer != null
                            && !entry.vertexBuffer.isClosed()
                            && entry.quadCount > 0) {
                        draws.add(
                                new Map3DRenderState.ChunkDraw(
                                        cx,
                                        cz,
                                        entry.minY,
                                        entry.maxY,
                                        entry.vertexBuffer,
                                        entry.quadCount,
                                        entry.batches,
                                        entry.translucent));
                    }
                    if (entry.voxels != null
                            && !entry.meshing
                            && needsMesh(entry)
                            && now >= entry.meshRetryAfterNanos) {
                        scheduleMesh(dimension, packed);
                    }
                }

                boolean hasData = entry != null && entry.hasData();
                boolean staleDue =
                        entry != null
                                && entry.stale
                                && (entry.refreshOnShow
                                        || staleDue(
                                                now,
                                                entry.staleSinceNanos,
                                                entry.lastEditNanos,
                                                entry.lastRebuildNanos));
                if (hasData && !staleDue) continue;

                // Coarse preview from the 2D surface while real voxels are on their way.
                if (!hasData
                        && previews < MAX_PREVIEW_BUILDS_PER_FRAME
                        && (entry == null
                                || (!entry.previewMeshing
                                        && (!entry.previewTried
                                                || entry.previewRoofTop != activeRoofTop)))) {
                    if (entry == null) entry = createEntry(key);
                    schedulePreview(key, entry, source);
                    previews++;
                }
                if (!canRequest || (entry != null && entry.capturing)) continue;
                if (full && !hasData) {
                    skipped = true;
                    continue;
                }

                // Chunks the client has loaded are captured locally: no server round trip.
                LevelChunk local = canRequest ? source.loadedChunk(dimension, cx, cz) : null;
                if (local != null) {
                    if (entry != null && now < entry.captureRetryAfterNanos) continue;
                    totalMissing++;
                    if (captures < MAX_LOCAL_CAPTURES_PER_FRAME) {
                        if (entry == null) entry = createEntry(key);
                        if (entry.stale) entry.lastRebuildNanos = now;
                        entry.refreshOnShow = false;
                        scheduleLocalCapture(key, entry, local);
                        captures++;
                    }
                    continue;
                }

                if (entry != null && now < entry.retryAfterNanos) continue;
                totalMissing++;
                if (inFlightRequests.size() >= MAX_IN_FLIGHT_BATCHES
                        || inFlightChunks.contains(packed)) continue;

                missing.offer(packed, cx, cz);
            }
        }

        lastMissingCount = totalMissing;
        leftOut = skipped;
        if (canRequest && missing.count() > 0 && inFlightRequests.size() < MAX_IN_FLIGHT_BATCHES) {
            Identifier dimId = Identifier.tryParse(dimension);
            if (dimId != null) {
                long[] batch = missing.toSortedArray();
                for (long p : batch) {
                    Entry requested = cache.get(new ChunkKey(dimension, p));
                    if (requested != null && requested.stale) {
                        requested.lastRebuildNanos = now;
                        requested.refreshOnShow = false;
                    }
                }
                int reqId = registerInFlight(dimension, batch, now);
                ClientPlayNetworking.send(new MapPayloads.VoxelRequest(dimId, reqId, batch));
            }
        }
        if (previews > 0 || captures > 0) evictIfNeeded();
        return draws;
    }

    private void expireTimedOutRequests(long now) {
        if (inFlightRequests.isEmpty()) return;
        Iterator<InFlight> it = inFlightRequests.values().iterator();
        while (it.hasNext()) {
            InFlight request = it.next();
            if (now - request.sentNanos < request.timeoutNanos) continue;
            it.remove();
            var rem = request.remaining.iterator();
            while (rem.hasNext()) inFlightChunks.remove(rem.nextLong());
        }
    }

    private void applyReadyVoxels(long now) {
        Map<String, LongOpenHashSet> arrivedByDim = null;
        Map<String, LongOpenHashSet> bordersByDim = null;
        ReadyVoxels ready;
        while ((ready = readyVoxels.poll()) != null) {
            Entry entry = ready.entry;
            entry.capturing = false;
            if (cache.get(ready.key) != entry) continue;
            if (ready.voxels == null) {
                if (ready.fromServer) entry.retryAfterNanos = now + UNAVAILABLE_RETRY_NANOS;
                else entry.captureRetryAfterNanos = now + FAILED_RETRY_NANOS;
                continue;
            }
            int change = applyChangedVoxels(entry, ready.voxels);
            if (ready.fromServer) {
                chunksReceived++;
                clearStaleIfAnswered(entry);
            } else if (entry.staleVersion == ready.staleVersion) {
                entry.stale = false;
            } else {
                // Edited again while capturing: rebuild once it settles (rate limited).
                entry.stale = true;
                entry.staleSinceNanos = now;
            }
            if (change == 0) continue;
            if (arrivedByDim == null) {
                arrivedByDim = new HashMap<>();
                bordersByDim = new HashMap<>();
            }
            arrivedByDim
                    .computeIfAbsent(ready.key.dimension, ignored -> new LongOpenHashSet())
                    .add(ready.key.chunkPos);
            LongOpenHashSet borders =
                    bordersByDim.computeIfAbsent(
                            ready.key.dimension, ignored -> new LongOpenHashSet());
            if (change == 2) borders.add(ready.key.chunkPos);
        }
        if (arrivedByDim != null) {
            evictIfNeeded();
            for (Map.Entry<String, LongOpenHashSet> e : arrivedByDim.entrySet()) {
                scheduleBatchWithNeighbors(e.getKey(), e.getValue(), bordersByDim.get(e.getKey()));
            }
        }
    }

    private void uploadReadyMeshes(long now) {
        int uploaded = drainMeshes(readyMeshes, MAX_GPU_UPLOADS_PER_FRAME, now);
        uploaded += drainMeshes(readyPreviews, MAX_PREVIEW_UPLOADS_PER_FRAME, now);
        if (uploaded > 0) evictIfNeeded();
    }

    private int drainMeshes(ConcurrentLinkedQueue<ReadyMesh> queue, int budget, long now) {
        int uploaded = 0;
        ReadyMesh ready;
        while (uploaded < budget && (ready = queue.poll()) != null) {
            Entry entry = ready.entry;
            if (ready.preview) {
                entry.previewMeshing = false;
            } else {
                entry.meshing = false;
            }
            // Drop results for entries evicted (or replaced) while the mesh was being built.
            if (cache.get(ready.key) != entry) continue;
            if (ready.mesh == null) {
                // The build failed (logged): keep what is drawn and try again later.
                if (!ready.preview) entry.meshRetryAfterNanos = now + FAILED_RETRY_NANOS;
                continue;
            }
            if (ready.preview) {
                // A real mesh (or newer data) always wins over a preview.
                if (entry.hasData() || (entry.vertexBuffer != null && !entry.previewOnGpu)) {
                    continue;
                }
            } else {
                if (ready.dataVersion < entry.builtVersion
                        || (ready.dataVersion == entry.builtVersion
                                && ready.roofTop == entry.builtRoofTop)) {
                    continue;
                }
                if (ready.mesh == VoxelMeshBuilder.BuiltMesh.TOO_LARGE) {
                    // Too much geometry to draw: keep what is drawn (its preview) until the
                    // chunk's data changes instead of retrying.
                    entry.builtVersion = ready.dataVersion;
                    entry.builtRoofTop = ready.roofTop;
                    continue;
                }
            }
            GpuBuffer buffer;
            try {
                buffer = createBuffer(ready.mesh);
            } catch (RuntimeException | OutOfMemoryError exception) {
                Pocket.LOGGER.warn("Could not upload 3D map chunk: {}", exception.toString());
                if (!ready.preview) entry.meshRetryAfterNanos = now + FAILED_RETRY_NANOS;
                continue;
            }
            TranslucentIndexBuffer translucent =
                    buffer == null ? null : createTranslucent(ready.mesh);
            if (!ready.preview) {
                entry.builtVersion = ready.dataVersion;
                entry.builtRoofTop = ready.roofTop;
                meshesBuilt++;
            }
            usedBytes -= entry.totalBytes();
            entry.closeGpu();
            if (buffer != null) {
                entry.vertexBuffer = buffer;
                entry.translucent = translucent;
                entry.quadCount = ready.mesh.quadCount();
                entry.batches = ready.mesh.batches();
                entry.gpuBytes =
                        ready.mesh.vertexBytes().length
                                + (translucent == null ? 0 : translucent.bytes());
            }
            entry.previewOnGpu = ready.preview;
            usedBytes += entry.totalBytes();
            uploaded++;
            // If newer data or (while it is drawn) a new roof cut arrived while meshing, schedule
            // another build.
            if (!ready.preview
                    && entry.voxels != null
                    && (entry.builtVersion < entry.dataVersion
                            || (entry.builtRoofTop != activeRoofTop
                                    && entry.lastUsedFrame >= frame - 1))) {
                scheduleMesh(ready.key.dimension, ready.key.chunkPos);
            }
        }
        return uploaded;
    }

    /** Uploads a mesh into a new GPU vertex buffer, or returns {@code null} when it is empty. */
    private static @Nullable GpuBuffer createBuffer(VoxelMeshBuilder.BuiltMesh mesh) {
        byte[] bytes = mesh.vertexBytes();
        if (mesh.quadCount() <= 0 || bytes.length == 0) return null;
        ByteBuffer direct = MemoryUtil.memAlloc(bytes.length);
        try {
            direct.put(bytes).flip();
            return RenderSystem.getDevice()
                    .createBuffer(
                            () -> "pocket map 3d chunk",
                            GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
                            direct);
        } finally {
            MemoryUtil.memFree(direct);
        }
    }

    /**
     * Allocates the index buffer that orders a mesh's see-through quads, or returns {@code null}
     * when it has none whose order matters or the buffer cannot be had (they then draw unsorted).
     */
    private static @Nullable TranslucentIndexBuffer createTranslucent(
            VoxelMeshBuilder.BuiltMesh mesh) {
        try {
            return TranslucentIndexBuffer.create(mesh.translucent());
        } catch (RuntimeException | OutOfMemoryError exception) {
            Pocket.LOGGER.warn("Could not order 3D map chunk: {}", exception.toString());
            return null;
        }
    }

    /** Called every client tick; see {@link #tick(long)}. */
    public void tick() {
        tick(System.nanoTime());
    }

    /**
     * Once the 3D view has not been drawn for a moment, finishes arrived data without meshing or
     * uploading it and trims the cache back to its budget, so nothing stays over budget, or keeps
     * growing, while the view is closed. Package-private for unit tests.
     */
    void tick(long now) {
        if (drawing && now - lastFrameNanos < HIDDEN_AFTER_NANOS) return;
        drawing = false;
        // No draw list can still hold a buffer, so no chunk counts as visible any more.
        frame += 2;
        applyReadyVoxels(now);
        discardReadyMeshes();
        expireTimedOutRequests(now);
        evictIfNeeded();
    }

    /** Drops finished meshes without uploading them; their chunks re-mesh once drawn again. */
    private void discardReadyMeshes() {
        ReadyMesh ready;
        while ((ready = readyMeshes.poll()) != null) ready.entry.meshing = false;
        while ((ready = readyPreviews.poll()) != null) {
            ready.entry.previewMeshing = false;
            ready.entry.previewTried = false;
        }
    }

    public void cancelRequests() {
        if (inFlightRequests.isEmpty()) return;
        inFlightRequests.clear();
        inFlightChunks.clear();
        inFlightDim = null;
        try {
            if (ClientPlayNetworking.canSend(MapPayloads.CancelRequest.TYPE)) {
                ClientPlayNetworking.send(
                        new MapPayloads.CancelRequest(MapPayloads.CANCEL_VOXEL, nextRequestId));
            }
        } catch (IllegalStateException ignored) {
        }
    }

    public void clearAll() {
        inFlightRequests.clear();
        inFlightChunks.clear();
        inFlightDim = null;
        readyMeshes.clear();
        readyPreviews.clear();
        readyVoxels.clear();
        for (Entry entry : cache.values()) {
            entry.closeGpu();
        }
        cache.clear();
        usedBytes = 0;
        lastMissingCount = 1;
        leftOut = false;
    }

    public void close() {
        clearAll();
        mesher.shutdownNow();
    }

    private void evictIfNeeded() {
        if (usedBytes <= maxBytes) return;
        Iterator<Map.Entry<ChunkKey, Entry>> it = cache.entrySet().iterator();
        while (usedBytes > maxBytes && it.hasNext()) {
            Entry evicted = it.next().getValue();
            // Chunks visible in the current or previous frame stay resident (no thrashing, and
            // never close a buffer that is queued for drawing); once the view is closed, tick()
            // trims everything back to the budget.
            if (evicted.lastUsedFrame >= frame - 1) continue;
            it.remove();
            usedBytes -= evicted.totalBytes();
            evicted.closeGpu();
        }
    }
}
