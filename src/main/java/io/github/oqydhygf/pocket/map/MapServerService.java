package io.github.oqydhygf.pocket.map;

import io.github.oqydhygf.pocket.Operators;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.collection.GenerationalCache;
import io.github.oqydhygf.pocket.mixin.ChunkMapMapAccessor;
import io.github.oqydhygf.pocket.mixin.SimpleRegionStorageAccessor;
import io.github.oqydhygf.pocket.waypoint.WaypointServerService;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongPredicate;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.TagType;
import net.minecraft.nbt.visitors.CollectToTag;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import org.jspecify.annotations.Nullable;

/**
 * Server half of the world map: answers 2D surface and 3D voxel requests without ever loading,
 * generating, or upgrading chunks into the level.
 *
 * <p>In-memory chunks: any {@link LevelChunk} the server still holds — including chunks demoted
 * below {@code FULL} and chunks waiting in {@code ChunkMap.pendingUnloads} for their unload save —
 * is sampled from memory on the server thread, because its stored copy may be older.
 *
 * <p>Storage read path: everything else is read through the server's own {@link ChunkMap} ({@link
 * SimpleRegionStorage} → {@link IOWorker}) via {@link MapStorageAccess} at {@code BACKGROUND}
 * priority. This sees unsaved writes sitting in {@code IOWorker.pendingWrites}, shares {@code
 * RegionFileStorage} safely with concurrent {@code .mca} writes, checks region existence before
 * opening so ungenerated regions never create empty {@code .mca} files, and yields to vanilla's
 * {@code FOREGROUND} chunk loads.
 *
 * <p>Old chunk data versions: chunks saved under an older {@code DataVersion} are upgraded
 * read-only off the server thread using {@link SimpleRegionStorage#upgradeChunkTag} on the bounded
 * map worker pool (never written back or loaded into the level). If upgrading fails or required
 * heightmaps are missing, the chunk is reported as {@link SurfaceData#STATUS_UNAVAILABLE}.
 *
 * <p>Modification stamps: an in-memory chunk carries a live stamp (bit 63) in a field added by
 * {@code LevelChunkMapStampMixin}; block and biome changes only clear that field and a fresh stamp
 * is assigned lazily the next time the chunk is served, so it stays stable while the chunk is
 * unchanged. Stored chunks use a disk stamp combining the region file's chunk sector offset and
 * Unix timestamp (bit 62), read from the in-RAM region header without decompressing chunk NBT.
 * Every cache entry for a stored chunk is revalidated against that header stamp before use.
 */
