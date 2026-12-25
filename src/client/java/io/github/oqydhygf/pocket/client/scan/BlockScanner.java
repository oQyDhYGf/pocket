package io.github.oqydhygf.pocket.client.scan;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.mixin.BiomeManagerAccessor;
import io.github.oqydhygf.pocket.client.mixin.ReportingContextAccessor;
import io.github.oqydhygf.pocket.client.render.Strokes;
import io.github.oqydhygf.pocket.client.scan.ScanWork.Capture;
import io.github.oqydhygf.pocket.client.scan.ScanWork.ChunkWork;
import io.github.oqydhygf.pocket.client.scan.ScanWork.Section;
import io.github.oqydhygf.pocket.client.scan.ScanWorld.Area;
import io.github.oqydhygf.pocket.client.screen.MinimapHud;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.scan.PendingChunks;
import io.github.oqydhygf.pocket.scan.ScanPersistence;
import io.github.oqydhygf.pocket.scan.ScanSnapshot;
import io.github.oqydhygf.pocket.scan.ScanStore;
import io.github.oqydhygf.pocket.scan.SnapshotChunks;
import io.github.oqydhygf.pocket.scan.WorldLoad;
import io.github.oqydhygf.pocket.text.UiText;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntMaps;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongPredicate;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.chat.report.ReportEnvironment;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

/** Independent saved searches with deferred chunks and removal of broken/replaced blocks. */
public final class BlockScanner {
    private static final int MAX_SCANS = 32;
    private static final int MAX_CAPTURED_SECTIONS = 64;
    private static final long TICK_BUDGET_NS = 2_000_000;
    private static final int AUTOSAVE_INTERVAL_TICKS = 20;

    /** Scan progress alone is saved less often: each save rewrites the whole scan library. */
    private static final int PROGRESS_AUTOSAVE_INTERVAL_TICKS = 200;

    /**
     * 256 x 256 chunks (4,096 x 4,096 blocks). Checked chunks are saved one entry each, so larger
     * areas could not be saved once explored.
     */
    public static final long MAX_AREA_CHUNKS = 65_536;

    private final ScanStore store;
    private final Function<String, CompletableFuture<ScanStore.State>> loader;
    private final PocketSettings settings;
    private final Map<String, ScanWorld> worlds = new HashMap<>();
    private final ArrayDeque<ScanWork> scans = new ArrayDeque<>();
    private final ArrayDeque<Capture> captures = new ArrayDeque<>();

    private final WorldLoad<ScanWorld.Loaded> loads = new WorldLoad<>();
    private final Set<Geometry> geometry = new LinkedHashSet<>();
    // Meshes of the saved scans, rebuilt after joining a world: those in this dimension nearest
    // the player first, taking turns with scanning so a large library never holds a scan up.
    private final Set<Geometry> restoring = new LinkedHashSet<>();
    private final Set<Verification> verification = new LinkedHashSet<>();
    private ClientLevel level;
    private ScanWorld active;
    private ScanHeat heat;
    private String dimension;
    private String failedLoad;
    private long paletteChecks, blockReads;
    private int saveTicks;
    private int hudBottom;
    private boolean pendingPreviewDirty = true;
    private int pendingPreviewLimit = -1;
    private List<PendingChunks.Chunk> pendingPreview = List.of();
    private final SimpleGizmoCollector areaCollector = new SimpleGizmoCollector();
    private final Map<Long, Map<Integer, BlockState>> predictions = new HashMap<>();
    private final Map<ScanWorld, long[]> metadataUsage = new IdentityHashMap<>();
    private int usageTick = -1;
    private long checkedSinceUsage;
    private long entryLimit = ScanStore.STORAGE_ENTRY_LIMIT;
    private long byteLimit = ScanStore.STORAGE_BYTE_LIMIT;

    public record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public static Bounds between(BlockPos a, BlockPos b) {
            return new Bounds(
                    Math.min(a.getX(), b.getX()),
                    Math.min(a.getY(), b.getY()),
                    Math.min(a.getZ(), b.getZ()),
                    Math.max(a.getX(), b.getX()),
                    Math.max(a.getY(), b.getY()),
                    Math.max(a.getZ(), b.getZ()));
        }

        boolean intersects(int x, int y, int z) {
            return x <= maxX
                    && x + 15 >= minX
                    && y <= maxY
                    && y + 15 >= minY
                    && z <= maxZ
                    && z + 15 >= minZ;
        }

        public long chunks() {
            return ((long) (maxX >> 4) - (minX >> 4) + 1) * ((long) (maxZ >> 4) - (minZ >> 4) + 1);
        }