public final class MapServerService {
    private static final long LIVE_STAMP_BIT = 0x8000_0000_0000_0000L;
    private static final long DISK_STAMP_BIT = 0x4000_0000_0000_0000L;
    private static final int MAX_QUEUED_BATCHES_PER_PLAYER = 8;
    private static final int WORKER_THREADS =
            Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 2, 8);

    /**
     * Chunks the map pipeline may hold in flight at once, across all players. Storage reads wait in
     * {@link #ioLimiter} so {@code IOWorker}'s {@code BACKGROUND} queue stays short (at most
     * {@value #MAX_IN_FLIGHT_IO} reads ahead of vanilla chunk saves), while scaling total queued
     * work with {@link #WORKER_THREADS} keeps all decode workers fed between server ticks.
     */
    private static final int MAX_QUEUED_TASKS = WORKER_THREADS * 64;

    /**
     * Maximum concurrent storage reads submitted to {@code IOWorker}'s {@code BACKGROUND} queue at
     * once. Kept small so vanilla's chunk saves and map-view reads never wait behind a long line of
     * map sync reads.
     */
    private static final int MAX_IN_FLIGHT_IO = 32;

    private static final int CAPS_CHECK_INTERVAL_TICKS = 20;
    private static final int MAX_VOXEL_PACKET_BYTES = 384 * 1024;

    /** Server thread time per tick shared by every player's map requests. */
    private static final long TICK_BUDGET_NANOS = 500_000L;

    private static final long SURFACE_CACHE_BYTES = 16L * 1024 * 1024;
    private static final long VOXEL_CACHE_BYTES = 32L * 1024 * 1024;

    /**
     * Largest uncompressed data deflated into one client blob: deflate adds at most a few bytes per
     * 16 KiB, so the result stays within {@link MapPayloads#MAX_CLIENTBOUND_BLOB}.
     */
    private static final int MAX_RAW_BLOB_BYTES = MapPayloads.MAX_CLIENTBOUND_BLOB - 4096;

    private static final long VOXEL_WINDOW_NANOS = 2_000_000_000L;

    /** Least time between two of a player's region listings, which each read a whole folder. */
    private static final long SYNC_LISTING_INTERVAL_NANOS = 5_000_000_000L;

    /** Surface tokens one region header read costs. */
    private static final double SYNC_HEADER_COST = 1.0;

    private static volatile MapServerConfig config = new MapServerConfig();
    private static volatile MinecraftServer activeServer;
    private static volatile MapServerConfig.Watcher configWatcher;
    private static final AtomicBoolean configCheckInFlight = new AtomicBoolean();

    private static final AtomicLong stampSequence =
            new AtomicLong((System.currentTimeMillis() & 0x0000_0FFF_FFFF_FFFFL) << 16);

    /** A cached chunk; {@code underRoof} for the caverns under a ceiling dimension's roof. */
    private record DimChunkKey(Identifier dim, long chunkPos, boolean underRoof) {
        DimChunkKey(Identifier dim, long chunkPos) {
            this(dim, chunkPos, false);
        }
    }

    /** A chunk's surface; {@code compactRaw} is {@code null} unless it is present. */
    private record SurfaceCacheEntry(long stamp, long hash, byte status, byte[] compactRaw) {}

    private record VoxelCacheEntry(long stamp, byte status, byte[] deflatedVoxels) {}

    /**
     * Bounded LRU caches. Entries are only reused when their stamp equals the chunk's current live
     * stamp (in memory) or region header stamp (stored).
     */
    private static final ByteLru<SurfaceCacheEntry> surfaceCache =
            new ByteLru<>(SURFACE_CACHE_BYTES, entry -> entry.compactRaw);

    private static final ByteLru<VoxelCacheEntry> voxelCache =
            new ByteLru<>(VOXEL_CACHE_BYTES, entry -> entry.deflatedVoxels);

    // Per-dimension precomputed read-only DataFixer context tags and storage contexts.
    private static final ConcurrentHashMap<Identifier, CompoundTag> dataFixContexts =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Identifier, StorageContext> storageContexts =
            new ConcurrentHashMap<>();
    // Section palette CompoundTags resolved to BlockStates. Bounded against junk palettes, but
    // states still in use stay cached however many others a world has.
    private static final GenerationalCache<CompoundTag, BlockState> paletteBlockStates =
            new GenerationalCache<>(4096, CompoundTag::copy);

    // Worker pool (bounded by queuedTasks backpressure), I/O read limiter (bounds IOWorker's
    // BACKGROUND queue), and outgoing response queue. Each server session gets fresh counters and
    // a fresh limiter; tasks decrement the ones they incremented, so stragglers from a stopped
    // session (singleplayer world switch) cannot skew the next session's backpressure.
    private static volatile ExecutorService workers;
    private static volatile AtomicInteger queuedTasks = new AtomicInteger();
    private static volatile IoReadLimiter ioLimiter = new IoReadLimiter(MAX_IN_FLIGHT_IO);
    private static final ConcurrentLinkedQueue<ReadyPacket> readyPackets =
            new ConcurrentLinkedQueue<>();

    // Per-player request state (server thread only, except the volatile cancel watermarks).
    private static final Map<ServerGamePacketListenerImpl, PlayerState> players = new HashMap<>();
    private static final Set<ServerGamePacketListenerImpl> knownVanillaClients = new HashSet<>();
    private static int tickCounter;

    /** {@code sync} marks surfaces read for a map sync, which needs a permission of its own. */
    private record ReadyPacket(
            ServerGamePacketListenerImpl conn, CustomPacketPayload payload, boolean sync) {
        ReadyPacket(ServerGamePacketListenerImpl conn, CustomPacketPayload payload) {
            this(conn, payload, false);
        }
    }

    /** What a worker needs to read one stored chunk; captured on the server thread. */
    private record StorageContext(
            ChunkMap chunkMap,
            int minY,
            int levelHeight,
            boolean hasCeiling,
            int logicalHeight,
            CompoundTag dataFixContext,
            Registry<Biome> biomes) {
        /** Biome registry ID for a stored biome name, or -1 when unknown. */
        int biomeId(String name) {
            Identifier id = Identifier.tryParse(name);
            if (id == null) return -1;
            Biome biome = biomes.getValue(id);
            return biome == null ? -1 : biomes.getId(biome);
        }
    }

    static final class PlayerState {
        final ServerGamePacketListenerImpl conn;
        // Whether the player may still sync fast, asked again for every chunk a fast sync serves.
        final BooleanSupplier fastSyncAllowed;
        final ArrayDeque<SurfaceBatch> surfaces = new ArrayDeque<>();
        // A map sync's batches, served only while the map view has none waiting.
        final ArrayDeque<SurfaceBatch> syncSurfaces = new ArrayDeque<>();
        final ArrayDeque<VoxelBatch> voxels = new ArrayDeque<>();
        // Per-dimension rolling window of recently accepted 3D chunks for cross-request area cap.
        final Map<Identifier, LinkedHashMap<Long, Long>> recentVoxels = new HashMap<>();
        volatile int minKeepSurfaceId;
        volatile int minKeepVoxelId;
        volatile int minKeepSyncId;
        volatile boolean disconnected;
        // A sync's latest region listing and header requests, waiting for their turn.
        MapPayloads.SyncRegionsRequest pendingListing;
        MapPayloads.SyncHeadersRequest pendingHeaders;
        long lastListingNanos;
        boolean listedBefore;
        final AtomicBoolean listingRunning = new AtomicBoolean();
        final AtomicBoolean headersRunning = new AtomicBoolean();
        int capsSignature = -1;
        // Whether the 3D view goes before surfaces on this player's next turn.
        boolean voxelsFirst;
        final MapTokenBucket surfaceTokens;
        final MapTokenBucket voxelTokens;

        PlayerState(ServerGamePacketListenerImpl conn, MapServerConfig cfg) {
            // The connection's player changes on respawn, so it is looked up each time.
            this(conn, cfg, () -> canFastSync(conn.player));
        }

        PlayerState(
                ServerGamePacketListenerImpl conn,
                MapServerConfig cfg,
                BooleanSupplier fastSyncAllowed) {
            this.conn = conn;
            this.fastSyncAllowed = fastSyncAllowed;
            long now = System.nanoTime();
            this.surfaceTokens = new MapTokenBucket(cfg.mapFillChunksPerSecond, now);
            this.voxelTokens = new MapTokenBucket(cfg.view3DChunksPerSecond, now);
        }

        void disconnect() {
            disconnected = true;
            surfaces.clear();
            syncSurfaces.clear();
            voxels.clear();
            pendingListing = null;
            pendingHeaders = null;
        }

        boolean hasWork() {
            return !surfaces.isEmpty()
                    || !voxels.isEmpty()
                    || !syncSurfaces.isEmpty()
                    || pendingListing != null
                    || pendingHeaders != null;
        }

        void refill(long now, MapServerConfig cfg) {
            surfaceTokens.refill(now, cfg.mapFillChunksPerSecond);
            voxelTokens.refill(now, cfg.view3DChunksPerSecond);
        }
    }

    /**
     * One client request. Every slot is completed exactly once (with an UNAVAILABLE result on any
     * failure) so the client always receives an answer; the last completion assembles the reply.
     */
    abstract static class Batch<R> {
        final PlayerState owner;
        final Identifier dimension;
        final int requestId;
        final long[] chunks;
        final R[] results;
        final AtomicInteger remaining;
        int cursor;

        Batch(PlayerState owner, Identifier dimension, int requestId, long[] chunks, R[] results) {
            this.owner = owner;
            this.dimension = dimension;
            this.requestId = requestId;
            this.chunks = chunks;
            this.results = results;
            this.remaining = new AtomicInteger(chunks.length);
        }

        abstract boolean cancelled();

        /** Moves the cancel watermark past this batch, so workers drop its results. */
        abstract void cancel();

        abstract R unavailable(int idx);

        /** Called once for each chunk result as it completes, with its slot. */
        void count(int idx, R result) {}

        /**
         * Whether this batch belongs to a background map sync (lower I/O priority than the view).
         */
        boolean isSync() {
            return false;
        }

        /** Whether its next chunk costs the player no tokens (a fast sync's, while allowed). */
        boolean free() {
            return false;
        }

        /** Called as slot {@code idx} is claimed, {@code free} or paid for with tokens. */
        void claimed(int idx, boolean free) {}

        /** Builds and queues the reply; runs on a worker thread. */
        abstract void assemble();
    }

    /**
     * Surface chunks, each unseen ({@code hash == 0}) or known by its hash and stamp; {@code sync}
     * for a map sync's, which has its own cancel watermark, and {@code fast} for a fast sync's,
     * which costs no tokens while the player may still sync fast.
     */
    static final class SurfaceBatch extends Batch<SurfaceResult> {
        final long[] hashes;
        final long[] stamps;
        final boolean underRoof;
        final boolean sync;
        final boolean fast;
        // The slots paid for with tokens, which settle the rest of a surface they send.
        private final boolean[] paid;

        SurfaceBatch(
                PlayerState owner,
                Identifier dimension,
                int requestId,
                long[] chunks,
                long[] hashes,
                long[] stamps,
                boolean underRoof,
                boolean sync,
                boolean fast) {
            super(owner, dimension, requestId, chunks, new SurfaceResult[chunks.length]);
            this.hashes = hashes;
            this.stamps = stamps;
            this.underRoof = underRoof;
            this.sync = sync;
            this.fast = fast;
            this.paid = new boolean[chunks.length];
        }

        @Override
        boolean isSync() {
            return sync;
        }

        /**
         * Asked as each chunk is served, so a fast sync whose permission was taken away (the
         * setting turned off, the player de-opped) pays tokens from then on, like any other sync.
         */
        @Override
        boolean free() {
            return fast && owner.fastSyncAllowed.getAsBoolean();
        }

        @Override
        void claimed(int idx, boolean free) {
            paid[idx] = !free;
        }

        @Override
        boolean cancelled() {
            return owner.disconnected
                    || requestId < (sync ? owner.minKeepSyncId : owner.minKeepSurfaceId);
        }

        @Override
        void cancel() {
            if (sync) {
                owner.minKeepSyncId = Math.max(owner.minKeepSyncId, requestId + 1);
            } else {
                owner.minKeepSurfaceId = Math.max(owner.minKeepSurfaceId, requestId + 1);
            }
        }

        @Override
        SurfaceResult unavailable(int idx) {
            return SurfaceResult.UNAVAILABLE;
        }

        @Override
        void count(int idx, SurfaceResult result) {
            if (paid[idx]) owner.surfaceTokens.settleCheck(result.compactRaw != null);
        }

        @Override
        void assemble() {
            assembleSurfaces(this);
        }
    }

    private static final class VoxelBatch extends Batch<MapPayloads.VoxelEntry> {
        VoxelBatch(PlayerState owner, Identifier dimension, int requestId, long[] chunks) {
            super(owner, dimension, requestId, chunks, new MapPayloads.VoxelEntry[chunks.length]);
        }

        @Override
        boolean cancelled() {
            return owner.disconnected || requestId < owner.minKeepVoxelId;
        }

        @Override
        void cancel() {
            owner.minKeepVoxelId = Math.max(owner.minKeepVoxelId, requestId + 1);
        }

        @Override
        MapPayloads.VoxelEntry unavailable(int idx) {
            return new MapPayloads.VoxelEntry(
                    chunks[idx], SurfaceData.STATUS_UNAVAILABLE, new byte[0]);
        }

        @Override
        void assemble() {
            assembleVoxels(this);
        }
    }

    /**
     * One chunk's answer: unchanged (the client's copy is current; {@code sendStamp} when the
     * client should learn its stamp), unavailable, or a status with the surface when present.
     */
    record SurfaceResult(
            boolean unchanged,
            boolean unavailable,
            byte status,
            long stamp,
            byte[] compactRaw,
            boolean sendStamp) {
        static final SurfaceResult UNAVAILABLE =
                new SurfaceResult(false, true, SurfaceData.STATUS_UNAVAILABLE, 0L, null, false);
        static final SurfaceResult NOT_GENERATED =
                new SurfaceResult(false, false, SurfaceData.STATUS_NOT_GENERATED, 0L, null, false);

        static SurfaceResult unchanged(long stamp, boolean sendStamp) {
            return new SurfaceResult(
                    true, false, SurfaceData.STATUS_PRESENT, stamp, null, sendStamp);
        }

        static SurfaceResult present(long stamp, byte[] compactRaw) {
            return new SurfaceResult(
                    false, false, SurfaceData.STATUS_PRESENT, stamp, compactRaw, false);
        }

        /**
         * The answer for a client holding {@code clientHash}/{@code clientStamp} (hash 0: unseen).
         */
        static SurfaceResult answer(
                byte status,
                long stamp,
                long hash,
                byte[] compactRaw,
                long clientHash,
                long clientStamp) {
            if (status == SurfaceData.STATUS_NOT_GENERATED) return NOT_GENERATED;
            if (status != SurfaceData.STATUS_PRESENT) return UNAVAILABLE;
            return clientHash != 0L && hash == clientHash
                    ? unchanged(stamp, clientStamp != stamp)
                    : present(stamp, compactRaw);
        }
    }

    /**
     * Surface decoded from storage. {@code cacheable} is true only for results tied to a stable
     * region header stamp (not for unsaved pending writes or failures).
     */
    private record LevelSurfaceResult(
            byte status,
            long stamp,
            long hash,
            byte[] compactRaw,
            byte[] colors,
            short[] heights,
            int[] blocks,
            int[] columns,
            int[] layers,
            boolean cacheable) {
        static LevelSurfaceResult of(byte status, long stamp) {
            return new LevelSurfaceResult(
                    status, stamp, 0L, null, null, null, null, null, null, isDiskStamp(stamp));
        }

        static LevelSurfaceResult unavailable() {
            return new LevelSurfaceResult(
                    SurfaceData.STATUS_UNAVAILABLE,
                    0L,
                    0L,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    false);
        }
    }

    private MapServerService() {}

    public static void register() {
        MapPayloads.register();
        MapServerCommand.register();
        ServerLifecycleEvents.SERVER_STARTING.register(MapServerService::onServerStarting);
        ServerLifecycleEvents.SERVER_STOPPED.register(MapServerService::onServerStopped);
        ServerPlayConnectionEvents.DISCONNECT.register(
                (handler, server) ->
                        server.execute(
                                () -> {
                                    PlayerState removed = players.remove(handler);
                                    if (removed != null) removed.disconnect();
                                    knownVanillaClients.remove(handler);
                                }));
        ServerTickEvents.END_SERVER_TICK.register(MapServerService::onEndServerTick);

        ServerPlayNetworking.registerGlobalReceiver(
                MapPayloads.SurfaceRequest.TYPE,
                (payload, context) ->
                        handleSurfaceRequest(context.player(), payload, false, false));
        ServerPlayNetworking.registerGlobalReceiver(
                MapPayloads.SyncSurfaceRequest.TYPE,
                (payload, context) ->
                        handleSurfaceRequest(
                                context.player(), payload.request(), true, payload.fast()));
        ServerPlayNetworking.registerGlobalReceiver(
                MapPayloads.SyncRegionsRequest.TYPE,
                (payload, context) -> handleSyncRegionsRequest(context.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(
                MapPayloads.SyncHeadersRequest.TYPE,
                (payload, context) -> handleSyncHeadersRequest(context.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(
                MapPayloads.VoxelRequest.TYPE,
                (payload, context) -> handleVoxelRequest(context.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(
                MapPayloads.CancelRequest.TYPE,
                (payload, context) -> handleCancel(context.player(), payload));
    }

    private static void onServerStarting(MinecraftServer server) {
        activeServer = server;
        SurfaceData.prepare();
        Path path = Pocket.configDir().resolve("server.json");
        MapServerConfig.Watcher watcher = new MapServerConfig.Watcher(path, Pocket.LOGGER::warn);
        configWatcher = watcher;
        config = watcher.loadInitial();
        resetSession();
        workers =
                Executors.newFixedThreadPool(
                        WORKER_THREADS,
                        Thread.ofPlatform()
                                .daemon()
                                .priority(Thread.MIN_PRIORITY)
                                .name("pocket-map-srv-", 0)
                                .factory());
    }

    private static void onServerStopped(MinecraftServer server) {
        activeServer = null;
        configWatcher = null;
        resetSession();
        ExecutorService pool = workers;
        workers = null;
        if (pool != null) pool.shutdownNow();
    }

    private static void resetSession() {
        configCheckInFlight.set(false);
        players.clear();
        knownVanillaClients.clear();
        readyPackets.clear();
        dataFixContexts.clear();
        storageContexts.clear();
        paletteBlockStates.clear();
        clearCaches();
        queuedTasks = new AtomicInteger();
        ioLimiter.clear();
        ioLimiter = new IoReadLimiter(MAX_IN_FLIGHT_IO);
    }

    public static MapServerConfig config() {
        return config;
    }

    /**
     * Changes the config in game ({@link MapServerCommand}): saves the change to the file, over any
     * edits made to it by hand since it was last read, then applies it.
     *
     * @return why it was not changed, or null once it is
     */
    static @Nullable String changeConfig(MinecraftServer server, Consumer<MapServerConfig> edit) {
        MapServerConfig.Watcher watcher = configWatcher;
        if (watcher == null) return "the world map service is not running";
        MapServerConfig.Edited edited = watcher.edit(edit);
        if (edited.config() != null) applyConfig(server, edited.config());
        return edited.problem();
    }

    /** Applies an updated config at runtime and notifies connected players (also used by tests). */
    public static void applyConfig(MinecraftServer server, MapServerConfig next) {
        next.clamp();
        config = next.copy();
        if (server != null) {
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                sendCapabilities(player);
            }
            WaypointServerService.onConfigChanged(server);
        }
    }

    public static void clearCaches() {
        surfaceCache.clear();
        voxelCache.clear();
    }

    private static long nextLiveStamp() {
        return LIVE_STAMP_BIT | (stampSequence.incrementAndGet() & 0x3FFF_FFFF_FFFF_FFFFL);
    }

    private static boolean isDiskStamp(long stamp) {
        return stamp > 0L && (stamp & DISK_STAMP_BIT) != 0L;
    }

    /**
     * Returns the {@link LevelChunk} the server still holds in memory for this position, including
     * chunks whose ticket level dropped below {@code FULL} and chunks queued for their unload save,
     * whose stored copy may be stale. Never loads anything. Server thread only.
     */
    private static LevelChunk inMemoryChunk(ServerLevel level, long packedPos) {
        LevelChunk now =
                level.getChunkSource()
                        .getChunkNow(ChunkPos.getX(packedPos), ChunkPos.getZ(packedPos));
        if (now != null) return now;
        ChunkMapMapAccessor chunkMap = (ChunkMapMapAccessor) level.getChunkSource().chunkMap;
        ChunkHolder holder = chunkMap.pocket$visibleHolder(packedPos);
        if (holder == null) holder = chunkMap.pocket$pendingUnloads().get(packedPos);
        if (holder == null) return null;
        return holder.getChunkIfPresentUnchecked(ChunkStatus.FULL) instanceof LevelChunk chunk
                ? chunk
                : null;
    }

    /** The chunk's live stamp, assigned lazily and kept until its next block change. */
    private static long liveStamp(LevelChunk chunk) {
        MapChunkStamp access = (MapChunkStamp) chunk;
        long stamp = access.pocket$mapStamp();
        if (stamp == 0L) {
            stamp = nextLiveStamp();
            access.pocket$setMapStamp(stamp);
        }
        return stamp;
    }

    private static boolean canFill(ServerPlayer player) {
        MapServerConfig cfg = config;
        return player != null
                && cfg.allowMapFill
                && (!cfg.mapFillOperatorsOnly || Operators.isOperator(player));
    }

    /** Syncing reveals everything filling can, all at once, so it needs both permissions. */
    private static boolean canSync(ServerPlayer player) {
        MapServerConfig cfg = config;
        return canFill(player)
                && cfg.allowMapSync
                && (!cfg.mapSyncOperatorsOnly || Operators.isOperator(player));
    }

    /**
     * A fast sync, past the player's rate limit, keeps the server's disk and map threads busy, so
     * it needs its own permission on top of syncing.
     */
    private static boolean canFastSync(ServerPlayer player) {
        MapServerConfig cfg = config;
        return canSync(player)
                && cfg.allowFastMapSync
                && (!cfg.fastMapSyncOperatorsOnly || Operators.isOperator(player));
    }

    private static byte fastSyncDenial(ServerPlayer player) {
        if (canFastSync(player)) return MapPayloads.DENY_NONE;
        if (!canSync(player)) return syncDenial(player);
        return config.allowFastMapSync ? MapPayloads.DENY_OPS_ONLY : MapPayloads.DENY_DISABLED;
    }

    private static byte syncDenial(ServerPlayer player) {
        if (canSync(player)) return MapPayloads.DENY_NONE;
        MapServerConfig cfg = config;
        return !cfg.allowMapFill || !cfg.allowMapSync
                ? MapPayloads.DENY_DISABLED
                : MapPayloads.DENY_OPS_ONLY;
    }

    /** Tells a client its map sync is not allowed, so it stops instead of waiting. */
    private static void denySync(ServerPlayer player, Identifier dimension, int requestId) {
        if (player == null || !ServerPlayNetworking.canSend(player, MapPayloads.SyncRegions.TYPE)) {
            return;
        }
        ServerPlayNetworking.send(
                player, new MapPayloads.SyncRegions(dimension, requestId, syncDenial(player)));
    }

    private static boolean can3D(ServerPlayer player) {
        MapServerConfig cfg = config;
        return player != null
                && cfg.allow3DView
                && (!cfg.view3DOperatorsOnly || Operators.isOperator(player));
    }

    /** Everything a capabilities packet depends on, so permission changes trigger a resend. */
    private static int capsSignature(ServerPlayer player) {
        MapServerConfig cfg = config;
        int hash = (canFill(player) ? 1 : 0) | (can3D(player) ? 2 : 0) | (cfg.allow3DView ? 4 : 0);
        hash = hash * 31 + fastSyncDenial(player);
        hash = hash * 31 + cfg.max3DAreaChunks;
        hash = hash * 31 + player.level().getServer().levelKeys().size();
        return hash & 0x7FFF_FFFF;
    }

    public static boolean sendCapabilities(ServerPlayer player) {
        if (!ServerPlayNetworking.canSend(player, MapPayloads.Capabilities.TYPE)) {
            knownVanillaClients.add(player.connection);
            return false;
        }
        knownVanillaClients.remove(player.connection);
        MapServerConfig cfg = config;
        boolean allow3D = can3D(player);
        byte deny3D =
                allow3D
                        ? MapPayloads.DENY_NONE
                        : !cfg.allow3DView ? MapPayloads.DENY_DISABLED : MapPayloads.DENY_OPS_ONLY;
        List<MapPayloads.Dimension> dims = new ArrayList<>();
        for (ServerLevel lvl : player.level().getServer().getAllLevels()) {
            dims.add(
                    new MapPayloads.Dimension(
                            lvl.dimension().identifier(), lvl.getMinY(), lvl.getHeight()));
        }
        ServerPlayNetworking.send(
                player,
                new MapPayloads.Capabilities(
                        canFill(player),
                        allow3D,
                        deny3D,
                        cfg.max3DAreaChunks,
                        dims,
                        fastSyncDenial(player)));
        playerState(player).capsSignature = capsSignature(player);
        return true;
    }

    private static PlayerState playerState(ServerPlayer player) {
        return players.computeIfAbsent(player.connection, conn -> new PlayerState(conn, config));
    }

    private static void handleCancel(ServerPlayer player, MapPayloads.CancelRequest payload) {
        PlayerState state = players.get(player.connection);
        if (state == null) return;
        int keep = payload.minKeepRequestId();
        if (payload.kind() == MapPayloads.CANCEL_SURFACE) {
            state.minKeepSurfaceId = Math.max(state.minKeepSurfaceId, keep);
            state.surfaces.removeIf(Batch::cancelled);
        } else if (payload.kind() == MapPayloads.CANCEL_VOXEL) {
            state.minKeepVoxelId = Math.max(state.minKeepVoxelId, keep);
            state.voxels.removeIf(Batch::cancelled);
        } else if (payload.kind() == MapPayloads.CANCEL_SYNC) {
            state.minKeepSyncId = Math.max(state.minKeepSyncId, keep);
            state.syncSurfaces.removeIf(Batch::cancelled);
            if (state.pendingListing != null && state.pendingListing.requestId() < keep) {
                state.pendingListing = null;
            }
            if (state.pendingHeaders != null && state.pendingHeaders.requestId() < keep) {
                state.pendingHeaders = null;
            }
        }
    }

    /**
     * Queues a batch, answering the oldest queued batch with UNAVAILABLE for its unprocessed chunks
     * when the per-player queue is full, so a client never waits on a silently dropped request.
     */
    private static <B extends Batch<?>> void enqueue(ArrayDeque<B> queue, B batch) {
        while (queue.size() >= MAX_QUEUED_BATCHES_PER_PLAYER) {
            Batch<?> oldest = queue.pollFirst();
            failRemaining(oldest);
        }
        queue.addLast(batch);
    }

    private static void handleSurfaceRequest(
            ServerPlayer player, MapPayloads.SurfaceRequest payload, boolean sync, boolean fast) {
        if (!canFill(player)
                || !ServerPlayNetworking.canSend(player, MapPayloads.SurfaceResponse.TYPE)) return;
        if (sync && !canSync(player)) {
            denySync(player, payload.dimension(), payload.requestId());
            return;
        }
        PlayerState state = playerState(player);
        int minKeep = sync ? state.minKeepSyncId : state.minKeepSurfaceId;
        if (payload.requestId() < minKeep) return;
        // Deduplicate chunk positions so a single request cannot trigger repeated storage reads.
        int[] unique = firstOccurrences(payload.chunks(), payload.chunks().length);
        if (unique.length == 0) return;
        long[] chunks = new long[unique.length];
        long[] hashes = new long[unique.length];
        long[] stamps = new long[unique.length];
        for (int i = 0; i < unique.length; i++) {
            chunks[i] = payload.chunks()[unique[i]];
            hashes[i] = payload.hashes()[unique[i]];
            stamps[i] = payload.stamps()[unique[i]];
        }
        enqueue(
                sync ? state.syncSurfaces : state.surfaces,
                new SurfaceBatch(
                        state,
                        payload.dimension(),
                        payload.requestId(),
                        chunks,
                        hashes,
                        stamps,
                        payload.underRoof(),
                        sync,
                        sync && fast && canFastSync(player)));
    }

    private static void handleSyncRegionsRequest(
            ServerPlayer player, MapPayloads.SyncRegionsRequest payload) {
        if (!ServerPlayNetworking.canSend(player, MapPayloads.SyncRegions.TYPE)) return;
        if (!canSync(player)) {
            denySync(player, payload.dimension(), payload.requestId());
            return;
        }
        PlayerState state = playerState(player);
        if (payload.requestId() < state.minKeepSyncId) return;
        state.pendingListing = payload;
    }

    private static void handleSyncHeadersRequest(
            ServerPlayer player, MapPayloads.SyncHeadersRequest payload) {
        if (!ServerPlayNetworking.canSend(player, MapPayloads.SyncHeaders.TYPE)) return;
        if (!canSync(player)) {
            denySync(player, payload.dimension(), payload.requestId());
            return;
        }
        PlayerState state = playerState(player);
        if (payload.requestId() < state.minKeepSyncId) return;
        long[] regions = payload.regions();
        int[] unique = firstOccurrences(regions, MapPayloads.MAX_SYNC_HEADER_REGIONS);
        long[] deduped = new long[unique.length];
        for (int i = 0; i < unique.length; i++) deduped[i] = regions[unique[i]];
        // A client awaits one answer at a time; a newer request replaces one not started yet.
        state.pendingHeaders =
                new MapPayloads.SyncHeadersRequest(
                        payload.dimension(), payload.requestId(), deduped, payload.fast());
    }

    /**
     * Starts a player's waiting region listing (at most one at a time, and one per {@value
     * #SYNC_LISTING_INTERVAL_NANOS} ns) and header read (one at a time, paid with surface tokens),
     * both off the server thread.
     */
    private static void startSyncWork(MinecraftServer server, PlayerState ps, long now) {
        ServerPlayer player = ps.conn.player;
        if (ps.pendingListing == null && ps.pendingHeaders == null) return;
        if (player == null || !canSync(player)) {
            MapPayloads.SyncRegionsRequest listing = ps.pendingListing;
            MapPayloads.SyncHeadersRequest headers = ps.pendingHeaders;
            ps.pendingListing = null;
            ps.pendingHeaders = null;
            if (listing != null) denySync(player, listing.dimension(), listing.requestId());
            else denySync(player, headers.dimension(), headers.requestId());
            return;
        }
        ExecutorService pool = workers;
        if (pool == null) return;

        MapPayloads.SyncRegionsRequest listing = ps.pendingListing;
        if (listing != null
                && !ps.listingRunning.get()
                && (!ps.listedBefore || now - ps.lastListingNanos >= SYNC_LISTING_INTERVAL_NANOS)) {
            ps.pendingListing = null;
            ServerLevel level = findLevel(server, listing.dimension());
            if (level == null) {
                // Nothing is saved for a dimension the server does not have.
                readyPackets.add(
                        new ReadyPacket(
                                ps.conn,
                                new MapPayloads.SyncRegions(
                                        listing.dimension(),
                                        listing.requestId(),
                                        MapPayloads.DENY_NONE)));
            } else {
                ps.listedBefore = true;
                ps.lastListingNanos = now;
                ps.listingRunning.set(true);
                Path folder = regionStorage(level).pocket$regionFolder();
                // Nearest to the player first, when they are in that dimension.
                boolean here = player.level() == level;
                int centerX = here ? player.chunkPosition().getRegionX() : 0;
                int centerZ = here ? player.chunkPosition().getRegionZ() : 0;
                try {
                    pool.execute(
                            () -> {
                                try {
                                    MapRegions.Listing found =
                                            MapRegions.list(
                                                    folder,
                                                    centerX,
                                                    centerZ,
                                                    MapPayloads.MAX_SYNC_REGIONS);
                                    readyPackets.add(
                                            new ReadyPacket(
                                                    ps.conn,
                                                    new MapPayloads.SyncRegions(
                                                            listing.dimension(),
                                                            listing.requestId(),
                                                            MapPayloads.DENY_NONE,
                                                            found.regions(),
                                                            found.sectors())));
                                } catch (IOException | RuntimeException exception) {
                                    Pocket.LOGGER.warn(
                                            "Could not list the regions of {}: {}",
                                            listing.dimension(),
                                            exception.toString());
                                } finally {
                                    ps.listingRunning.set(false);
                                }
                            });
                } catch (RejectedExecutionException exception) {
                    ps.listingRunning.set(false);
                }
            }
        }

        MapPayloads.SyncHeadersRequest headers = ps.pendingHeaders;
        if (headers != null && !ps.headersRunning.get()) {
            // Never more than the bucket holds, or a low configured rate would stall it forever.
            // A fast sync's reads are free, even while the player owes tokens.
            boolean free = headers.fast() && canFastSync(player);
            double cost =
                    free
                            ? 0.0
                            : Math.min(
                                    SYNC_HEADER_COST * Math.max(1, headers.regions().length),
                                    config.mapFillChunksPerSecond * MapTokenBucket.BURST_SECONDS);
            if (!free && !ps.surfaceTokens.has(cost)) return;
            ps.pendingHeaders = null;
            ServerLevel level = findLevel(server, headers.dimension());
            if (level == null || headers.regions().length == 0) {
                readyPackets.add(
                        new ReadyPacket(
                                ps.conn,
                                new MapPayloads.SyncHeaders(
                                        headers.dimension(),
                                        headers.requestId(),
                                        headers.regions(),
                                        new long[headers.regions().length][])));
                return;
            }
            ps.surfaceTokens.take(cost);
            ps.headersRunning.set(true);
            MapStorageAccess storage = regionStorage(level);
            IoReadLimiter limiter = ioLimiter;
            Runnable read =
                    () ->
                            storage.pocket$readRegionStampsBackground(headers.regions())
                                    .whenComplete(
                                            (stamps, error) -> {
                                                limiter.completed();
                                                ps.headersRunning.set(false);
                                                if (error != null) {
                                                    Pocket.LOGGER.debug(
                                                            "Could not read region headers of {}: {}",
                                                            headers.dimension(),
                                                            error.toString());
                                                }
                                                readyPackets.add(
                                                        new ReadyPacket(
                                                                ps.conn,
                                                                new MapPayloads.SyncHeaders(
                                                                        headers.dimension(),
                                                                        headers.requestId(),
                                                                        headers.regions(),
                                                                        stamps != null
                                                                                ? stamps
                                                                                : new long
                                                                                        [headers
                                                                                                .regions()
                                                                                                .length]
                                                                                        [])));
                                            });
            Runnable abandoned = () -> ps.headersRunning.set(false);
            limiter.enqueue(
                    true,
                    new IoReadLimiter.QueuedRead(
                            () -> ps.disconnected, abandoned, read, failure -> abandoned.run()));
        }
    }

    private static MapStorageAccess regionStorage(ServerLevel level) {
        IOWorker worker =
                ((SimpleRegionStorageAccessor) (Object) level.getChunkSource().chunkMap)
                        .pocket$worker();
        return (MapStorageAccess) (Object) worker;
    }

    private static void handleVoxelRequest(ServerPlayer player, MapPayloads.VoxelRequest payload) {
        if (!can3D(player) || !ServerPlayNetworking.canSend(player, MapPayloads.VoxelResponse.TYPE))
            return;
        PlayerState state = playerState(player);
        if (payload.requestId() < state.minKeepVoxelId) return;
        int maxArea = config.max3DAreaChunks;
        int[] unique = firstOccurrences(payload.chunks(), maxArea);
        long[] deduped = new long[unique.length];
        for (int i = 0; i < unique.length; i++) deduped[i] = payload.chunks()[unique[i]];
        long[] areaClamped = clampToArea(deduped, maxArea);
        if (areaClamped.length == 0) return;
        if (findLevel(player.level().getServer(), payload.dimension()) == null) {
            // Unknown dimension: queue it so the serving loop answers UNAVAILABLE, but keep it out
            // of the per-dimension area window, whose keys would otherwise be client-chosen.
            enqueue(
                    state.voxels,
                    new VoxelBatch(state, payload.dimension(), payload.requestId(), areaClamped));
            return;
        }
        long now = System.nanoTime();
        long[] allowed =
                filterPlayerVoxelWindow(state, payload.dimension(), areaClamped, maxArea, now);
        if (allowed.length < areaClamped.length) {
            // Answer chunks rejected by the rolling cross-request area cap as UNAVAILABLE so a
            // legitimate client that just teleported retries cleanly instead of hanging.
            List<MapPayloads.VoxelEntry> rejected = new ArrayList<>();
            outer:
            for (long c : areaClamped) {
                for (long a : allowed) {
                    if (a == c) continue outer;
                }
                rejected.add(
                        new MapPayloads.VoxelEntry(c, SurfaceData.STATUS_UNAVAILABLE, new byte[0]));
            }
            readyPackets.add(
                    new ReadyPacket(
                            state.conn,
                            new MapPayloads.VoxelResponse(
                                    payload.dimension(),
                                    payload.requestId(),
                                    List.copyOf(rejected))));
        }
        if (allowed.length == 0) return;
        enqueue(
                state.voxels,
                new VoxelBatch(state, payload.dimension(), payload.requestId(), allowed));
    }

    /** Mutable chunk-coordinate bounding box with area and span checks. */
    private static final class ChunkBounds {
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;

        void include(long chunk) {
            int cx = ChunkPos.getX(chunk);
            int cz = ChunkPos.getZ(chunk);
            if (cx < minX) minX = cx;
            if (cx > maxX) maxX = cx;
            if (cz < minZ) minZ = cz;
            if (cz > maxZ) maxZ = cz;
        }

        boolean fits(int cx, int cz, int maxSpan, long maxArea) {
            long w = (long) Math.max(maxX, cx) - Math.min(minX, cx) + 1L;
            long h = (long) Math.max(maxZ, cz) - Math.min(minZ, cz) + 1L;
            return w <= maxSpan && h <= maxSpan && w * h <= maxArea;
        }

        void copyFrom(ChunkBounds other) {
            minX = other.minX;
            maxX = other.maxX;
            minZ = other.minZ;
            maxZ = other.maxZ;
        }
    }

    /**
     * Filters a chunk array so all returned chunks (preserving priority order) fit within a
     * bounding box anchored at {@code chunks[0]} whose width, height, and area are bounded by
     * {@code maxAreaChunks}.
     */
    static long[] clampToArea(long[] chunks, int maxAreaChunks) {
        if (chunks.length == 0) return chunks;
        int maxSpan = Math.max(1, (int) Math.ceil(Math.sqrt(maxAreaChunks)));
        ChunkBounds bounds = new ChunkBounds();
        bounds.include(chunks[0]);
        long[] out = new long[chunks.length];
        out[0] = chunks[0];
        int n = 1;
        for (int i = 1; i < chunks.length; i++) {
            long chunk = chunks[i];
            if (bounds.fits(ChunkPos.getX(chunk), ChunkPos.getZ(chunk), maxSpan, maxAreaChunks)) {
                bounds.include(chunk);
                out[n++] = chunk;
            }
        }
        return n == out.length ? out : Arrays.copyOf(out, n);
    }

    /**
     * Enforces the 3D area limit across concurrent queued batches and a rolling {@value
     * #VOXEL_WINDOW_NANOS}-ns window so separate requests cannot stitch together an unbounded 3D
     * area. Allows a small panning slack (+2 chunks) across the rolling window for smooth 3D
     * panning while keeping queued batches strictly within {@code maxAreaChunks}.
     */
    static long[] filterAreaWindow(
            long[] existingQueued,
            Map<Long, Long> recentAccepted,
            long[] incoming,
            int maxAreaChunks,
            long nowNanos) {
        recentAccepted.entrySet().removeIf(e -> nowNanos - e.getValue() > VOXEL_WINDOW_NANOS);
        int maxSpan = Math.max(1, (int) Math.ceil(Math.sqrt(maxAreaChunks)));
        int rollingSpan = maxSpan + 2;
        long rollingArea = (long) rollingSpan * rollingSpan;

        ChunkBounds queued = new ChunkBounds();
        for (long c : existingQueued) queued.include(c);
        ChunkBounds rolling = new ChunkBounds();
        rolling.copyFrom(queued);
        for (long c : recentAccepted.keySet()) rolling.include(c);

        long[] out = new long[incoming.length];
        int n = 0;
        for (long c : incoming) {
            int cx = ChunkPos.getX(c);
            int cz = ChunkPos.getZ(c);
            if (!queued.fits(cx, cz, maxSpan, maxAreaChunks)
                    || !rolling.fits(cx, cz, rollingSpan, rollingArea)) {
                continue;
            }
            queued.include(c);
            rolling.include(c);
            recentAccepted.put(c, nowNanos);
            out[n++] = c;
        }
        return n == out.length ? out : Arrays.copyOf(out, n);
    }

    private static long[] filterPlayerVoxelWindow(
            PlayerState state, Identifier dim, long[] incoming, int maxAreaChunks, long nowNanos) {
        long[] queued =
                state.voxels.stream()
                        .filter(b -> b.dimension.equals(dim))
                        .flatMapToLong(b -> Arrays.stream(b.chunks, b.cursor, b.chunks.length))
                        .toArray();
        LinkedHashMap<Long, Long> recent =
                state.recentVoxels.computeIfAbsent(dim, ignored -> new LinkedHashMap<>());
        return filterAreaWindow(queued, recent, incoming, maxAreaChunks, nowNanos);
    }

    /** Indices of the first occurrence of each distinct chunk, at most {@code limit} of them. */
    private static int[] firstOccurrences(long[] chunks, int limit) {
        int[] out = new int[Math.min(chunks.length, limit)];
        int n = 0;
        outer:
        for (int i = 0; i < chunks.length && n < out.length; i++) {
            for (int j = 0; j < n; j++) {
                if (chunks[out[j]] == chunks[i]) continue outer;
            }
            out[n++] = i;
        }
        return n == out.length ? out : Arrays.copyOf(out, n);
    }

    private static void onEndServerTick(MinecraftServer server) {
        // First send completed packets generated by worker threads.
        ReadyPacket pkt;
        while ((pkt = readyPackets.poll()) != null) {
            ServerPlayer player = pkt.conn.player;
            if (!players.containsKey(pkt.conn) || player == null) continue;
            if (pkt.sync
                    && pkt.payload instanceof MapPayloads.SurfaceResponse surfaces
                    && !canSync(player)) {
                denySync(player, surfaces.dimension(), surfaces.requestId());
            } else if (mayReceive(player, pkt.payload)) {
                ServerPlayNetworking.send(player, pkt.payload);
            }
        }
        // Send capabilities once play channels finish negotiating, and again whenever a player's
        // permissions (operator status) or the config changed what they are allowed to do.
        boolean recheckCaps = ++tickCounter % CAPS_CHECK_INTERVAL_TICKS == 0;
        if (recheckCaps) pollConfigReload(server);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            PlayerState ps = players.get(player.connection);
            if (ps == null) {
                if (recheckCaps || !knownVanillaClients.contains(player.connection)) {
                    sendCapabilities(player);
                }
            } else if (ps.capsSignature < 0
                    || (recheckCaps && ps.capsSignature != capsSignature(player))) {
                sendCapabilities(player);
            }
        }
        if (workers == null || players.values().stream().noneMatch(PlayerState::hasWork)) return;

        MapServerConfig cfg = config;
        long now = System.nanoTime();
        long deadline = now + TICK_BUDGET_NANOS;
        for (PlayerState ps : players.values()) {
            if (!ps.hasWork()) continue;
            ps.refill(now, cfg);
            startSyncWork(server, ps, now);
        }

        // Round-robin across players within the shared per-tick time budget.
        boolean madeProgress = true;
        while (madeProgress && System.nanoTime() < deadline) {
            madeProgress = false;
            for (PlayerState ps : players.values()) {
                if (!ps.hasWork()) continue;
                if (System.nanoTime() >= deadline) break;
                // Surfaces and the 3D view take turns going first: a fast sync costs no tokens,
                // so it would otherwise take every free worker before the 3D view had a go.
                boolean voxelsFirst = ps.voxelsFirst;
                ps.voxelsFirst = !voxelsFirst;
                if (voxelsFirst
                        ? processOneVoxelChunk(server, ps) || processOneSurfaceChunk(server, ps)
                        : processOneSurfaceChunk(server, ps) || processOneVoxelChunk(server, ps)) {
                    madeProgress = true;
                }
            }
        }
    }

    /**
     * Checks config/pocket/server.json off-thread once per second for live permission edits; a
     * broken file keeps the settings in use.
     */
    private static void pollConfigReload(MinecraftServer server) {
        MapServerConfig.Watcher watcher = configWatcher;
        ExecutorService pool = workers;
        if (watcher == null || pool == null || !configCheckInFlight.compareAndSet(false, true)) {
            return;
        }
        try {
            pool.execute(
                    () -> {
                        try {
                            MapServerConfig reloaded = watcher.poll();
                            if (reloaded != null) {
                                server.execute(
                                        () -> {
                                            // Not over a change made in game since.
                                            if (activeServer == server
                                                    && watcher.isLatest(reloaded)) {
                                                applyConfig(server, reloaded);
                                            }
                                        });
                            }
                        } finally {
                            configCheckInFlight.set(false);
                        }
                    });
        } catch (RejectedExecutionException ignored) {
            configCheckInFlight.set(false);
        }
    }

    /**
     * Rechecks permission when a reply is sent, since workers may finish after the player lost
     * access to that feature (config reload or de-op).
     */
    private static boolean mayReceive(ServerPlayer player, CustomPacketPayload payload) {
        if (payload instanceof MapPayloads.SurfaceResponse) return canFill(player);
        if (payload instanceof MapPayloads.SyncHeaders) return canSync(player);
        if (payload instanceof MapPayloads.SyncRegions regions) {
            return regions.deny() != MapPayloads.DENY_NONE || canSync(player);
        }
        if (payload instanceof MapPayloads.VoxelResponse) return can3D(player);
        return true;
    }

    private static boolean workersSaturated() {
        return queuedTasks.get() >= MAX_QUEUED_TASKS;
    }

    private static ServerLevel findLevel(MinecraftServer server, Identifier dimId) {
        for (ServerLevel lvl : server.getAllLevels()) {
            if (lvl.dimension().identifier().equals(dimId)) return lvl;
        }
        return null;
    }

    private static CompoundTag dataFixContext(ServerLevel level) {
        return dataFixContexts.computeIfAbsent(
                level.dimension().identifier(),
                ignored ->
                        ChunkMap.getChunkDataFixContextTag(
                                level.dimension(),
                                level.getChunkSource().getGenerator().getTypeNameForDataFixer()));
    }

    private static StorageContext storageContext(ServerLevel level) {
        Identifier dimId = level.dimension().identifier();
        ChunkMap chunkMap = level.getChunkSource().chunkMap;
        StorageContext cached = storageContexts.get(dimId);
        if (cached != null && cached.chunkMap == chunkMap) return cached;
        var dimType = level.dimensionType();
        StorageContext fresh =
                new StorageContext(
                        chunkMap,
                        level.getMinY(),
                        level.getHeight(),
                        dimType.hasCeiling(),
                        dimType.logicalHeight(),
                        dataFixContext(level),
                        level.registryAccess().lookupOrThrow(Registries.BIOME));
        storageContexts.put(dimId, fresh);
        return fresh;
    }

    // ---------------------------------------------------------------------------------------
    // Batch plumbing
    // ---------------------------------------------------------------------------------------

    private static <R> void complete(Batch<R> batch, int idx, R result, boolean onServerThread) {
        batch.results[idx] = result;
        batch.count(idx, result);
        if (batch.remaining.decrementAndGet() != 0 || batch.cancelled()) return;
        if (!onServerThread) {
            assembleSafely(batch);
            return;
        }
        // Keep batch compression off the server thread.
        ExecutorService pool = workers;
        if (pool == null) {
            assembleSafely(batch);
            return;
        }
        try {
            pool.execute(() -> assembleSafely(batch));
        } catch (RejectedExecutionException exception) {
            assembleSafely(batch);
        }
    }

    private static void assembleSafely(Batch<?> batch) {
        try {
            batch.assemble();
        } catch (RuntimeException exception) {
            Pocket.LOGGER.warn("Could not assemble map reply: {}", exception.toString());
        }
    }

    /** Answers every not-yet-started chunk of a batch as UNAVAILABLE. */
    private static <R> void failRemaining(Batch<R> batch) {
        while (batch.cursor < batch.chunks.length) {
            completeUnavailable(batch, batch.cursor++);
        }
    }

    /**
     * Runs {@code task} on the map worker pool and completes the slot with its result, or with an
     * UNAVAILABLE result if it throws or the pool rejects it.
     */
    private static <R> void submit(Batch<R> batch, int idx, Callable<R> task) {
        ExecutorService pool = workers;
        if (pool == null) {
            completeUnavailable(batch, idx);
            return;
        }
        AtomicInteger counter = queuedTasks;
        counter.incrementAndGet();
        try {
            pool.execute(
                    () -> {
                        R result = null;
                        try {
                            if (batch.cancelled()) return;
                            result = task.call();
                        } catch (Throwable throwable) {
                            Pocket.LOGGER.debug(
                                    "Map request for chunk [{}, {}] failed: {}",
                                    ChunkPos.getX(batch.chunks[idx]),
                                    ChunkPos.getZ(batch.chunks[idx]),
                                    throwable.toString());
                        } finally {
                            counter.decrementAndGet();
                        }
                        if (batch.cancelled()) return;
                        complete(
                                batch,
                                idx,
                                result != null ? result : batch.unavailable(idx),
                                false);
                    });
        } catch (RejectedExecutionException exception) {
            counter.decrementAndGet();
            completeUnavailable(batch, idx);
        }
    }

    /**
     * Reads a chunk asynchronously at {@code BACKGROUND} priority on {@code IOWorker} (paced by
     * {@link #ioLimiter} so {@code IOWorker}'s queue stays short and map-view/3D reads jump ahead
     * of map sync reads) and runs {@code decode} on the map worker pool once I/O completes.
     */
    private static <R> void submitStorageRead(
            Batch<R> batch,
            int idx,
            StorageContext ctx,
            ChunkPos pos,
            LongPredicate skipStreamForStamp,
            Function<MapStorageAccess.RawChunk, R> decode) {
        ExecutorService pool = workers;
        if (pool == null) {
            completeUnavailable(batch, idx);
            return;
        }
        AtomicInteger counter = queuedTasks;
        IoReadLimiter limiter = ioLimiter;
        counter.incrementAndGet();
        Executor onWorkers = workerHop(batch, idx, counter);
        limiter.enqueue(
                batch.isSync(),
                new IoReadLimiter.QueuedRead(
                        () -> batch.cancelled() || counter != queuedTasks,
                        counter::decrementAndGet,
                        () ->
                                readRawAsync(ctx, pos, skipStreamForStamp)
                                        .whenComplete((raw, error) -> limiter.completed())
                                        .whenCompleteAsync(
                                                (raw, error) ->
                                                        decodeStored(
                                                                batch, idx, ctx, pos, decode,
                                                                counter, limiter, onWorkers, raw,
                                                                error),
                                                onWorkers),
                        throwable -> {
                            counter.decrementAndGet();
                            completeUnavailable(batch, idx);
                        }));
    }

    /**
     * Caps how many map storage reads sit in {@code IOWorker}'s {@code BACKGROUND} queue at once,
     * refilling as each read completes and always starting map-view / 3D reads ahead of map sync
     * reads.
     */
    static final class IoReadLimiter {
        record QueuedRead(
                BooleanSupplier cancelled,
                Runnable onCancel,
                Runnable start,
                Consumer<Throwable> onFail) {}

        private static final ThreadLocal<IoReadLimiter> PUMPING = new ThreadLocal<>();

        private final int maxInFlight;
        private final AtomicInteger inFlight = new AtomicInteger();
        private final ConcurrentLinkedDeque<QueuedRead> viewQueue = new ConcurrentLinkedDeque<>();
        private final ConcurrentLinkedDeque<QueuedRead> syncQueue = new ConcurrentLinkedDeque<>();

        IoReadLimiter(int maxInFlight) {
            this.maxInFlight = maxInFlight;
        }

        void enqueue(boolean sync, QueuedRead read) {
            (sync ? syncQueue : viewQueue).addLast(read);
            pump();
        }

        /**
         * Queues a follow-up read (e.g. an outdated chunk's full read) at the front of its lane.
         */
        void enqueueFront(boolean sync, QueuedRead read) {
            (sync ? syncQueue : viewQueue).addFirst(read);
            pump();
        }

        /**
         * Releases one I/O slot when a read finishes and immediately starts the next queued one.
         */
        void completed() {
            inFlight.decrementAndGet();
            pump();
        }

        void clear() {
            viewQueue.clear();
            syncQueue.clear();
        }

        int inFlight() {
            return inFlight.get();
        }

        private QueuedRead pollNext() {
            QueuedRead next = viewQueue.pollFirst();
            return next != null ? next : syncQueue.pollFirst();
        }

        private void pump() {
            // Avoid deep recursion when reads complete synchronously (e.g. during server shutdown):
            // the outer pump() loop picks up the freed slot iteratively.
            IoReadLimiter previous = PUMPING.get();
            if (previous == this) return;
            PUMPING.set(this);
            try {
                while (true) {
                    if (viewQueue.isEmpty() && syncQueue.isEmpty()) return;
                    int current = inFlight.get();
                    if (current >= maxInFlight) return;
                    if (!inFlight.compareAndSet(current, current + 1)) continue;
                    QueuedRead next = pollNext();
                    if (next == null) {
                        inFlight.decrementAndGet();
                        if (viewQueue.isEmpty() && syncQueue.isEmpty()) return;
                        continue;
                    }
                    if (next.cancelled.getAsBoolean()) {
                        inFlight.decrementAndGet();
                        next.onCancel.run();
                        continue;
                    }
                    try {
                        next.start.run();
                    } catch (Throwable throwable) {
                        inFlight.decrementAndGet();
                        next.onFail.accept(throwable);
                    }
                }
            } finally {
                if (previous == null) PUMPING.remove();
                else PUMPING.set(previous);
            }
        }
    }

    /**
     * Hops an {@code IOWorker} completion onto this session's current map pool. Completions that
     * arrive after the server stopped or restarted only release their slot on their own session's
     * counter; a rejected hop answers the chunk as UNAVAILABLE.
     */
    private static Executor workerHop(Batch<?> batch, int idx, AtomicInteger counter) {
        return runnable -> {
            ExecutorService active = workers;
            if (active == null || counter != queuedTasks) {
                counter.decrementAndGet();
                return;
            }
            try {
                active.execute(runnable);
            } catch (RejectedExecutionException exception) {
                counter.decrementAndGet();
                completeUnavailable(batch, idx);
            }
        };
    }

    /**
     * Decodes a finished storage read on a map worker and completes its slot. A disk read of a
     * chunk saved under an older DataVersion first chains one more {@code BACKGROUND} read for the
     * complete tag the read-only upgrade needs, rather than blocking this worker on it.
     */
    private static <R> void decodeStored(
            Batch<R> batch,
            int idx,
            StorageContext ctx,
            ChunkPos pos,
            Function<MapStorageAccess.RawChunk, R> decode,
            AtomicInteger counter,
            IoReadLimiter limiter,
            Executor onWorkers,
            MapStorageAccess.RawChunk raw,
            Throwable error) {
        R result = null;
        try {
            if (batch.cancelled() || error != null || raw == null) {
                closeRawStream(raw);
            } else if (raw.diskStream() != null) {
                CompoundTag tag = readSelectiveTag(raw);
                if (tag != null && isOutdated(tag)) {
                    limiter.enqueueFront(
                            batch.isSync(),
                            new IoReadLimiter.QueuedRead(
                                    () -> batch.cancelled() || counter != queuedTasks,
                                    counter::decrementAndGet,
                                    () ->
                                            readRawAsync(ctx, pos, null)
                                                    .whenComplete(
                                                            (fullRaw, fullError) ->
                                                                    limiter.completed())
                                                    .whenCompleteAsync(
                                                            (fullRaw, fullError) -> {
                                                                // Read here, not in decodeStored's
                                                                // arguments, so a cancel or failure
                                                                // closes the stream and still frees
                                                                // the slot.
                                                                MapStorageAccess.RawChunk full =
                                                                        null;
                                                                Throwable failure = fullError;
                                                                if (failure != null
                                                                        || batch.cancelled())
                                                                    closeRawStream(fullRaw);
                                                                else
                                                                    try {
                                                                        full = readFullTag(fullRaw);
                                                                    } catch (Throwable throwable) {
                                                                        failure = throwable;
                                                                    }
                                                                decodeStored(
                                                                        batch, idx, ctx, pos,
                                                                        decode, counter, limiter,
                                                                        onWorkers, full, failure);
                                                            },
                                                            onWorkers),
                                    throwable -> {
                                        counter.decrementAndGet();
                                        completeUnavailable(batch, idx);
                                    }));
                    // The continuation now owns this task's queue slot.
                    return;
                }
                if (tag != null) {
                    result =
                            decode.apply(
                                    new MapStorageAccess.RawChunk(tag, null, raw.stamp(), true));
                }
            } else {
                result = decode.apply(raw);
            }
        } catch (Throwable throwable) {
            closeRawStream(raw);
            Pocket.LOGGER.debug(
                    "Map storage request for chunk [{}, {}] failed: {}",
                    pos.x(),
                    pos.z(),
                    throwable.toString());
        }
        counter.decrementAndGet();
        if (batch.cancelled()) return;
        complete(batch, idx, result != null ? result : batch.unavailable(idx), false);
    }

    private static void closeRawStream(MapStorageAccess.RawChunk raw) {
        if (raw != null && raw.diskStream() != null) {
            try {
                raw.diskStream().close();
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * Common per-chunk server-thread step: drops cancelled/forbidden batches, applies the token
     * bucket and worker backpressure (unless {@code allowWhenSaturated} is true for instant
     * in-memory cache hits), and claims the next slot of the first live batch (its index is {@code
     * cursor - 1}), taking {@code cost} tokens. Returns {@code null} when nothing can be processed
     * now.
     */
    static <B extends Batch<?>> B claimSlot(
            ArrayDeque<B> queue,
            boolean allowed,
            MapTokenBucket tokens,
            double cost,
            boolean allowWhenSaturated) {
        while (!queue.isEmpty()) {
            B batch = queue.peekFirst();
            if (batch.cancelled() || batch.cursor >= batch.chunks.length) {
                queue.pollFirst();
                continue;
            }
            if (!allowed) {
                queue.pollFirst();
                // Workers already started on it drop their results.
                batch.cancel();
                continue;
            }
            boolean free = batch.free();
            if ((!free && !tokens.has(cost)) || (!allowWhenSaturated && workersSaturated())) {
                return null;
            }
            if (!free) tokens.take(cost);
            batch.claimed(batch.cursor, free);
            batch.cursor++;
            if (batch.cursor >= batch.chunks.length) queue.pollFirst();
            return batch;
        }
        return null;
    }

    private static void failUnknownDimension(ArrayDeque<?> queue, Batch<?> batch, int idx) {
        completeUnavailable(batch, idx);
        failRemaining(batch);
        queue.remove(batch);
    }

    private static <R> void completeUnavailable(Batch<R> batch, int idx) {
        complete(batch, idx, batch.unavailable(idx), true);
    }

    // ---------------------------------------------------------------------------------------
    // 2D surfaces
    // ---------------------------------------------------------------------------------------

    /**
     * Every chunk is charged a check up front and the rest of a full surface once it sends one
     * ({@link SurfaceBatch#count}), so unchanged checks are cheap and surfaces all cost the same.
     */
    private static boolean processOneSurfaceChunk(MinecraftServer server, PlayerState ps) {
        ServerPlayer player = ps.conn.player;
        ArrayDeque<SurfaceBatch> queue = ps.surfaces;
        SurfaceBatch req = claimSurfaceSlot(server, ps, queue, canFill(player));
        // A sync only gets what the map view leaves, but a fast sync costs no tokens: it goes on
        // while the map view waits for its own.
        if (req == null
                && !ps.syncSurfaces.isEmpty()
                && (ps.surfaces.isEmpty() || fastSyncNext(ps.syncSurfaces))) {
            queue = ps.syncSurfaces;
            boolean allowed = canSync(player);
            if (!allowed) {
                SurfaceBatch first = queue.peekFirst();
                denySync(player, first.dimension, first.requestId);
            }
            req = claimSurfaceSlot(server, ps, queue, allowed);
        }
        if (req == null) return false;
        int idx = req.cursor - 1;
        ServerLevel level = findLevel(server, req.dimension);
        if (level == null) {
            failUnknownDimension(queue, req, idx);
        } else {
            serveSurface(level, req, idx);
        }
        return true;
    }

    /**
     * Whether the next live batch of a sync queue is a fast sync's, dropping the finished and
     * cancelled ones before it.
     */
    static boolean fastSyncNext(ArrayDeque<SurfaceBatch> queue) {
        while (!queue.isEmpty()) {
            SurfaceBatch first = queue.peekFirst();
            if (!first.cancelled() && first.cursor < first.chunks.length) return first.free();
            queue.pollFirst();
        }
        return false;
    }

    private static SurfaceBatch claimSurfaceSlot(
            MinecraftServer server,
            PlayerState ps,
            ArrayDeque<SurfaceBatch> queue,
            boolean allowed) {
        SurfaceBatch peek = queue.peekFirst();
        boolean fastHit =
                peek != null && peek.cursor < peek.chunks.length && hasLiveSurfaceHit(server, peek);
        return claimSlot(queue, allowed, ps.surfaceTokens, MapTokenBucket.CHECK_COST, fastHit);
    }

    /** Whether the batch's next chunk is in memory and answerable without new work. */
    private static boolean hasLiveSurfaceHit(MinecraftServer server, SurfaceBatch batch) {
        ServerLevel level = findLevel(server, batch.dimension);
        if (level == null) return false;
        long packedPos = batch.chunks[batch.cursor];
        LevelChunk loaded = inMemoryChunk(level, packedPos);
        if (loaded == null) return false;
        long stamp = liveStamp(loaded);
        if (batch.hashes[batch.cursor] != 0L && batch.stamps[batch.cursor] == stamp) return true;
        SurfaceCacheEntry cached =
                surfaceCache.get(new DimChunkKey(batch.dimension, packedPos, batch.underRoof));
        return cached != null && cached.stamp == stamp;
    }

    private static void serveSurface(ServerLevel level, SurfaceBatch req, int idx) {
        long packedPos = req.chunks[idx];
        long clientHash = req.hashes[idx];
        long clientStamp = req.stamps[idx];
        boolean known = clientHash != 0L;
        DimChunkKey cacheKey = new DimChunkKey(req.dimension, packedPos, req.underRoof);
        SurfaceCacheEntry cached = surfaceCache.get(cacheKey);

        // 1. In-memory chunk (never older than storage): compare live stamps, then hashes.
        LevelChunk loaded = inMemoryChunk(level, packedPos);
        if (loaded != null) {
            long stamp = liveStamp(loaded);
            if (known && clientStamp == stamp) {
                complete(req, idx, SurfaceResult.unchanged(stamp, false), true);
                return;
            }
            if (cached != null && cached.stamp == stamp) {
                complete(req, idx, answer(cached, clientHash, clientStamp), true);
                return;
            }
            byte[] colors = new byte[SurfaceData.COLUMNS];
            short[] heights = new short[SurfaceData.COLUMNS];
            int[] blocks = new int[SurfaceData.COLUMNS];
            int[] columns = new int[SurfaceData.COLUMNS];
            int[] layers =
                    SurfaceData.sampleLoadedChunk(
                            loaded, colors, 0, heights, 0, blocks, columns, 0, req.underRoof);
            submit(
                    req,
                    idx,
                    () -> {
                        SurfaceCacheEntry entry =
                                new SurfaceCacheEntry(
                                        stamp,
                                        SurfaceData.hashCanonical(
                                                colors, 0, heights, 0, blocks, columns, 0, layers),
                                        SurfaceData.STATUS_PRESENT,
                                        encodeCompactRaw(colors, heights, blocks, columns, layers));
                        surfaceCache.put(cacheKey, entry);
                        return answer(entry, clientHash, clientStamp);
                    });
            return;
        }

        // 2. Stored chunk: one BACKGROUND IOWorker hop compares the region header stamp with the
        // client's stamp and our cached stamp; chunk NBT is only read when neither matches.
        StorageContext ctx = storageContext(level);
        ChunkPos pos = ChunkPos.unpack(packedPos);
        submitStorageRead(
                req,
                idx,
                ctx,
                pos,
                s -> (known && s == clientStamp) || (cached != null && s == cached.stamp),
                raw -> {
                    if (!raw.present()) return SurfaceResult.NOT_GENERATED;
                    if (raw.isStampOnly()) {
                        return known && raw.stamp() == clientStamp
                                ? SurfaceResult.unchanged(raw.stamp(), false)
                                : answer(cached, clientHash, clientStamp);
                    }
                    LevelSurfaceResult res = decodeSurface(ctx, pos, raw, req.underRoof);
                    if (res.cacheable) {
                        surfaceCache.put(
                                cacheKey,
                                new SurfaceCacheEntry(
                                        res.stamp, res.hash, res.status, res.compactRaw));
                    }
                    return SurfaceResult.answer(
                            res.status,
                            res.stamp,
                            res.hash,
                            res.compactRaw,
                            clientHash,
                            clientStamp);
                });
    }

    private static SurfaceResult answer(
            SurfaceCacheEntry entry, long clientHash, long clientStamp) {
        return SurfaceResult.answer(
                entry.status, entry.stamp, entry.hash, entry.compactRaw, clientHash, clientStamp);
    }

    private static void assembleSurfaces(SurfaceBatch req) {
        int n = req.chunks.length;
        // A batch of extremely varied surfaces can exceed what the client decodes; answer the
        // overflow as UNAVAILABLE so it is retried later.
        int rawBytes = 4;
        for (int i = 0; i < n; i++) {
            SurfaceResult r = req.results[i];
            if (r == null || r.unchanged || r.unavailable) continue;
            int size = 3 + (r.compactRaw != null ? 8 + r.compactRaw.length : 0);
            if (rawBytes + size > MAX_RAW_BLOB_BYTES) {
                req.results[i] = SurfaceResult.UNAVAILABLE;
            } else {
                rawBytes += size;
            }
        }
        BitSet unchangedBits = new BitSet(n);
        BitSet unavailableBits = new BitSet(n);
        List<Integer> stamped = new ArrayList<>();
        List<Integer> changed = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            SurfaceResult r = req.results[i];
            if (r == null || r.unavailable) {
                unavailableBits.set(i);
            } else if (r.unchanged) {
                unchangedBits.set(i);
                if (r.sendStamp && r.stamp != 0L) stamped.add(i);
            } else {
                changed.add(i);
            }
        }
        short[] stampedIdx = new short[stamped.size()];
        long[] stampedVal = new long[stamped.size()];
        for (int s = 0; s < stampedIdx.length; s++) {
            stampedIdx[s] = (short) (int) stamped.get(s);
            stampedVal[s] = req.results[stamped.get(s)].stamp;
        }

        byte[] changedCompressed = new byte[0];
        if (!changed.isEmpty()) {
            // Compress the whole batch together for maximum dictionary compression.
            ByteArrayOutputStream raw = new ByteArrayOutputStream(changed.size() * 160);
            try (DataOutputStream out = new DataOutputStream(raw)) {
                out.writeInt(changed.size());
                for (int i : changed) {
                    SurfaceResult r = req.results[i];
                    out.writeShort(i);
                    out.writeByte(r.status);
                    if (r.compactRaw != null) {
                        out.writeLong(r.stamp);
                        out.write(r.compactRaw);
                    }
                }
            } catch (IOException impossible) {
                throw new AssertionError(impossible);
            }
            changedCompressed =
                    req.fast
                            ? SurfaceData.deflateFast(raw.toByteArray(), raw.size())
                            : SurfaceData.deflate(raw.toByteArray(), raw.size());
        }

        readyPackets.add(
                new ReadyPacket(
                        req.owner.conn,
                        new MapPayloads.SurfaceResponse(
                                req.dimension,
                                req.requestId,
                                n,
                                unchangedBits,
                                unavailableBits,
                                stampedIdx,
                                stampedVal,
                                changedCompressed),
                        req.sync));
    }

    // ---------------------------------------------------------------------------------------
    // 3D voxels
    // ---------------------------------------------------------------------------------------

    private static boolean processOneVoxelChunk(MinecraftServer server, PlayerState ps) {
        VoxelBatch peek = ps.voxels.peekFirst();
        boolean fastHit =
                peek != null
                        && peek.cursor < peek.chunks.length
                        && hasLiveVoxelHit(server, peek.dimension, peek.chunks[peek.cursor]);
        VoxelBatch req = claimSlot(ps.voxels, can3D(ps.conn.player), ps.voxelTokens, 1.0, fastHit);
        if (req == null) return false;
        int idx = req.cursor - 1;
        ServerLevel level = findLevel(server, req.dimension);
        if (level == null) {
            failUnknownDimension(ps.voxels, req, idx);
        } else {
            serveVoxel(level, req, idx);
        }
        return true;
    }

    private static boolean hasLiveVoxelHit(MinecraftServer server, Identifier dim, long packedPos) {
        ServerLevel level = findLevel(server, dim);
        if (level == null) return false;
        LevelChunk loaded = inMemoryChunk(level, packedPos);
        if (loaded == null) return false;
        long stamp = liveStamp(loaded);
        VoxelCacheEntry cached = voxelCache.get(new DimChunkKey(dim, packedPos));
        return cached != null && cached.stamp == stamp;
    }

    private static void serveVoxel(ServerLevel level, VoxelBatch req, int idx) {
        long packedPos = req.chunks[idx];
        DimChunkKey cacheKey = new DimChunkKey(req.dimension, packedPos);

        LevelChunk loaded = inMemoryChunk(level, packedPos);
        if (loaded != null) {
            long stamp = liveStamp(loaded);
            VoxelCacheEntry cached = voxelCache.get(cacheKey);
            if (cached != null && cached.stamp == stamp) {
                complete(
                        req,
                        idx,
                        new MapPayloads.VoxelEntry(packedPos, cached.status, cached.deflatedVoxels),
                        true);
                return;
            }
            VoxelChunkData.LoadedSnapshot snap = VoxelChunkData.captureLoadedChunk(loaded);
            submit(
                    req,
                    idx,
                    () -> {
                        VoxelCacheEntry entry =
                                encodedVoxels(
                                        stamp,
                                        VoxelChunkData.fromLoadedSnapshot(snap).encodeDeflated());
                        voxelCache.put(cacheKey, entry);
                        return new MapPayloads.VoxelEntry(
                                packedPos, entry.status, entry.deflatedVoxels);
                    });
            return;
        }

        StorageContext ctx = storageContext(level);
        ChunkPos pos = ChunkPos.unpack(packedPos);
        VoxelCacheEntry cached = voxelCache.get(cacheKey);
        submitStorageRead(
                req,
                idx,
                ctx,
                pos,
                cached == null ? null : s -> s == cached.stamp,
                raw -> {
                    if (raw.isStampOnly()) {
                        return new MapPayloads.VoxelEntry(
                                packedPos, cached.status, cached.deflatedVoxels);
                    }
                    VoxelCacheEntry res = decodeVoxels(ctx, pos, raw);
                    // Failed reads carry no stamp; everything else is fixed by the stored stamp.
                    if (isDiskStamp(res.stamp)) voxelCache.put(cacheKey, res);
                    return new MapPayloads.VoxelEntry(packedPos, res.status, res.deflatedVoxels);
                });
    }

    private static void assembleVoxels(VoxelBatch req) {
        // Split into multiple clientbound packets if total compressed data nears the size cap.
        List<MapPayloads.VoxelEntry> batch = new ArrayList<>();
        int batchBytes = 0;
        for (int i = 0; i < req.results.length; i++) {
            MapPayloads.VoxelEntry e = req.results[i];
            if (e == null) e = req.unavailable(i);
            int size = 16 + e.compressedData().length;
            if (!batch.isEmpty() && batchBytes + size > MAX_VOXEL_PACKET_BYTES) {
                readyPackets.add(
                        new ReadyPacket(
                                req.owner.conn,
                                new MapPayloads.VoxelResponse(
                                        req.dimension, req.requestId, List.copyOf(batch))));
                batch.clear();
                batchBytes = 0;
            }
            batch.add(e);
            batchBytes += size;
        }
        if (!batch.isEmpty()) {
            readyPackets.add(
                    new ReadyPacket(
                            req.owner.conn,
                            new MapPayloads.VoxelResponse(
                                    req.dimension, req.requestId, List.copyOf(batch))));
        }
    }

    // ---------------------------------------------------------------------------------------
    // Storage decoding (worker threads)
    // ---------------------------------------------------------------------------------------

    private static CompletableFuture<MapStorageAccess.RawChunk> readRawAsync(
            StorageContext ctx, ChunkPos pos, LongPredicate skipStreamForStamp) {
        IOWorker worker = ((SimpleRegionStorageAccessor) (Object) ctx.chunkMap).pocket$worker();
        return ((MapStorageAccess) (Object) worker)
                .pocket$readChunkBackground(pos, skipStreamForStamp);
    }

    /** Reads the complete NBT tag from a raw chunk on a worker thread, closing any disk stream. */
    private static MapStorageAccess.RawChunk readFullTag(MapStorageAccess.RawChunk raw) {
        if (raw == null || !raw.present()) return null;
        if (raw.pendingTag() != null) {
            return new MapStorageAccess.RawChunk(raw.pendingTag(), null, raw.stamp(), true);
        }
        if (raw.diskStream() == null) return null;
        try (DataInputStream in = raw.diskStream()) {
            return new MapStorageAccess.RawChunk(NbtIo.read(in), null, raw.stamp(), true);
        } catch (IOException | RuntimeException exception) {
            // Corrupt NBT surfaces as ReportedNbtException; treat it like an unreadable chunk so
            // the batch still completes and releases its queue slot.
            return null;
        }
    }

    /** Parses only what the map needs from a stored chunk's stream, closing the stream. */
    private static CompoundTag readSelectiveTag(MapStorageAccess.RawChunk raw) throws IOException {
        try (DataInputStream in = raw.diskStream()) {
            SelectiveChunkCollector collector = new SelectiveChunkCollector();
            NbtIo.parse(in, collector, NbtAccounter.unlimitedHeap());
            return collector.getResult() instanceof CompoundTag tag ? tag : null;
        }
    }

    private static boolean isOutdated(CompoundTag tag) {
        int version = tag.getIntOr("DataVersion", 0);
        return version > 0 && version < SharedConstants.getCurrentVersion().dataVersion().version();
    }

    /** Stamp for data decoded from storage: the header stamp, or a fresh live stamp if unsaved. */
    private static long storedStamp(MapStorageAccess.RawChunk raw) {
        return isDiskStamp(raw.stamp()) ? raw.stamp() : nextLiveStamp();
    }

    /**
     * A stored chunk's already parsed tag, upgraded read-only when saved under an older DataVersion
     * (outdated disk reads arrive with their complete tag). Returns {@code null} when there is no
     * tag to decode.
     */
    private static CompoundTag parseChunkTag(StorageContext ctx, MapStorageAccess.RawChunk raw) {
        CompoundTag tag = raw.pendingTag();
        if (tag == null) return null;
        if (isOutdated(tag)) {
            int currentVersion = SharedConstants.getCurrentVersion().dataVersion().version();
            tag = ctx.chunkMap.upgradeChunkTag(tag, -1, ctx.dataFixContext, currentVersion);
        }
        return tag;
    }

    private static boolean isFullStatus(CompoundTag tag) {
        String status = tag.getStringOr("Status", "");
        return "minecraft:full".equals(status) || "full".equals(status);
    }

    /**
     * Reads a stored chunk's surface from storage without loading it into the level, blocking the
     * calling thread on {@code IOWorker}. Game tests use it to verify byte-identical surface
     * calculation; map requests go through {@link #submitStorageRead} instead.
     */
    public static byte[] computeSurfaceCanonicalFromStorage(ServerLevel level, ChunkPos pos) {
        StorageContext ctx = storageContext(level);
        MapStorageAccess.RawChunk raw = readRawAsync(ctx, pos, null).join();
        if (raw.diskStream() != null) {
            CompoundTag tag;
            try {
                tag = readSelectiveTag(raw);
            } catch (IOException exception) {
                return null;
            }
            if (tag != null && isOutdated(tag)) {
                MapStorageAccess.RawChunk full = readFullTag(readRawAsync(ctx, pos, null).join());
                tag = full == null ? null : full.pendingTag();
            }
            raw = new MapStorageAccess.RawChunk(tag, null, raw.stamp(), true);
        }
        LevelSurfaceResult res = decodeSurface(ctx, pos, raw, false);
        if (res.status != SurfaceData.STATUS_PRESENT || res.colors == null) return null;
        byte[] canonical = new byte[SurfaceData.MAX_CANONICAL_BYTES];
        int length =
                SurfaceData.writeCanonical(
                        res.colors,
                        0,
                        res.heights,
                        0,
                        res.blocks,
                        res.columns,
                        0,
                        res.layers,
                        canonical);
        return Arrays.copyOf(canonical, length);
    }

    /** A stored chunk's surface: its top, or with {@code underRoof} a ceiling's caverns. */
    private static LevelSurfaceResult decodeSurface(
            StorageContext ctx, ChunkPos pos, MapStorageAccess.RawChunk raw, boolean underRoof) {
        boolean caves = underRoof && ctx.hasCeiling;
        if (!raw.present()) return LevelSurfaceResult.of(SurfaceData.STATUS_NOT_GENERATED, 0L);
        try {
            CompoundTag tag = parseChunkTag(ctx, raw);
            if (tag == null) return LevelSurfaceResult.unavailable();
            long stamp = storedStamp(raw);
            if (!isFullStatus(tag)) {
                return LevelSurfaceResult.of(SurfaceData.STATUS_NOT_GENERATED, stamp);
            }
            long[] ws = null;
            long[] mb = null;
            long[] mbnl = null;
            if (!caves) {
                Optional<CompoundTag> hmOpt = tag.getCompound("Heightmaps");
                if (hmOpt.isEmpty()) return LevelSurfaceResult.unavailable();
                CompoundTag hmTag = hmOpt.get();
                ws = hmTag.getLongArray("WORLD_SURFACE").orElse(null);
                mb = hmTag.getLongArray("MOTION_BLOCKING").orElse(null);
                mbnl = hmTag.getLongArray("MOTION_BLOCKING_NO_LEAVES").orElse(null);
                if (ws == null && mb == null && mbnl == null) {
                    return LevelSurfaceResult.unavailable();
                }
            }

            NbtSectionLookup sections =
                    new NbtSectionLookup(
                            tag.getListOrEmpty("sections"), ctx.minY, ctx.levelHeight, ctx);
            byte[] colors = new byte[SurfaceData.COLUMNS];
            short[] heights = new short[SurfaceData.COLUMNS];
            int[] blocks = new int[SurfaceData.COLUMNS];
            int[] columns = new int[SurfaceData.COLUMNS];
            int[] layers =
                    SurfaceData.sampleFromStorage(
                            ws,
                            mb,
                            mbnl,
                            ctx.minY,
                            ctx.levelHeight,
                            caves,
                            ctx.logicalHeight,
                            sections,
                            colors,
                            0,
                            heights,
                            0,
                            blocks,
                            columns,
                            0);
            long hash =
                    SurfaceData.hashCanonical(colors, 0, heights, 0, blocks, columns, 0, layers);
            byte[] compact = encodeCompactRaw(colors, heights, blocks, columns, layers);
            return new LevelSurfaceResult(
                    SurfaceData.STATUS_PRESENT,
                    stamp,
                    hash,
                    compact,
                    colors,
                    heights,
                    blocks,
                    columns,
                    layers,
                    isDiskStamp(stamp));
        } catch (Exception exception) {
            Pocket.LOGGER.debug(
                    "Could not read unloaded chunk {} for map: {}", pos, exception.getMessage());
            return LevelSurfaceResult.unavailable();
        }
    }

    private static VoxelCacheEntry decodeVoxels(
            StorageContext ctx, ChunkPos pos, MapStorageAccess.RawChunk raw) {
        if (!raw.present()) {
            return new VoxelCacheEntry(0L, SurfaceData.STATUS_NOT_GENERATED, new byte[0]);
        }
        try {
            CompoundTag tag = parseChunkTag(ctx, raw);
            if (tag == null) {
                return new VoxelCacheEntry(0L, SurfaceData.STATUS_UNAVAILABLE, new byte[0]);
            }
            long stamp = storedStamp(raw);
            if (!isFullStatus(tag)) {
                return new VoxelCacheEntry(stamp, SurfaceData.STATUS_NOT_GENERATED, new byte[0]);
            }
            VoxelChunkData voxels =
                    VoxelChunkData.fromNbtSections(
                            tag.getListOrEmpty("sections"),
                            ctx.minY,
                            ctx.levelHeight,
                            ctx::biomeId);
            return encodedVoxels(stamp, voxels.encodeDeflated());
        } catch (Exception exception) {
            Pocket.LOGGER.debug(
                    "Could not read unloaded 3D chunk {}: {}", pos, exception.getMessage());
            return new VoxelCacheEntry(0L, SurfaceData.STATUS_UNAVAILABLE, new byte[0]);
        }
    }

    /**
     * A chunk's encoded voxels, or UNAVAILABLE when they exceed what the client decodes (tall
     * custom dimensions full of varied blocks), which would otherwise disconnect the client.
     */
    private static VoxelCacheEntry encodedVoxels(long stamp, byte[] deflated) {
        if (deflated.length <= MapPayloads.MAX_CLIENTBOUND_BLOB) {
            return new VoxelCacheEntry(stamp, SurfaceData.STATUS_PRESENT, deflated);
        }
        return new VoxelCacheEntry(stamp, SurfaceData.STATUS_UNAVAILABLE, new byte[0]);
    }

    private static byte[] encodeCompactRaw(
            byte[] colors, short[] heights, int[] blocks, int[] columns, int[] layers) {
        ByteArrayOutputStream raw = new ByteArrayOutputStream(320);
        try (DataOutputStream out = new DataOutputStream(raw)) {
            SurfaceData.writeCompactChunk(out, colors, 0, heights, 0);
            SurfaceData.writeBlockLayer(out, blocks, 0);
            SurfaceData.writeBlockLayer(out, columns, 0);
            SurfaceData.writeLayers(out, layers, layers.length);
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return raw.toByteArray();
    }

    /** A synchronized LRU map bounded by the approximate size of its values. */
    private static final class ByteLru<V> {
        private final LinkedHashMap<DimChunkKey, V> map = new LinkedHashMap<>(512, 0.75f, true);
        private final long maxBytes;
        private final Function<V, byte[]> data;
        private long bytes;

        ByteLru(long maxBytes, Function<V, byte[]> data) {
            this.maxBytes = maxBytes;
            this.data = data;
        }

        synchronized V get(DimChunkKey key) {
            return map.get(key);
        }

        synchronized void put(DimChunkKey key, V value) {
            V previous = map.put(key, value);
            if (previous != null) bytes -= size(previous);
            bytes += size(value);
            Iterator<V> eldest = map.values().iterator();
            while (bytes > maxBytes && eldest.hasNext()) {
                bytes -= size(eldest.next());
                eldest.remove();
            }
        }

        synchronized void clear() {
            map.clear();
            bytes = 0;
        }

        private int size(V value) {
            byte[] payload = data.apply(value);
            return 64 + (payload == null ? 0 : payload.length);
        }
    }

    /**
     * Streaming NBT collector that parses ONLY {@code DataVersion}, {@code Status}, the three
     * synced {@code Heightmaps}, and each section's {@code Y}, {@code block_states}, {@code biomes}
     * (for tints) and {@code BlockLight}. Entities, block entities, sky light, structures, and
     * ticks are skipped at the stream level.
     */
    static final class SelectiveChunkCollector extends CollectToTag {
        private boolean inHeightmaps;
        private boolean inSections;

        @Override
        public EntryResult visitEntry(TagType<?> type, String id) {
            int d = depth();
            if (d == 1) {
                if ("DataVersion".equals(id) || "Status".equals(id)) {
                    return super.visitEntry(type, id);
                }
                if ("Heightmaps".equals(id) && type == CompoundTag.TYPE) {
                    inHeightmaps = true;
                    return super.visitEntry(type, id);
                }
                if ("sections".equals(id) && type == ListTag.TYPE) {
                    inSections = true;
                    return super.visitEntry(type, id);
                }
                return EntryResult.SKIP;
            }
            if (d == 2 && inHeightmaps) {
                if ("WORLD_SURFACE".equals(id)
                        || "MOTION_BLOCKING".equals(id)
                        || "MOTION_BLOCKING_NO_LEAVES".equals(id)) {
                    return super.visitEntry(type, id);
                }
                return EntryResult.SKIP;
            }
            if (d == 3 && inSections) {
                if ("Y".equals(id)
                        || "block_states".equals(id)
                        || "biomes".equals(id)
                        || "BlockLight".equals(id)) {
                    return super.visitEntry(type, id);
                }
                return EntryResult.SKIP;
            }
            return super.visitEntry(type, id);
        }

        @Override
        public ValueResult visitContainerEnd() {
            if (depth() == 2) {
                inHeightmaps = false;
                inSections = false;
            }
            return super.visitContainerEnd();
        }
    }

    /**
     * Lazy per-section NBT block_states reader: decodes palettes only for sections actually hit.
     */
    private static final class NbtSectionLookup implements SurfaceData.BlockColorAt {
        // A section's light: one nibble per block.
        private static final int LIGHT_BYTES = 2048;
        private final int minSectionY;
        private final CompoundTag[] sectionTags;
        private final byte[][] paletteColors;
        private final int[][] paletteStates;
        private final SimpleBitStorage[] storages;
        private final boolean[] resolved;
        private final short[][] biomeCells;
        private final boolean[] biomesResolved;
        private final byte[][] blockLight;
        private final StorageContext ctx;

        NbtSectionLookup(ListTag sectionsList, int minY, int levelHeight, StorageContext ctx) {
            this.ctx = ctx;
            this.minSectionY = minY >> 4;
            int count = (levelHeight + 15) >> 4;
            this.sectionTags = new CompoundTag[count];
            this.paletteColors = new byte[count][];
            this.paletteStates = new int[count][];
            this.storages = new SimpleBitStorage[count];
            this.resolved = new boolean[count];
            this.biomeCells = new short[count][];
            this.biomesResolved = new boolean[count];
            this.blockLight = new byte[count][];
            for (int i = 0; i < sectionsList.size(); i++) {
                CompoundTag sec = sectionsList.getCompound(i).orElse(null);
                if (sec == null) continue;
                int sy = sec.getByteOr("Y", (byte) 0);
                int idx = sy - minSectionY;
                if (idx >= 0 && idx < count) {
                    sectionTags[idx] = sec;
                    byte[] light = sec.getByteArray("BlockLight").orElse(null);
                    if (light != null && light.length == LIGHT_BYTES) blockLight[idx] = light;
                }
            }
        }

        @Override
        public int blockLight(int lx, int y, int lz) {
            int idx = (y >> 4) - minSectionY;
            if (idx < 0 || idx >= blockLight.length || blockLight[idx] == null) return 0;
            // Nibbles in y, z, x order, as the game stores them.
            int cell = ((y & 15) << 8) | (lz << 4) | lx;
            return (blockLight[idx][cell >> 1] >> ((cell & 1) << 2)) & 15;
        }

        @Override
        public boolean isSectionEmpty(int sectionY) {
            int idx = sectionY - minSectionY;
            if (idx < 0 || idx >= sectionTags.length) return true;
            if (sectionTags[idx] == null) return true;
            if (!resolved[idx]) resolve(idx);
            byte[] palette = paletteColors[idx];
            return palette == null || palette.length == 0;
        }

        @Override
        public int colorId(int lx, int y, int lz) {
            int idx = (y >> 4) - minSectionY;
            if (idx < 0 || idx >= sectionTags.length) return 0;
            if (!resolved[idx]) resolve(idx);
            byte[] palette = paletteColors[idx];
            if (palette == null || palette.length == 0) return 0;
            if (palette.length == 1) return palette[0] & 0x3F;
            SimpleBitStorage storage = storages[idx];
            if (storage == null) return 0;
            int blockIdx = ((y & 15) << 8) | (lz << 4) | lx;
            int pIdx = storage.get(blockIdx);
            return pIdx < palette.length ? palette[pIdx] & 0x3F : 0;
        }

        @Override
        public int stateId(int lx, int y, int lz) {
            int idx = (y >> 4) - minSectionY;
            if (idx < 0 || idx >= sectionTags.length) return 0;
            if (!resolved[idx]) resolve(idx);
            int[] states = paletteStates[idx];
            if (states == null || states.length == 0) return 0;
            if (states.length == 1) return states[0];
            SimpleBitStorage storage = storages[idx];
            if (storage == null) return 0;
            int pIdx = storage.get(((y & 15) << 8) | (lz << 4) | lx);
            return pIdx < states.length ? states[pIdx] : 0;
        }

        @Override
        public int biomeId(int lx, int y, int lz) {
            int idx = (y >> 4) - minSectionY;
            if (idx < 0 || idx >= sectionTags.length || sectionTags[idx] == null) return -1;
            if (!biomesResolved[idx]) {
                biomesResolved[idx] = true;
                biomeCells[idx] = nbtBiomeCells(sectionTags[idx]);
            }
            short[] cells = biomeCells[idx];
            return cells == null
                    ? -1
                    : cells[(((y & 15) >> 2) << 4) | ((lz >> 2) << 2) | (lx >> 2)];
        }

        private short[] nbtBiomeCells(CompoundTag section) {
            return VoxelChunkData.nbtBiomes(
                    section.getCompound("biomes").orElse(null), ctx::biomeId);
        }

        private void resolve(int idx) {
            resolved[idx] = true;
            CompoundTag sec = sectionTags[idx];
            if (sec == null) return;
            CompoundTag blockStates = sec.getCompound("block_states").orElse(null);
            if (blockStates == null) return;
            ListTag paletteList = blockStates.getListOrEmpty("palette");
            int size = paletteList.size();
            if (size == 0) return;
            byte[] colors = new byte[size];
            int[] states = new int[size];
            boolean anyVisible = false;
            for (int i = 0; i < size; i++) {
                CompoundTag entry = paletteList.getCompound(i).orElse(null);
                if (entry == null) continue;
                BlockState state = readPaletteState(entry);
                int c = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).id;
                colors[i] = (byte) c;
                states[i] = Math.max(0, Block.getId(state));
                if (c != 0 || SurfaceData.isClear(states[i])) anyVisible = true;
            }
            if (!anyVisible) return;
            paletteColors[idx] = colors;
            paletteStates[idx] = states;
            if (size > 1) {
                long[] data = blockStates.getLongArray("data").orElse(null);
                if (data != null) {
                    int bits = Math.max(4, Mth.ceillog2(size));
                    try {
                        storages[idx] = new SimpleBitStorage(bits, 4096, data);
                    } catch (SimpleBitStorage.InitializationException ignored) {
                        paletteColors[idx] = null;
                    }
                }
            }
        }
    }

    /**
     * Resolves a section palette entry to its {@link BlockState}, caching resolved entries (both
     * with and without {@code Properties}) in a bounded cache that keeps the states in use.
     */
    private static BlockState readPaletteState(CompoundTag entry) {
        BlockState cached = paletteBlockStates.get(entry);
        if (cached != null) return cached;
        BlockState state = NbtUtils.readBlockState(BuiltInRegistries.BLOCK, entry);
        paletteBlockStates.put(entry, state);
        return state;
    }
}