        boolean containsChunk(int x, int z) {
            return x >= (minX >> 4) && x <= (maxX >> 4) && z >= (minZ >> 4) && z <= (maxZ >> 4);
        }
    }

    private record Geometry(ScanWorld world, String scanId, long key) {}

    // A null color follows the global setting; overrides can share a mesh when their colors match.

    private record Verification(ScanWorld world, String scanId, long key, ClientLevel level) {}

    public record Summary(
            Map<String, Map<String, Long>> dimensions, long total, long pendingChunks) {}

    /** A single search, independent of other searches for the same blocks or area. */
    public record ScanId(String world, String scan) {}

    /**
     * A saved scan as the library shows it. {@code stopped} marks a scan of loaded chunks that the
     * storage limit ended before it checked them all, which unlike an area does not resume.
     */
    public record SavedScan(
            ScanId id,
            String dimension,
            String query,
            long createdAt,
            Bounds bounds,
            long marks,
            Map<String, Long> blocks,
            long pendingChunks,
            boolean scanning,
            boolean stopped,
            boolean areaVisible,
            boolean mapVisible) {}

    /** Detached UI values; opening the screen never waits for disk loading. */
    public List<SavedScan> savedScans(Minecraft client) {
        synchronize(client);
        if (active == null) return List.of();
        Map<String, Map<String, Long>> counts = active.source.counts(active.queried);
        return active.scans.entrySet().stream()
                .sorted(
                        Comparator.<Map.Entry<String, ScanStore.ScanInfo>>comparingLong(
                                        entry -> entry.getValue().createdAt())
                                .reversed()
                                .thenComparing(Map.Entry::getKey))
                .map(
                        entry -> {
                            String key = entry.getKey();
                            var info = entry.getValue();
                            return new SavedScan(
                                    new ScanId(active.key, key),
                                    info.dimension(),
                                    info.query(),
                                    info.createdAt(),
                                    bounds(info),
                                    active.source.total(key),
                                    Map.copyOf(counts.getOrDefault(key, Map.of())),
                                    pendingChunks(key),
                                    scans.stream()
                                            .anyMatch(
                                                    scan ->
                                                            scan.world == active
                                                                    && scan.scanId.equals(key)),
                                    info.stopped(),
                                    info.areaVisible(),
                                    info.mapVisible());
                        })
                .toList();
    }

    private static Bounds bounds(ScanStore.ScanInfo info) {
        return new Bounds(
                info.minX(), info.minY(), info.minZ(), info.maxX(), info.maxY(), info.maxZ());
    }

    private long pendingChunks(String scan) {
        return active.areas.stream()
                        .filter(area -> area.scanId.equals(scan))
                        .mapToLong(Area::remaining)
                        .sum()
                + scans.stream()
                        .filter(
                                work ->
                                        work.world == active
                                                && work.scanId.equals(scan)
                                                && work.area == null)
                        .mapToLong(work -> work.chunks.size())
                        .sum();
    }

    public boolean available(Minecraft client) {
        synchronize(client);
        return active != null;
    }

    public ScanPersistence.Status saveStatus() {
        return active == null ? ScanPersistence.Status.SAVED : active.persistence.status();
    }

    public String saveFailure() {
        return active == null ? null : active.persistence.failure();
    }

    /** The color of a block in a scan: its own, or the outline color setting. */
    public int color(ScanId id, String block) {
        Integer own = ownColor(id, block);
        return own == null ? settings.scanColor.get() : own;
    }

    /** The block's own color in a scan, or null while it follows the outline color setting. */
    public @Nullable Integer ownColor(ScanId id, String block) {
        ScanWorld world = worlds.get(id.world);
        return world == null ? null : world.colors.getOrDefault(id.scan, Map.of()).get(block);
    }

    /** Gives a block its own color in a scan, or a null one to follow the outline color setting. */
    public void setColor(Minecraft client, ScanId id, String block, @Nullable Integer color) {
        synchronize(client);
        if (active == null || !active.key.equals(id.world) || !active.scans.containsKey(id.scan))
            return;
        Map<String, Integer> colors =
                active.colors.computeIfAbsent(id.scan, ignored -> new HashMap<>());
        if (Objects.equals(colors.get(block), color)) return;
        if (color == null) {
            colors.remove(block);
        } else {
            if (!colors.containsKey(block) && !hasRoomForColor()) return;
            colors.put(block, color);
        }
        active.source
                .sections(id.scan, block)
                .forEach(key -> geometry.add(new Geometry(active, id.scan, key)));
        active.persistence.changed();
        active.persistence.requestSave();
    }

    /**
     * Colors stay editable while scans are paused for storage, using at most half of the headroom
     * left below the file format's limits, so the library can still be saved.
     */
    private boolean hasRoomForColor() {
        long[] used = storageUsage();
        return used[0] - entryLimit < ScanStore.ENTRY_HEADROOM / 2
                && used[1] - byteLimit < ScanStore.BYTE_HEADROOM / 2;
    }

    /** The color of a scan's area: its own, or the scan area color setting. */
    public int areaColor(ScanId id) {
        return areaColor(info(id));
    }

    /** The scan's own area color, or null while it follows the scan area color setting. */
    public @Nullable Integer ownAreaColor(ScanId id) {
        var info = info(id);
        return info == null ? null : info.areaColor();
    }

    private ScanStore.@Nullable ScanInfo info(ScanId id) {
        ScanWorld world = worlds.get(id.world);
        return world == null ? null : world.scans.get(id.scan);
    }

    private int areaColor(ScanStore.@Nullable ScanInfo info) {
        return info == null || info.areaColor() == null
                ? settings.scanAreaColor.get()
                : info.areaColor();
    }

    /** Gives a scan's area its own color, or a null one to follow the scan area color setting. */
    public void setAreaColor(Minecraft client, ScanId id, @Nullable Integer color) {
        synchronize(client);
        if (active == null || !active.key.equals(id.world)) return;
        var info = active.scans.get(id.scan);
        if (info == null || Objects.equals(info.areaColor(), color)) return;
        active.scans.put(id.scan, info.withAreaColor(color));
        active.persistence.changed();
        active.persistence.requestSave();
    }

    public void setAreaVisible(Minecraft client, ScanId id, boolean visible) {
        synchronize(client);
        if (active == null || !active.key.equals(id.world)) return;
        var info = active.scans.get(id.scan);
        if (info == null || info.areaVisible() == visible) return;
        active.scans.put(id.scan, info.withAreaVisible(visible));
        active.persistence.changed();
        active.persistence.requestSave();
    }

    /** Whether the scan's area is outlined on the 2D map, apart from its outline in game. */
    public void setMapVisible(Minecraft client, ScanId id, boolean visible) {
        synchronize(client);
        if (active == null || !active.key.equals(id.world)) return;
        var info = active.scans.get(id.scan);
        if (info == null || info.mapVisible() == visible) return;
        active.scans.put(id.scan, info.withMapVisible(visible));
        active.persistence.changed();
        active.persistence.requestSave();
    }

    public void retrySave(Minecraft client) {
        synchronize(client);
        if (active == null) return;
        active.persistence.requestSave();
        store.retryFailed();
    }

    public BlockScanner(ScanStore store, PocketSettings settings) {
        this(store, settings, store::loadStateAsync);
    }

    BlockScanner(
            ScanStore store,
            PocketSettings settings,
            Function<String, CompletableFuture<ScanStore.State>> loader) {
        this.store = store;
        this.settings = settings;
        this.loader = loader;
    }

    /** Tells worlds sharing an address or save folder apart; unset outside the game. */
    private static WorldSeeds worldSeeds;

    public static void useWorldSeeds(WorldSeeds seeds) {
        worldSeeds = seeds;
    }

    /**
     * The key a world's scans, map and waypoints are saved under: its save folder, Realm slot or
     * server address, told apart by {@link WorldSeeds} from other worlds there.
     */
    public static String worldKey(Minecraft client) {
        String base = placeKey(client);
        if (base == null || client.level == null || worldSeeds == null) return base;
        long seed = ((BiomeManagerAccessor) client.level.getBiomeManager()).pocket$biomeZoomSeed();
        return worldSeeds.key(base, seed);
    }

    private static String placeKey(Minecraft client) {
        if (client.getSingleplayerServer() != null) {
            return "singleplayer:"
                    + client.getSingleplayerServer()
                            .getWorldPath(LevelResource.ROOT)
                            .toAbsolutePath()
                            .normalize();
        }
        if (client.getCurrentServer() == null) return null;
        if (client.getCurrentServer().isRealm()
                && ((ReportingContextAccessor) (Object) client.getReportingContext())
                                .pocket$environment()
                                .server()
                        instanceof ReportEnvironment.Server.Realm realm) {
            return "realm:" + realm.realmId() + ":slot:" + realm.slotId();
        }
        return serverKey(client.getCurrentServer().ip);
    }

    public static String serverKey(String server) {
        ServerAddress address = ServerAddress.parseString(server);
        return "server:" + address.getHost().toLowerCase(Locale.ROOT) + ":" + address.getPort();
    }

    private void synchronize(Minecraft client) {
        if (level == client.level && (level == null || active != null)) return;
        if (active != null && active.persistence.dirty()) active.persistence.requestSave();
        predictions.clear();
        pendingPreviewDirty = true;
        level = client.level;
        active = null;
        dimension = null;
        String key = level == null ? null : worldKey(client);
        loads.retain(key);
        if (level == null) return;
        if (key == null) return;
        active = worlds.get(key);
        if (active == null) {
            var loading = loads.get(key, this::load);
            if (!loading.isDone()) return;
            try {
                active = new ScanWorld(key, loading.join());
                failedLoad = null;
            } catch (CompletionException exception) {
                loads.clear();
                if (!key.equals(failedLoad)) {
                    failedLoad = key;
                    Pocket.LOGGER.warn(
                            "Could not load block scans for {}; retrying", key, exception);
                }
                return;
            }
            loads.clear();
            worlds.put(key, active);
            restore(active, level.dimension().identifier().toString(), client.player);
        }
        dimension = level.dimension().identifier().toString();
        // Chunk packets may have arrived before the first tick (including on a relog).
        forLoadedChunks(client, null, chunk -> loadedChunk(level, chunk));
    }

    /** Queues the meshes of a world's saved scans; see {@link #restoring}. */
    private void restore(ScanWorld world, String here, @Nullable Entity player) {
        SectionPos at = player == null ? null : SectionPos.of(player);
        record Saved(Geometry task, boolean elsewhere, long distance) {}
        List<Saved> saved = new ArrayList<>();
        world.data.forEach(
                (scan, sections) -> {
                    boolean elsewhere = !world.inDimension(scan, here);
                    for (long section : sections.keySet()) {
                        long distance = 0;
                        if (at != null) {
                            long dx = SectionPos.x(section) - at.x(),
                                    dy = SectionPos.y(section) - at.y(),
                                    dz = SectionPos.z(section) - at.z();
                            distance = dx * dx + dy * dy + dz * dz;
                        }
                        saved.add(
                                new Saved(new Geometry(world, scan, section), elsewhere, distance));
                    }
                });
        saved.sort(Comparator.comparing(Saved::elsewhere).thenComparingLong(Saved::distance));
        for (Saved entry : saved) restoring.add(entry.task());
    }

    private CompletableFuture<ScanWorld.Loaded> load(String key) {
        return loader.apply(key)
                .thenApplyAsync(
                        state ->
                                new ScanWorld.Loaded(
                                        state,
                                        new ScanSnapshot.Source(
                                                state.marks(),
                                                state.types(),
                                                state.immovableMarks())));
    }

    public enum Readiness {
        READY,
        LOADING,
        UNAVAILABLE
    }

    public enum StartStatus {
        STARTED,
        LOADING,
        UNAVAILABLE,
        LIBRARY_FULL,
        STORAGE_FULL,
        AREA_TOO_LARGE,
        QUEUE_FULL
    }

    public record StartResult(StartStatus status, int chunks, ScanId id) {
        public StartResult(StartStatus status, int chunks) {
            this(status, chunks, null);
        }

        public boolean accepted() {
            return status == StartStatus.STARTED;
        }
    }

    public Readiness readiness(Minecraft client) {
        synchronize(client);
        if (active != null) return Readiness.READY;
        return client.level != null && worldKey(client) != null
                ? Readiness.LOADING
                : Readiness.UNAVAILABLE;
    }

    /** Checks creation limits before any scan metadata or work is added. */
    public StartStatus checkStart(Minecraft client) {
        Readiness ready = readiness(client);
        if (ready != Readiness.READY || client.player == null)
            return ready == Readiness.LOADING ? StartStatus.LOADING : StartStatus.UNAVAILABLE;
        if (active.scans.size() >= ScanStore.MAX_SAVED_SCANS) return StartStatus.LIBRARY_FULL;
        if (storageFull(active)) return StartStatus.STORAGE_FULL;
        return scans.size() >= MAX_SCANS ? StartStatus.QUEUE_FULL : StartStatus.STARTED;
    }

    public static boolean areaTooLarge(Bounds bounds) {
        return bounds != null && bounds.chunks() > MAX_AREA_CHUNKS;
    }

    public static Component startError(StartStatus status) {
        return switch (status) {
            case LOADING -> UiText.component("Saved scans are loading. Try again shortly.");
            case UNAVAILABLE -> UiText.component("Join a world to scan blocks.");
            case LIBRARY_FULL ->
                    UiText.component(
                            "Saved scan limit reached (%s). Delete a saved scan before creating another.",
                            ScanStore.MAX_SAVED_SCANS);
            case STORAGE_FULL ->
                    UiText.component(
                            "Saved scans for this world have reached the storage limit. Delete large scans to make room.");
            case AREA_TOO_LARGE ->
                    UiText.component(
                            "Scan area too large. An area can cover at most %s chunks (4,096 × 4,096 blocks).",
                            MAX_AREA_CHUNKS);
            case QUEUE_FULL -> UiText.component("Scan queue full. Retry when a scan finishes.");
            case STARTED -> throw new IllegalArgumentException("Accepted scan has no error");
        };
    }

    public StartResult start(Minecraft client, Set<Block> blocks, Bounds bounds) {
        return start(client, ScanSelection.all(blocks), bounds);
    }

    public StartResult start(Minecraft client, ScanSelection selection, Bounds bounds) {
        String query =
                selection.blocks().stream()
                        .map(block -> BuiltInRegistries.BLOCK.getKey(block).toString())
                        .sorted()
                        .collect(Collectors.joining(","));
        return start(client, selection, bounds, query);
    }

    public StartResult start(
            Minecraft client, ScanSelection selection, Bounds bounds, String query) {
        return start(client, selection, bounds, query, null);
    }

    /**
     * Starts a scan of an area that searches only the chunks {@code onlyChunks} accepts (packed as
     * {@link ChunkPos#pack}), or every chunk of it when that is null. The chunks of the area it
     * leaves out count as checked already: they are never scanned, now or as they load, and are
     * saved that way.
     */
    public StartResult start(
            Minecraft client,
            ScanSelection selection,
            Bounds bounds,
            String query,
            @Nullable LongPredicate onlyChunks) {
        Set<Block> blocks = selection.blocks();
        StartStatus status = checkStart(client);
        if (status != StartStatus.STARTED) return new StartResult(status, 0);
        if (areaTooLarge(bounds)) return new StartResult(StartStatus.AREA_TOO_LARGE, 0);
        LongArrayList skipped = new LongArrayList();
        if (bounds != null && onlyChunks != null) {
            for (int cx = bounds.minX >> 4; cx <= bounds.maxX >> 4; cx++) {
                for (int cz = bounds.minZ >> 4; cz <= bounds.maxZ >> 4; cz++) {
                    long chunk = ChunkPos.pack(cx, cz);
                    if (!onlyChunks.test(chunk)) skipped.add(chunk);
                }
            }
            // Each chunk left out is saved with the scan's progress.
            long[] metadata = active.metadataUsage();
            if (active.source.storedEntries() + metadata[0] + skipped.size() >= entryLimit
                    || active.source.storedBytes() + metadata[1] + 8L * skipped.size()
                            >= byteLimit) {
                return new StartResult(StartStatus.STORAGE_FULL, 0);
            }
        }
        paletteChecks = blockReads = 0;
        String id = UUID.randomUUID().toString();
        active.queried
                .computeIfAbsent(id, ignored -> new HashSet<>())
                .addAll(
                        blocks.stream()
                                .map(block -> BuiltInRegistries.BLOCK.getKey(block).toString())
                                .toList());
        Area area =
                bounds != null && bounds.minY <= level.getMaxY() && bounds.maxY >= level.getMinY()
                        ? new Area(id, selection, bounds)
                        : null;
        if (area != null) {
            for (int i = 0; i < skipped.size(); i++) area.checked.add(skipped.getLong(i));
            if (!skipped.isEmpty()) usageTick = -1;
            active.areas.add(area);
        }
        ScanWork scan = new ScanWork(active, id, selection, bounds, area, true);
        List<LevelChunk> loaded = new ArrayList<>();
        forLoadedChunks(
                client,
                bounds,
                chunk -> {
                    if (onlyChunks != null && !onlyChunks.test(chunk.getPos().pack())) return;
                    if (bounds == null
                            && !ChunkTrackingView.isInViewDistance(
                                    client.player.chunkPosition().x(),
                                    client.player.chunkPosition().z(),
                                    client.options.getEffectiveRenderDistance(),
                                    chunk.getPos().x(),
                                    chunk.getPos().z())) return;
                    loaded.add(chunk);
                });
        Bounds savedBounds = bounds;
        if (savedBounds == null) {
            int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (LevelChunk chunk : loaded) {
                int bx = chunk.getPos().x() << 4, bz = chunk.getPos().z() << 4;
                if (bx < minX) minX = bx;
                if (bz < minZ) minZ = bz;
                if (bx + 15 > maxX) maxX = bx + 15;
                if (bz + 15 > maxZ) maxZ = bz + 15;
            }
            if (loaded.isEmpty()) {
                minX = maxX = client.player.blockPosition().getX();
                minZ = maxZ = client.player.blockPosition().getZ();
            }
            savedBounds = new Bounds(minX, level.getMinY(), minZ, maxX, level.getMaxY(), maxZ);
        }
        active.scansChanged();
        active.scans.put(
                id,
                new ScanStore.ScanInfo(
                        dimension,
                        query,
                        System.currentTimeMillis(),
                        savedBounds.minX,
                        savedBounds.minY,
                        savedBounds.minZ,
                        savedBounds.maxX,
                        savedBounds.maxY,
                        savedBounds.maxZ,
                        false));
        loaded.forEach(chunk -> capture(scan, chunk));
        int count = scan.capturing;
        scans.add(scan);
        active.persistence.changed();
        pendingPreviewDirty = true;
        return new StartResult(StartStatus.STARTED, count, new ScanId(active.key, id));
    }

    private void forLoadedChunks(Minecraft client, Bounds bounds, Consumer<LevelChunk> action) {
        if (client.player == null || client.level == null) return;
        int radius = client.options.getEffectiveRenderDistance();
        int storageRadius = Math.max(2, radius) + 3;
        int centerX = client.player.chunkPosition().x(),
                centerZ = client.player.chunkPosition().z();
        int minX = centerX - storageRadius, maxX = centerX + storageRadius;
        int minZ = centerZ - storageRadius, maxZ = centerZ + storageRadius;
        if (bounds != null) {
            minX = Math.max(minX, bounds.minX >> 4);
            maxX = Math.min(maxX, bounds.maxX >> 4);
            minZ = Math.max(minZ, bounds.minZ >> 4);
            maxZ = Math.min(maxZ, bounds.maxZ >> 4);
        }
        for (int x = minX; x <= maxX; x++)
            for (int z = minZ; z <= maxZ; z++) {
                LevelChunk chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                if (chunk != null) action.accept(chunk);
            }
    }

    private void capture(ScanWork scan, LevelChunk chunk) {
        long chunkKey = chunk.getPos().pack();
        if (scan.area != null
                && (scan.area.checked.contains(chunkKey) || !scan.area.inFlight.add(chunkKey)))
            return;
        scan.capturing++;
        captures.add(new Capture(scan, chunk));
    }

    public void chunkLoaded(ClientLevel source, LevelChunk chunk) {
        Minecraft client = Minecraft.getInstance();
        if (source != client.level) return;
        synchronize(client);
        loadedChunk(source, chunk);
    }

    private void loadedChunk(ClientLevel source, LevelChunk chunk) {
        if (source != level || active == null) return;
        int x = chunk.getPos().x(), z = chunk.getPos().z();
        for (String id : active.inDimension(dimension))
            for (int y = chunk.getMinSectionY(); y <= chunk.getMaxSectionY(); y++) {
                long key = SectionPos.asLong(x, y, z);
                if (active.data.getOrDefault(id, Map.of()).containsKey(key))
                    verification.add(new Verification(active, id, key, source));
            }
        resumeChunk(source, chunk);
    }

    private void resumeChunk(ClientLevel source, LevelChunk chunk) {
        if (source != level || active == null || storageFull(active)) return;
        int x = chunk.getPos().x(), z = chunk.getPos().z();
        for (Area area : active.areas) {
            if (!active.inDimension(area.scanId, dimension)
                    || !area.bounds.containsChunk(x, z)
                    || area.blocks.isEmpty()) continue;
            if (area.checked.contains(chunk.getPos().pack())
                    || area.inFlight.contains(chunk.getPos().pack())) continue;
            // One queued scan per area takes every chunk that loads, so crossing chunk borders
            // does not fill the queue that started scans need.
            ScanWork scan =
                    scans.stream()
                            .filter(work -> work.area == area && !work.notify)
                            .findFirst()
                            .orElse(null);
            if (scan == null) {
                if (scans.size() >= MAX_SCANS) return;
                scan =
                        new ScanWork(
                                active, area.scanId, area.selection(), area.bounds, area, false);
                scans.add(scan);
            }
            capture(scan, chunk);
        }
    }

    /** Remove one block type without affecting overlaps or the other types in this scan. */
    public void removeType(Minecraft client, ScanId id, String block) {
        synchronize(client);
        if (active == null || !active.key.equals(id.world) || !active.scans.containsKey(id.scan))
            return;
        var sections = active.data.getOrDefault(id.scan, Map.of());
        var typed = active.types.getOrDefault(id.scan, Map.of());
        for (var entry : new ArrayList<>(sections.entrySet())) {
            var groups = typed.get(entry.getKey());
            if (groups == null) continue;
            BitSet removed = groups.remove(block);
            if (removed == null || removed.isEmpty()) continue;
            entry.getValue().andNot(removed);
            clearFilter(active, id.scan, entry.getKey(), removed);
            if (entry.getValue().isEmpty()) sections.remove(entry.getKey());
            if (groups.isEmpty()) typed.remove(entry.getKey());
            active.sectionChanged(id.scan, entry.getKey());
            active.meshes.invalidate(id.scan, entry.getKey());
            geometry.add(new Geometry(active, id.scan, entry.getKey()));
        }
        Set<String> queries = active.queried.get(id.scan);
        if (queries != null) queries.remove(block);
        var colors = active.colors.get(id.scan);
        if (colors != null) {
            colors.remove(block);
            if (colors.isEmpty()) active.colors.remove(id.scan);
        }
        for (Area area : active.areas) if (area.scanId.equals(id.scan)) area.removeType(block);
        active.areas.removeIf(area -> area.scanId.equals(id.scan) && area.ids.isEmpty());
        for (ScanWork scan : scans) {
            if (scan.world != active || !scan.scanId.equals(id.scan)) continue;
            scan.blocks.removeIf(
                    value -> BuiltInRegistries.BLOCK.getKey(value).toString().equals(block));
            scan.chunks.forEach(
                    chunk ->
                            chunk.sections.forEach(
                                    section -> {
                                        BitSet removed = section.types.remove(block);
                                        if (removed != null) {
                                            section.found.andNot(removed);
                                            section.immovable.andNot(removed);
                                        }
                                    }));
        }
        captures.removeIf(
                task ->
                        task.scan.world == active
                                && task.scan.scanId.equals(id.scan)
                                && task.scan.blocks.isEmpty());
        scans.removeIf(
                scan ->
                        scan.world == active
                                && scan.scanId.equals(id.scan)
                                && scan.blocks.isEmpty());
        active.persistence.changed();
        active.persistence.requestSave();
        pendingPreviewDirty = true;
        usageTick = -1;
        prune(active, id.scan);
    }

    /** Delete just one search, including captures that have not been examined yet. */
    public void delete(Minecraft client, ScanId id) {
        synchronize(client);
        if (active == null || !active.key.equals(id.world)) return;
        delete(active, id.scan);
    }

    private void delete(ScanWorld world, String scan) {
        if (world.scans.remove(scan) == null) return;
        world.scansChanged();
        pendingPreviewDirty = true;
        scans.removeIf(work -> work.world == world && work.scanId.equals(scan));
        captures.removeIf(task -> task.scan.world == world && task.scan.scanId.equals(scan));
        geometry.removeIf(task -> task.world == world && task.scanId.equals(scan));
        restoring.removeIf(task -> task.world == world && task.scanId.equals(scan));
        verification.removeIf(task -> task.world == world && task.scanId.equals(scan));
        Map<Long, BitSet> sections = world.data.remove(scan);
        world.types.remove(scan);
        world.immovableMarks.remove(scan);
        if (sections != null) sections.keySet().forEach(key -> world.sectionChanged(scan, key));
        world.meshes.remove(scan);
        world.queried.remove(scan);
        world.colors.remove(scan);
        world.areas.removeIf(area -> area.scanId.equals(scan));
        world.persistence.changed();
        world.persistence.requestSave();
        usageTick = -1;
    }

    /**
     * Estimated against the scan file's limits; scans stop growing before a save could fail.
     * Metadata is measured once per tick, and checked chunks added since then are counted.
     */
    private boolean storageFull(ScanWorld world) {
        if (usageTick != saveTicks) {
            usageTick = saveTicks;
            metadataUsage.clear();
            checkedSinceUsage = 0;
        }
        long[] metadata = metadataUsage.computeIfAbsent(world, ScanWorld::metadataUsage);
        world.storageFull =
                world.source.storedEntries() + metadata[0] + checkedSinceUsage >= entryLimit
                        || world.source.storedBytes() + metadata[1] + 8 * checkedSinceUsage
                                >= byteLimit;
        return world.storageFull;
    }

    /** Estimated file entries and bytes for the current world, or null without one. */
    long[] storageUsage() {
        if (active == null) return null;
        long[] metadata = active.metadataUsage();
        return new long[] {
            active.source.storedEntries() + metadata[0], active.source.storedBytes() + metadata[1]
        };
    }

    /** Tests reach the storage limit without writing hundreds of thousands of entries. */
    void storageLimits(long entries, long bytes) {
        entryLimit = entries;
        byteLimit = bytes;
        usageTick = -1;
    }

    /**
     * Keeps every mark found so far; pending areas resume once deleting scans frees space. A scan
     * of loaded chunks has no area to resume, so one cut short is marked stopped instead.
     */
    private void stopForStorage(Minecraft client, ScanWorld world) {
        Set<String> stopped = new HashSet<>();
        for (ScanWork work : scans) {
            if (work.world != world) continue;
            stopped.add(work.scanId);
            if (work.area != null) {
                work.area.inFlight.clear();
            } else if (work.bounds == null && !work.chunks.isEmpty()) {
                // Bounds wholly above or below the world have nothing to find in what is left.
                world.scans.computeIfPresent(work.scanId, (id, info) -> info.withStopped());
            }
        }
        scans.removeIf(work -> work.world == world);
        captures.removeIf(task -> task.scan.world == world);
        pendingPreviewDirty = true;
        stopped.forEach(id -> prune(world, id));
        if (!stopped.isEmpty()) world.persistence.changed();
        world.persistence.requestSave();
        if (!stopped.isEmpty() && world == active && client.player != null)
            client.gui
                    .hud
                    .getChat()
                    .addClientSystemMessage(
                            UiText.component(
                                    "Scanning paused: saved scans for this world have reached the storage limit. Delete large scans to continue."));
    }

    private void prune(ScanWorld world, String scan) {
        if (world.source.total(scan) == 0
                && world.areas.stream().noneMatch(area -> area.scanId.equals(scan))
                && scans.stream()
                        .noneMatch(work -> work.world == world && work.scanId.equals(scan)))
            delete(world, scan);
    }

    public void tick(Minecraft client) {
        synchronize(client);
        long deadline = System.nanoTime() + TICK_BUDGET_NS;
        boolean autosave = ++saveTicks % AUTOSAVE_INTERVAL_TICKS == 0;
        boolean progressAutosave = saveTicks % PROGRESS_AUTOSAVE_INTERVAL_TICKS == 0;
        if (autosave) store.retryFailed();
        for (ScanWorld world : worlds.values()) {
            if (world != active && world.persistence.needsSave()) world.persistence.requestSave();
            if (world.persistence.wantsSave(autosave, progressAutosave)) save(world);
        }
        int work = 0;
        do {
            ScanWork ready = nextReady();
            if (!verification.isEmpty()) {
                verify(takeFirst(verification));
            } else if (!geometry.isEmpty()) {
                Geometry task = takeFirst(geometry);
                restoring.remove(task);
                task.world.meshes.rebuild(task.world, task.scanId, task.key);
            } else if (!restoring.isEmpty()
                    && (work % 2 == 0 || ready == null && captures.isEmpty())) {
                Geometry task = takeFirst(restoring);
                task.world.meshes.rebuild(task.world, task.scanId, task.key);
            } else if (!captures.isEmpty()
                    && capturedSections() < MAX_CAPTURED_SECTIONS
                    && (work % 2 == 0 || ready == null)) {
                switch (captures.getFirst().advance()) {
                    case COMPLETE -> captures.removeFirst();
                    case CHECKED -> paletteChecks++;
                    case SKIPPED -> {}
                }
            } else if (ready != null) {
                ScanWork scan = ready;
                if (scan.chunks.isEmpty()) {
                    scans.remove(scan);
                    finish(client, scan);
                    continue;
                }
                ChunkWork chunk = scan.chunks.getFirst();
                if (chunk.sections.isEmpty()) {
                    if (scan.area != null && storageFull(scan.world)) {
                        stopForStorage(client, scan.world);
                        continue;
                    }
                    scan.chunks.removeFirst();
                    pendingPreviewDirty = true;
                    if (scan.area != null) {
                        scan.area.inFlight.remove(chunk.key);
                        if (scan.area.checked.add(chunk.key)) checkedSinceUsage++;
                        if (scan.area.remaining() == 0) scan.world.areas.remove(scan.area);
                        scan.world.persistence.progressed();
                    }
                    continue;
                }
                Section section = chunk.sections.getFirst();
                if (section.cursor == 0 && storageFull(scan.world)) {
                    stopForStorage(client, scan.world);
                    continue;
                }
                long oldReads = scan.blockReads, oldAdded = scan.added;
                boolean complete = scan.advanceSection(section);
                blockReads += scan.blockReads - oldReads;
                if (scan.added > oldAdded)
                    geometry.add(new Geometry(scan.world, scan.scanId, section.key));
                if (complete) {
                    chunk.sections.removeFirst();
                    scan.captured.remove(section.key);
                }
            } else if (!restoring.isEmpty()) {
                Geometry task = takeFirst(restoring);
                task.world.meshes.rebuild(task.world, task.scanId, task.key);
            } else break;
        } while (++work < 1024 && System.nanoTime() < deadline);
        if (autosave && active != null && !active.areas.isEmpty() && scans.size() < MAX_SCANS)
            forLoadedChunks(client, null, chunk -> resumeChunk(level, chunk));
        // Unload inactive caches after pending snapshots finish; relogs read the saved file.
        Set<ScanWorld> pending = new HashSet<>();
        scans.forEach(scan -> pending.add(scan.world));
        worlds.values()
                .forEach(
                        world -> {
                            String failure =
                                    client.player == null ? null : world.persistence.newFailure();
                            if (failure != null && client.player != null) {
                                client.gui
                                        .hud
                                        .getChat()
                                        .addClientSystemMessage(
                                                Component.translatable(
                                                        "pocket.scan.save_failed", failure));
                            }
                        });
        worlds.values()
                .removeIf(
                        world ->
                                world != active
                                        && !pending.contains(world)
                                        && !world.persistence.dirty());
        // Worlds kept for an unfinished save keep their mesh work too: a rejoin reuses them as
        // they are and rebuilds nothing.
        geometry.removeIf(task -> !worlds.containsValue(task.world));
        restoring.removeIf(task -> !worlds.containsValue(task.world));
        verification.removeIf(task -> task.world != active);
    }

    /** The first scan with work that does not wait for a capture, or null. */
    private ScanWork nextReady() {
        for (ScanWork scan : scans) {
            boolean ready =
                    scan.chunks.isEmpty()
                            ? scan.capturing == 0
                            : !scan.chunks.getFirst().sections.isEmpty()
                                    || !scan.chunks.getFirst().capturing;
            if (ready) return scan;
        }
        return null;
    }

    private static <T> T takeFirst(Set<T> items) {
        Iterator<T> iterator = items.iterator();
        T item = iterator.next();
        iterator.remove();
        return item;
    }

    private void save(ScanWorld world) {
        if (!world.persistence.needsSave()) return;
        world.persistence.save(store, world.key, world.snapshot());
    }

    public void blockChanged(
            ClientLevel source, BlockPos pos, BlockState before, BlockState after) {
        if (source != level || active == null || before == after) return;
        long key = SectionPos.asLong(pos);
        int index = BlockScanGizmo.index(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
        for (String id : active.inDimension(dimension))
            if (before.getBlock() != after.getBlock()
                    || filtered(active, id, key, index) && !ScanBlockTags.immovable(after))
                remove(active, id, key, index);
        // A queued palette snapshot must never restore a block broken before it was examined.
        for (ScanWork scan : scans) {
            if (scan.world == active
                    && active.inDimension(scan.scanId, dimension)
                    && scan.matches(before)
                    && (before.getBlock() != after.getBlock() || !scan.matches(after))) {
                scan.removed.computeIfAbsent(key, ignored -> new BitSet(4096)).set(index);
            }
        }
    }

    public void predictionStarted(ClientLevel source, BlockPos pos, BlockState before) {
        if (source != level || active == null) return;
        long key = SectionPos.asLong(pos);
        int index = BlockScanGizmo.index(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
        boolean relevant =
                active.inDimension(dimension).stream()
                        .anyMatch(
                                id -> {
                                    BitSet marks = active.data.getOrDefault(id, Map.of()).get(key);
                                    return marks != null && marks.get(index);
                                });
        if (!relevant)
            relevant =
                    scans.stream()
                            .anyMatch(
                                    scan ->
                                            scan.world == active
                                                    && active.inDimension(scan.scanId, dimension)
                                                    && scan.captured.containsKey(key)
                                                    && scan.blocks.contains(
                                                            scan.captured
                                                                    .get(key)
                                                                    .get(
                                                                            pos.getX() & 15,
                                                                            pos.getY() & 15,
                                                                            pos.getZ() & 15)
                                                                    .getBlock()));
        if (relevant)
            predictions.computeIfAbsent(key, ignored -> new HashMap<>()).putIfAbsent(index, before);
    }

    public void predictionEnded(ClientLevel source, BlockPos pos) {
        if (source != level) return;
        long key = SectionPos.asLong(pos);
        Map<Integer, BlockState> predicted = predictions.get(key);
        if (predicted == null) return;
        predicted.remove(BlockScanGizmo.index(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15));
        if (predicted.isEmpty()) predictions.remove(key);
    }

    public void serverBlockChanged(ClientLevel source, BlockPos pos, BlockState state) {
        if (source != level || active == null) return;
        long key = SectionPos.asLong(pos);
        int index = BlockScanGizmo.index(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
        Map<Integer, BlockState> predicted = predictions.get(key);
        if (predicted != null && predicted.containsKey(index)) predicted.put(index, state);
        for (String id : active.inDimension(dimension)) {
            BitSet marks = active.data.getOrDefault(id, Map.of()).get(key);
            if (marks == null || !marks.get(index)) continue;
            Map<String, BitSet> groups =
                    active.types.getOrDefault(id, Map.of()).getOrDefault(key, Map.of());
            BitSet sameType =
                    groups.get(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
            if (sameType == null
                    || !sameType.get(index)
                    || filtered(active, id, key, index) && !ScanBlockTags.immovable(state))
                remove(active, id, key, index);
        }
        for (ScanWork scan : scans) {
            if (scan.world != active || !active.inDimension(scan.scanId, dimension)) continue;
            PalettedContainer<BlockState> captured = scan.captured.get(key);
            if (captured == null) continue;
            Block original =
                    captured.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15).getBlock();
            if (scan.blocks.contains(original)
                    && (original != state.getBlock() || !scan.matches(state))) {
                scan.removed.computeIfAbsent(key, ignored -> new BitSet(4096)).set(index);
            }
        }
    }

    private void remove(ScanWorld world, String dim, long key, int index) {
        BitSet marks = world.data.getOrDefault(dim, Map.of()).get(key);
        if (marks == null || !marks.get(index)) return;
        BitSet removed = new BitSet(4096);
        removed.set(index);
        remove(world, dim, key, removed);
    }

    private void remove(ScanWorld world, String dim, long key, BitSet removed) {
        BitSet marks = world.data.getOrDefault(dim, Map.of()).get(key);
        if (marks == null || !marks.intersects(removed)) return;
        marks.andNot(removed);
        clearFilter(world, dim, key, removed);
        Map<String, BitSet> groups = world.types.getOrDefault(dim, Map.of()).get(key);
        if (groups != null) {
            groups.values().forEach(bits -> bits.andNot(removed));
            groups.values().removeIf(BitSet::isEmpty);
            if (groups.isEmpty()) world.types.get(dim).remove(key);
        }
        if (marks.isEmpty()) world.data.get(dim).remove(key);
        world.sectionChanged(dim, key);
        world.persistence.changed();
        geometry.add(new Geometry(world, dim, key));
        // Chunks that have not been checked yet may still contain matches.
        prune(world, dim);
    }

    private static boolean filtered(ScanWorld world, String dim, long key, int index) {
        BitSet bits = world.immovableMarks.getOrDefault(dim, Map.of()).get(key);
        return bits != null && bits.get(index);
    }

    private static void clearFilter(ScanWorld world, String dim, long key, BitSet removed) {
        Map<Long, BitSet> sections = world.immovableMarks.get(dim);
        if (sections == null) return;
        BitSet bits = sections.get(key);
        if (bits != null) {
            bits.andNot(removed);
            if (bits.isEmpty()) sections.remove(key);
        }
        if (sections.isEmpty()) world.immovableMarks.remove(dim);
    }

    private void verify(Verification task) {
        if (task.level != level
                || task.world != active
                || !active.inDimension(task.scanId, dimension)) return;
        BitSet marks = task.world.data.getOrDefault(task.scanId, Map.of()).get(task.key);
        if (marks == null) return;
        LevelChunk chunk =
                level.getChunkSource()
                        .getChunk(
                                SectionPos.x(task.key),
                                SectionPos.z(task.key),
                                ChunkStatus.FULL,
                                false);
        if (chunk == null) return; // An unloaded section is never mistaken for air.
        if (SectionPos.y(task.key) < chunk.getMinSectionY()
                || SectionPos.y(task.key) > chunk.getMaxSectionY()) return;
        LevelChunkSection section =
                chunk.getSection(chunk.getSectionIndex(SectionPos.y(task.key) << 4));
        Map<String, BitSet> groups =
                task.world
                        .types
                        .getOrDefault(task.scanId, Map.of())
                        .getOrDefault(task.key, Map.of());
        Map<Integer, BlockState> predicted = predictions.getOrDefault(task.key, Map.of());
        BitSet removed = new BitSet(4096);
        for (var group : groups.entrySet()) {
            Identifier id = Identifier.tryParse(group.getKey());
            Block expected =
                    id == null ? null : BuiltInRegistries.BLOCK.getOptional(id).orElse(null);
            if (expected == null
                    || predicted.isEmpty()
                            && !section.maybeHas(state -> state.getBlock() == expected)) {
                removed.or(group.getValue());
            } else
                for (int index = group.getValue().nextSetBit(0);
                        index >= 0;
                        index = group.getValue().nextSetBit(index + 1)) {
                    BlockState state = stateAt(section, predicted, index);
                    if (state.getBlock() != expected
                            || filtered(task.world, task.scanId, task.key, index)
                                    && !ScanBlockTags.immovable(state)) removed.set(index);
                }
        }
        remove(task.world, task.scanId, task.key, removed);
    }

    private static BlockState stateAt(
            LevelChunkSection section, Map<Integer, BlockState> predicted, int index) {
        BlockState known = predicted.get(index);
        return known != null
                ? known
                : section.getBlockState(index & 15, index >> 8, index >> 4 & 15);
    }

    private void finish(Minecraft client, ScanWork scan) {
        scan.world.persistence.requestSave();
        boolean sameDimension = scan.world.inDimension(scan.scanId, dimension);
        prune(scan.world, scan.scanId);
        if (scan.notify && active == scan.world && sameDimension && client.player != null) {
            String waiting =
                    scan.area != null && scan.area.remaining() > 0
                            ? UiText.format(
                                    "%s chunks will be checked when loaded.", scan.area.remaining())
                            : "";
            client.gui
                    .hud
                    .getChat()
                    .addClientSystemMessage(
                            UiText.component(
                                    "Loaded chunks scanned: %s blocks found, %s new. %s",
                                    scan.found, scan.added, waiting));
        }
    }

    public void extract(LevelExtractionContext context) {
        if (context.level() != level || active == null) return;
        // Hidden scans keep no prepared lines in memory.
        if (!settings.overlays.get() || !settings.scans.get()) active.meshes.releasePrepared();
        if (!settings.overlays.get()) return;
        if (settings.scans.get())
            active.meshes.extract(
                    context,
                    active.inDimension(dimension),
                    settings.scanColor.get(),
                    settings.scanColor.faceFill().get()
                            ? settings.scanColor.faceOpacity().get().intValue()
                            : -1,
                    Strokes.width(settings.scanLineThickness.get()),
                    settings.scanThroughWalls.get());
        try (var ignored = Gizmos.withCollector(areaCollector)) {
            active.scans.values().stream()
                    .filter(
                            info ->
                                    settings.scanAreaOutlines.get()
                                            && info.dimension().equals(dimension)
                                            && info.areaVisible())
                    .forEach(
                            info -> {
                                var properties =
                                        Gizmos.cuboid(
                                                areaBox(bounds(info)),
                                                Strokes.box(
                                                        areaColor(info),
                                                        settings.scanAreaLineThickness.get(),
                                                        0));
                                if (settings.scanAreaThroughWalls.get())
                                    properties.setAlwaysOnTop();
                            });
        }
        Minecraft.getInstance().levelRenderer.addMainThreadGizmos(areaCollector.drainGizmos());
    }

    public static AABB areaBox(Bounds bounds) {
        return new AABB(
                bounds.minX,
                bounds.minY,
                bounds.minZ,
                (double) bounds.maxX + 1,
                (double) bounds.maxY + 1,
                (double) bounds.maxZ + 1);
    }

    /**
     * Cached between chunk completions; even distant trillion-chunk scans return a tiny preview.
     */
    public List<PendingChunks.Chunk> pendingChunkCoordinates(int limit) {
        if (active == null || limit <= 0) return List.of();
        if (!pendingPreviewDirty && pendingPreviewLimit == limit) return pendingPreview;
        List<PendingChunks.Area> areas =
                active.areas.stream()
                        .filter(
                                area ->
                                        active.inDimension(area.scanId, dimension)
                                                && area.remaining() > 0)
                        .map(
                                area ->
                                        new PendingChunks.Area(
                                                area.bounds.minX >> 4,
                                                area.bounds.minZ >> 4,
                                                area.bounds.maxX >> 4,
                                                area.bounds.maxZ >> 4,
                                                area.checked))
                        .toList();
        List<Long> queued =
                scans.stream()
                        .filter(
                                scan ->
                                        scan.world == active
                                                && scan.area == null
                                                && active.inDimension(scan.scanId, dimension))
                        .flatMap(scan -> scan.chunks.stream())
                        .map(chunk -> chunk.key)
                        .distinct()
                        .limit(limit)
                        .toList();
        pendingPreview = PendingChunks.sample(areas, queued, limit);
        pendingPreviewDirty = false;
        pendingPreviewLimit = limit;
        return pendingPreview;
    }

    /** Quiet status in the top-right corner with a small, configurable coordinate preview. */
    public void extractHud(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        hudBottom = 0;
        Minecraft client = Minecraft.getInstance();
        if (client.level != level
                || client.level == null
                || client.gui.screen() != null
                || client.gui.hud.isHidden()
                || active == null
                || !settings.overlays.get()) return;
        long pending = pendingChunks();
        if (pending == 0) return;
        List<String> lines = new ArrayList<>();
        lines.add(UiText.format("Scan: %s chunks remaining", pending));
        if (active.storageFull) lines.add(UiText.text("Paused: scan storage is full"));
        pendingChunkCoordinates(settings.scanPendingChunkLimit.get().intValue())
                .forEach(chunk -> lines.add(UiText.format("Chunk %s, %s", chunk.x(), chunk.z())));
        int textWidth = lines.stream().mapToInt(client.font::width).max().orElse(0);
        int x = graphics.guiWidth() - textWidth - 10;
        int top = MinimapHud.progressTop(client);
        // Opaque text on a backdrop dark enough to read over snow and sky.
        hudBottom = top + 9 + lines.size() * 11;
        graphics.fill(x - 4, top + 6, x + textWidth + 4, hudBottom, 0x90000000);
        for (int i = 0; i < lines.size(); i++)
            graphics.text(
                    client.font,
                    lines.get(i),
                    x + textWidth - client.font.width(lines.get(i)),
                    top + 10 + i * 11,
                    i == 0 ? 0xFFE6E6E8 : 0xFFB4B4B8,
                    false);
    }

    /**
     * Where the scan progress drawn this frame ends, or 0 when there is none, so HUD lines drawn
     * after it go underneath.
     */
    public int hudBottom() {
        return hudBottom;
    }

    /** Vanilla draws effect icons in the top-right corner: one row each for good and bad. */
    public static int effectRowsBottom(Minecraft client) {
        if (client.player == null) return 0;
        boolean beneficial = false, harmful = false;
        for (var effect : client.player.getActiveEffects()) {
            if (!effect.showIcon()) continue;
            if (effect.getEffect().value().isBeneficial()) beneficial = true;
            else harmful = true;
        }
        if (!beneficial && !harmful) return 0;
        return (client.isDemo() ? 15 : 0) + (harmful ? 51 : 25);
    }

    public boolean contains(BlockPos pos) {
        if (active == null) return false;
        return active.inDimension(dimension).stream()
                .anyMatch(
                        id -> {
                            BitSet marks =
                                    active.data
                                            .getOrDefault(id, Map.of())
                                            .get(SectionPos.asLong(pos));
                            return marks != null
                                    && marks.get(
                                            BlockScanGizmo.index(
                                                    pos.getX() & 15,
                                                    pos.getY() & 15,
                                                    pos.getZ() & 15));
                        });
    }

    List<ScanMeshes.Mesh> mesh(long section) {
        if (active == null) return null;
        return active.inDimension(dimension).stream()
                .map(id -> active.meshes.section(id, section))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    /** Changes whenever any scan's marks or the list of scans changes (-1 before loading). */
    public long revision() {
        return active == null ? -1 : active.revision;
    }

    /** A saved scan in a dimension, as offered by the map heatmap. */
    public record HeatScan(String id, String query, long marks) {}

    /** Saved scans of a dimension, newest first. */
    public List<HeatScan> scansIn(String dimension) {
        if (active == null) return List.of();
        List<HeatScan> out = new ArrayList<>();
        for (String id : active.inDimension(dimension)) {
            var info = active.scans.get(id);
            if (info == null) continue;
            out.add(new HeatScan(id, info.query(), active.source.total(id)));
        }
        out.sort(
                Comparator.<HeatScan>comparingLong(scan -> active.scans.get(scan.id()).createdAt())
                        .reversed());
        return out;
    }

    /**
     * A saved scan's area as the map shows it: its bounds, its area color, and the chunks it has
     * yet to check (null when none are left).
     */
    public record MapArea(String id, Bounds bounds, int color, @Nullable PendingRuns pending) {}

    /**
     * The pending chunks last worked out for a scan on the map, with what they came from: its
     * bounds, its unfinished areas and how many chunks each had checked. Checked chunks are only
     * ever added, so while those stay the same, so do the runs.
     */
    private record MapPending(
            Bounds bounds, List<Area> areas, int[] checked, @Nullable PendingRuns runs) {
        boolean matches(Bounds bounds, List<Area> areas, int[] checked) {
            if (!this.bounds.equals(bounds) || this.areas.size() != areas.size()) return false;
            for (int i = 0; i < areas.size(); i++)
                if (this.areas.get(i) != areas.get(i)) return false;
            return Arrays.equals(this.checked, checked);
        }
    }

    /** By scan ID, for the scans the map showed last. */
    private Map<String, MapPending> mapPending = new HashMap<>();

    /**
     * The areas of a dimension's saved scans that are shown on the map (see {@link
     * #setMapVisible}), oldest first, so newer ones lie over them.
     */
    public List<MapArea> mapAreas(String dimension) {
        Map<String, MapPending> kept = new HashMap<>();
        List<MapArea> out = new ArrayList<>();
        if (active != null) {
            for (String id : active.inDimension(dimension)) {
                var info = active.scans.get(id);
                if (info == null || !info.mapVisible()) continue;
                Bounds bounds = bounds(info);
                out.add(new MapArea(id, bounds, areaColor(info), pendingIn(id, bounds, kept)));
            }
            // Scans started in the same millisecond keep one order, as the Scans tab lists them.
            out.sort(
                    Comparator.<MapArea>comparingLong(
                                    area -> active.scans.get(area.id()).createdAt())
                            .thenComparing(MapArea::id));
        }
        mapPending = kept;
        return out;
    }

    /**
     * The chunks of a scan's area that it has yet to check, or null when none are left, worked out
     * again only once more of them are checked. Chunks a scan leaves out count as checked, so they
     * never show as pending.
     */
    private @Nullable PendingRuns pendingIn(
            String scan, Bounds bounds, Map<String, MapPending> kept) {
        List<Area> areas =
                active.areas.stream()
                        .filter(area -> area.scanId.equals(scan) && area.remaining() > 0)
                        .toList();
        if (areas.isEmpty()) return null;
        int[] checked = new int[areas.size()];
        for (int i = 0; i < checked.length; i++) checked[i] = areas.get(i).checked.size();
        MapPending pending = mapPending.get(scan);
        if (pending == null || !pending.matches(bounds, areas, checked))
            pending = new MapPending(bounds, areas, checked, PendingRuns.of(bounds, areas));
        kept.put(scan, pending);
        return pending.runs();
    }

    /**
     * Counts marked blocks per column cell ({@code 1 << cellShift} blocks square) for the scans of
     * a dimension, or only {@code scanId} when given; a block found by several scans counts once.
     * Keys pack the cell coordinates with {@link net.minecraft.world.level.ChunkPos#pack}. The
     * counts are kept, so the next call only recounts the sections changed since; the map is
     * read-only and follows those calls. {@link #releaseHeatCells} frees it.
     */
    public Long2IntMap heatCells(String dimension, String scanId, int cellShift) {
        if (active == null) {
            releaseHeatCells();
            return Long2IntMaps.EMPTY_MAP;
        }
        List<String> ids = active.inDimension(dimension);
        if (scanId != null) ids = ids.contains(scanId) ? List.of(scanId) : List.of();
        if (heat == null || !heat.follows(active, dimension, scanId, cellShift, ids)) {
            releaseHeatCells();
            heat = new ScanHeat(active, dimension, scanId, cellShift, ids);
            active.heatChanged = new LongOpenHashSet();
            heat.rebuild(active.data);
        } else if (!active.heatChanged.isEmpty()) {
            heat.update(active.data, active.heatChanged);
            active.heatChanged.clear();
        }
        return Long2IntMaps.unmodifiable(heat.cells());
    }

    /** Drops the counts {@link #heatCells} keeps (when the heatmap is closed). */
    public void releaseHeatCells() {
        if (heat == null) return;
        heat.world.heatChanged = null;
        heat = null;
    }

    public long markedCount() {
        if (active == null) return 0;
        Map<Long, BitSet> positions = new HashMap<>();
        for (String id : active.inDimension(dimension))
            active.data
                    .getOrDefault(id, Map.of())
                    .forEach(
                            (key, bits) -> {
                                positions.computeIfAbsent(key, ignored -> new BitSet()).or(bits);
                            });
        return positions.values().stream().mapToLong(BitSet::cardinality).sum();
    }

    public boolean busy() {
        return !scans.isEmpty()
                || !geometry.isEmpty()
                || !restoring.isEmpty()
                || !verification.isEmpty();
    }

    public int capturedSections() {
        return scans.stream().mapToInt(scan -> scan.captured.size()).sum();
    }

    public long paletteChecks() {
        return paletteChecks;
    }

    public long blockReads() {
        return blockReads;
    }

    public long pendingChunks() {
        if (active == null) return 0;
        return active.areas.stream()
                        .filter(area -> active.inDimension(area.scanId, dimension))
                        .mapToLong(Area::remaining)
                        .sum()
                + scans.stream()
                        .filter(
                                scan ->
                                        scan.world == active
                                                && scan.area == null
                                                && active.inDimension(scan.scanId, dimension))
                        .mapToLong(scan -> scan.chunks.size())
                        .sum();
    }

    public Summary summary(Minecraft client) {
        synchronize(client);
        if (active == null) return new Summary(Map.of(), 0, 0);
        Map<String, Map<Long, BitSet>> marks = new TreeMap<>();
        Map<String, Map<String, Map<Long, BitSet>>> typed = new TreeMap<>();
        Map<String, Map<String, Long>> counts = new TreeMap<>();
        active.scans.forEach(
                (id, info) -> {
                    String dim = info.dimension();
                    Map<String, Long> values =
                            counts.computeIfAbsent(dim, ignored -> new TreeMap<>());
                    active.queried
                            .getOrDefault(id, Set.of())
                            .forEach(block -> values.putIfAbsent(block, 0L));
                    active.data
                            .getOrDefault(id, Map.of())
                            .forEach(
                                    (key, bits) ->
                                            marks.computeIfAbsent(dim, ignored -> new HashMap<>())
                                                    .computeIfAbsent(key, ignored -> new BitSet())
                                                    .or(bits));
                    active.types
                            .getOrDefault(id, Map.of())
                            .forEach(
                                    (key, groups) ->
                                            groups.forEach(
                                                    (block, bits) ->
                                                            typed.computeIfAbsent(
                                                                            dim,
                                                                            ignored ->
                                                                                    new HashMap<>())
                                                                    .computeIfAbsent(
                                                                            block,
                                                                            ignored ->
                                                                                    new HashMap<>())
                                                                    .computeIfAbsent(
                                                                            key,
                                                                            ignored -> new BitSet())
                                                                    .or(bits)));
                });
        long total = 0;
        for (var dim : marks.entrySet()) {
            total += dim.getValue().values().stream().mapToLong(BitSet::cardinality).sum();
            typed.getOrDefault(dim.getKey(), Map.of())
                    .forEach(
                            (block, sections) ->
                                    counts.get(dim.getKey())
                                            .put(
                                                    block,
                                                    sections.values().stream()
                                                            .mapToLong(BitSet::cardinality)
                                                            .sum()));
        }
        long pending = active.scans.keySet().stream().mapToLong(this::pendingChunks).sum();
        return new Summary(counts, total, pending);
    }

    public void flush() {
        worlds.values()
                .forEach(
                        world -> {
                            if (world.persistence.dirty()) save(world);
                        });
        store.flush();
    }

    /**
     * One area per chunk, or a single bounding area with the finished chunks already checked,
     * whichever saves fewer entries.
     */
    private static List<Area> deferredAreas(ScanWork scan, Set<Long> unfinished) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (long key : unfinished) {
            int x = (int) key, z = (int) (key >> 32);
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
        }
        long box = ((long) maxX - minX + 1) * ((long) maxZ - minZ + 1);
        long perArea = 1L + scan.blocks.size() + scan.immovableOnly.size();
        int minY = DimensionType.MIN_Y;
        int maxY = DimensionType.MAX_Y;
        if (unfinished.size() * perArea <= perArea + box - unfinished.size()) {
            List<Area> areas = new ArrayList<>();
            for (long key : unfinished) {
                int x = (int) key << 4, z = (int) (key >> 32) << 4;
                areas.add(
                        new Area(
                                scan.scanId,
                                scan.selection(),
                                new Bounds(x, minY, z, x + 15, maxY, z + 15)));
            }
            return areas;
        }
        var checked = new SnapshotChunks();
        for (int x = minX; x <= maxX; x++)
            for (int z = minZ; z <= maxZ; z++) {
                long key = ChunkPos.pack(x, z);
                if (!unfinished.contains(key)) checked.add(key);
            }
        return List.of(
                new Area(
                        scan.scanId,
                        scan.selection(),
                        new Bounds(
                                minX << 4,
                                minY,
                                minZ << 4,
                                (maxX << 4) + 15,
                                maxY,
                                (maxZ << 4) + 15),
                        checked));
    }

    public void close() {
        // Preserve unfinished loaded-only work as deferred chunk areas instead of scanning at
        // shutdown.
        for (ScanWork scan : scans) {
            if (scan.area != null) {
                scan.area.inFlight.clear();
                continue;
            }
            // Bounds wholly above or below the world have nothing to find later either.
            if (scan.bounds != null) continue;
            Set<Long> unfinished = new HashSet<>();
            scan.chunks.forEach(chunk -> unfinished.add(chunk.key));
            captures.stream()
                    .filter(capture -> capture.scan == scan)
                    .forEach(capture -> unfinished.add(capture.chunk.getPos().pack()));
            if (unfinished.isEmpty()) continue;
            List<Area> deferred = deferredAreas(scan, unfinished);
            long entries =
                    deferred.stream()
                            .mapToLong(
                                    area ->
                                            1
                                                    + area.ids.size()
                                                    + area.checked.size()
                                                    + area.immovableOnly.size())
                            .sum();
            long[] metadata = scan.world.metadataUsage();
            if (scan.world.source.storedEntries() + metadata[0] + entries >= entryLimit
                    || scan.world.source.storedBytes() + metadata[1] + 64 * entries >= byteLimit) {
                // Keep the library saveable; the found marks are kept either way.
                Pocket.LOGGER.warn(
                        "Not deferring {} unfinished scan chunks: scan storage is full",
                        unfinished.size());
                scan.world.scans.computeIfPresent(scan.scanId, (id, info) -> info.withStopped());
                scan.world.persistence.changed();
                continue;
            }
            scan.world.areas.addAll(deferred);
            scan.world.persistence.changed();
        }
        captures.clear();
        scans.clear();
        flush();
        loads.clear();
        store.close();
    }
}
