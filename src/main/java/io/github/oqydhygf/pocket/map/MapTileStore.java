package io.github.oqydhygf.pocket.map;

import io.github.oqydhygf.pocket.AtomicFiles;
import io.github.oqydhygf.pocket.BrokenFileBackup;
import io.github.oqydhygf.pocket.Pocket;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Per-world, per-dimension compressed tile storage with a bounded RAM LRU cache, asynchronous
 * off-thread disk I/O, and precomputed downsampled LOD pyramid (levels 1..{@value #MAX_LOD}).
 *
 * <p>All public methods are called from the owner (client) thread except {@link #worldDirectory},
 * while disk reads, disk writes, and LOD downsampling run on dedicated daemon I/O threads. The
 * owner thread never touches the file system.
 *
 * <p>Frame pinning: the owner advances an epoch every frame/tick ({@link #advanceEpoch}). Entries
 * used in the current or previous epoch are never evicted, so a screenful of tiles stays resident
 * even when it is larger than the cap (the cap is then exceeded by at most the visible set).
 *
 * <p>LOD updates are coalesced: saved level-0 tiles queue their snapshot, and the pyramid is
 * rebuilt in batches (each parent read and written once per batch) at most every {@value
 * #LOD_REBUILD_DELAY_SECONDS} seconds, or immediately on {@link #flush} / {@link #rebuildLodsNow}.
 * Meanwhile the dimension's LOD marker is off disk, so a game that stops before they are rebuilt
 * has the whole pyramid redrawn on the next open.
 */
public final class MapTileStore implements AutoCloseable {
    public static final int MAX_LOD = 7;
    private static final int LOD_TILE_BYTES = MapTile.TILE_PIXELS * MapTile.TILE_PIXELS * 4;
    private static final int LOD_REBUILD_DELAY_SECONDS = 10;
    private static final long LOD_REBUILD_DELAY_NANOS = LOD_REBUILD_DELAY_SECONDS * 1_000_000_000L;
    private static final int LOD_BATCH_TILES = 16;
    private static final int MAX_KNOWN_MISSING = 65_536;
    private static final int READ_THREADS = 2;
    private static final long WRITE_RETRY_DELAY_NANOS = 5_000_000_000L;
    private static final int MAX_WRITE_ATTEMPTS = 4;
    // Temp files younger than this may belong to a write that is still running.
    private static final long STALE_TEMP_MILLIS = 10 * 60 * 1000L;
    private static final int MAX_FOLDER_NAME = 80;
    private static final int FOLDER_HASH_SUFFIX = 13; // '_' + 12 hex digits
    private static final Set<String> WINDOWS_RESERVED_NAMES = windowsReservedNames();

    public record TileKey(String dimension, int level, int tx, int tz) {}

    /**
     * What the map shows, to read the tiles it needs first and skip those it no longer does: the
     * area on screen around {@code (centerX, centerZ)} (in blocks), the area it is zooming towards,
     * if any, and the finest LOD level still needed ({@code minLevel}). Tiles of {@code dimension}
     * at or above {@code minLevel} reaching into either area, or within one tile of them, are
     * needed.
     */
    public record Viewport(
            String dimension,
            double centerX,
            double centerZ,
            double halfWidth,
            double halfHeight,
            double targetCenterX,
            double targetCenterZ,
            double targetHalfWidth,
            double targetHalfHeight,
            int minLevel) {
        /** A view standing still at its own zoom. */
        public Viewport(
                String dimension,
                double centerX,
                double centerZ,
                double halfWidth,
                double halfHeight) {
            this(
                    dimension,
                    centerX,
                    centerZ,
                    halfWidth,
                    halfHeight,
                    centerX,
                    centerZ,
                    halfWidth,
                    halfHeight,
                    0);
        }

        /** A view zooming toward another area, accepting any level. */
        public Viewport(
                String dimension,
                double centerX,
                double centerZ,
                double halfWidth,
                double halfHeight,
                double targetCenterX,
                double targetCenterZ,
                double targetHalfWidth,
                double targetHalfHeight) {
            this(
                    dimension,
                    centerX,
                    centerZ,
                    halfWidth,
                    halfHeight,
                    targetCenterX,
                    targetCenterZ,
                    targetHalfWidth,
                    targetHalfHeight,
                    0);
        }

        /** How far tile {@code key} lies from what is shown (in blocks), or -1 when not needed. */
        double distance(TileKey key) {
            if (!key.dimension().equals(dimension) || key.level() < minLevel) return -1;
            double size = (double) MapTile.TILE_PIXELS * (1L << key.level());
            double x0 = key.tx() * size;
            double z0 = key.tz() * size;
            double near =
                    distance(x0, z0, size, centerX, centerZ, halfWidth + size, halfHeight + size);
            double far =
                    distance(
                            x0,
                            z0,
                            size,
                            targetCenterX,
                            targetCenterZ,
                            targetHalfWidth + size,
                            targetHalfHeight + size);
            if (near < 0) return far;
            return far < 0 ? near : Math.min(near, far);
        }

        /**
         * How far a tile ({@code size} blocks from {@code (x0, z0)}) lies from a center, or -1 when
         * it is out of reach of the area around it.
         */
        private static double distance(
                double x0,
                double z0,
                double size,
                double cx,
                double cz,
                double reachX,
                double reachZ) {
            double dx = Math.max(0, Math.max(x0 - cx, cx - (x0 + size)));
            double dz = Math.max(0, Math.max(z0 - cz, cz - (z0 + size)));
            if (dx > reachX || dz > reachZ) return -1;
            return Math.hypot(dx, dz);
        }
    }

    /** A tile to read: why (one of the classes below), when asked, and its generation then. */
    private static final class ReadRequest {
        // Stashed chunks wait on it; asked by the map view; asked for anything else.
        static final int STASHED = 0, VIEW = 1, BACKGROUND = 2;

        final TileKey key;
        final long gen;
        final long order;
        int kind;
        // Asked by the map view, then for something else too: read wherever the view is by then.
        boolean kept;

        ReadRequest(TileKey key, long gen, long order, int kind) {
            this.key = key;
            this.gen = gen;
            this.order = order;
            this.kind = kind;
        }
    }

    public static final class LodTile {
        public final int level;
        public final int tx;
        public final int tz;
        public final int[] argb;
        public int version = 1;

        LodTile(int level, int tx, int tz, int[] argb) {
            this.level = level;
            this.tx = tx;
            this.tz = tz;
            this.argb = argb;
        }
    }

    private record LoadedResult(
            TileKey key,
            long generation,
            MapTile tile,
            LodTile lod,
            boolean missing,
            int lodEpoch,
            boolean skipped) {
        LoadedResult(TileKey key, long generation, MapTile tile, LodTile lod, boolean missing) {
            this(key, generation, tile, lod, missing, -1, false);
        }

        LoadedResult(
                TileKey key,
                long generation,
                MapTile tile,
                LodTile lod,
                boolean missing,
                int lodEpoch) {
            this(key, generation, tile, lod, missing, lodEpoch, false);
        }

        /** A read dropped before it began: the map no longer shows the tile. */
        static LoadedResult skipped(TileKey key) {
            return new LoadedResult(key, 0L, null, null, false, -1, true);
        }
    }

    /** One resident entry: a {@link MapTile} or {@link LodTile}, its size, and last-use epoch. */
    private static final class Slot {
        final Object value;
        int bytes;
        long epoch;

        Slot(Object value, int bytes, long epoch) {
            this.value = value;
            this.bytes = bytes;
            this.epoch = epoch;
        }
    }

    /**
     * A tile snapshot whose disk write failed; it stays in {@code inFlightWrites} until retried.
     */
    private record FailedWrite(TileKey key, MapTile.Snapshot snap, long failedAtNanos) {}

    private record PendingChunkOp(
            int localIdx,
            byte[] colors,
            short[] heights,
            int[] blocks,
            int[] columns,
            int[] layers,
            long stamp,
            boolean remove) {}

    private static final String LOD_SIGNATURE_FILE = "lod-palette.txt";

    private final Path worldDir;
    private final Consumer<String> warning;
    private final SurfaceNames.Blocks blocks;
    private final SurfaceNames.Biomes biomes;
    // Palette the LOD pyramid is drawn with; LOD files from another palette read as missing.
    private volatile int lodSignature;
    // Bumped whenever the palette changes so LOD reads started before it are dropped.
    private volatile int lodEpoch;
    private final ExecutorService writer;
    // Writer only. Incremental saves can fail between slices of a full rebuild.
    private final Set<String> incompleteLods = new HashSet<>();
    // Writer only. Markers taken off disk while saved tiles wait for their LOD parents, and what
    // to put back once they are drawn (null for nothing).
    private final Map<String, @Nullable String> heldLodMarkers = new HashMap<>();

    /**
     * Tiles waiting to be read, taken by the reader threads best first: those whose stashed chunks
     * wait on them, then those of the map view nearest its center (dropped once out of view, unless
     * asked for otherwise too), then any others in the order asked (never dropped).
     */
    private final Object readLock = new Object();

    private final ArrayList<ReadRequest> readQueue = new ArrayList<>();
    private final HashMap<TileKey, ReadRequest> queuedReads = new HashMap<>();
    private long nextReadOrder;
    private volatile @Nullable Viewport viewport;

    private final LinkedHashMap<TileKey, Slot> lru = new LinkedHashMap<>(64, 0.75f, true);
    // The same entries, found without counting as a use (which moves them in the LRU order).
    private final HashMap<TileKey, Slot> resident = new HashMap<>();
    private final Set<TileKey> loading = new HashSet<>();
    // Tiles asked for other than by the map view once a reader had taken them: asked for again
    // should the reader have skipped them as out of view.
    private final Set<TileKey> askedWhileRead = new HashSet<>();
    // Bounded: forgetting an entry only costs one more off-thread existence check.
    private final Set<TileKey> knownMissing =
            Collections.newSetFromMap(
                    new LinkedHashMap<>(256, 0.75f, false) {
                        @Override
                        protected boolean removeEldestEntry(Map.Entry<TileKey, Boolean> eldest) {
                            return size() > MAX_KNOWN_MISSING;
                        }
                    });
    private final Map<TileKey, List<PendingChunkOp>> stashedOps = new HashMap<>();
    private final Map<TileKey, Long> keyGenerations =
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<TileKey, Long> eldest) {
                    return size() > MAX_KNOWN_MISSING;
                }
            };
    private long nextGeneration = 1L;

    /**
     * What each tile last changed to, so its drawn images stay valid while it is reloaded: a tile
     * dropped from RAM and read again holds what it did, and keeps its revision. Level-0 tiles also
     * keep the revision their edge chunks (which the tiles around shade against) last changed at.
     * Bounded: a forgotten tile only gets a new revision, and is drawn again.
     */
    private static final class Revision {
        long content;
        long edge;
        // The tile object (its id) the revision was last checked against, and its change counters
        // then; 0 for none.
        long seen;
        int seenVersion;
        int seenEdgeVersion;
    }

    private final Map<TileKey, Revision> revisions =
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<TileKey, Revision> eldest) {
                    return size() > MAX_KNOWN_MISSING;
                }
            };
    private long nextRevision = 1L;
    private final ConcurrentHashMap<TileKey, MapTile.Snapshot> inFlightWrites =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<TileKey, int[]> inFlightLodWrites = new ConcurrentHashMap<>();

    /** Level-0 tiles whose LOD rebuild is running on the writer. */
    private final Set<TileKey> lodRebuilding = ConcurrentHashMap.newKeySet();

    private final ConcurrentLinkedQueue<FailedWrite> failedWrites = new ConcurrentLinkedQueue<>();
    // Consecutive failed writes per tile, counted on the writer thread.
    private final ConcurrentHashMap<TileKey, Integer> writeFailures = new ConcurrentHashMap<>();
    // Tiles whose unreadable file could not be backed up: never overwritten this session.
    private final Set<TileKey> unwritableTiles = ConcurrentHashMap.newKeySet();
    private final Set<TileKey> reportedUnreadable = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<LoadedResult> completedLoads =
            new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<LoadedResult> updatedLods = new ConcurrentLinkedQueue<>();
    private final Set<String> dimensions = new LinkedHashSet<>();
    private final Set<TileKey> dirtyTiles = new LinkedHashSet<>();
    private final List<Future<?>> pendingWriteFutures = new ArrayList<>();
    // Latest saved snapshot of each level-0 tile whose LOD parents still need rebuilding.
    private final LinkedHashMap<TileKey, MapTile.Snapshot> pendingLodSources =
            new LinkedHashMap<>();
    private long lodPendingSinceNanos;
    // Dimensions whose LOD marker is held off disk until pendingLodSources has been drawn.
    private final Set<String> lodMarkersHeld = new HashSet<>();

    private long maxBytes;
    private long usedBytes;
    private long epoch;
    private boolean dimensionsDirty;

    /** When saving the dimension list last failed, or null once that is being retried. */
    private volatile @Nullable Long dimensionsFailedAtNanos;

    // Writer thread only.
    private boolean dimensionsFailureReported;

    private volatile boolean closed;

    public MapTileStore(
            Path rootDirectory, String worldKey, long maxBytes, Consumer<String> warning) {
        this(
                rootDirectory,
                worldKey,
                maxBytes,
                warning,
                SurfaceNames.CURRENT,
                SurfaceNames.NO_BIOMES);
    }

    /**
     * @param blocks the block state numbering the tiles of this store are sampled under, which must
     *     stay the same while it is open: tiles are written in the background, maybe after Fabric
     *     numbers the states anew on leaving a server
     */
    public MapTileStore(
            Path rootDirectory,
            String worldKey,
            long maxBytes,
            Consumer<String> warning,
            SurfaceNames.Blocks blocks,
            SurfaceNames.Biomes biomes) {
        this.blocks = blocks;
        this.biomes = biomes;
        this.lodSignature = SurfaceData.colorizer().signature();
        this.worldDir = worldDirectory(rootDirectory, worldKey);
        this.maxBytes = Math.max(4L * 1024 * 1024, maxBytes);
        this.warning = warning;
        ThreadFactory readers =
                Thread.ofPlatform()
                        .daemon()
                        .priority(Thread.MIN_PRIORITY + 1)
                        .name("pocket-map-read-", 0)
                        .factory();
        for (int i = 0; i < READ_THREADS; i++) readers.newThread(this::readLoop).start();
        this.writer =
                Executors.newSingleThreadExecutor(
                        Thread.ofPlatform()
                                .daemon()
                                .priority(Thread.MIN_PRIORITY + 1)
                                .name("pocket-map-write")
                                .factory());
        loadDimensionIndex();
        pendingWriteFutures.add(writer.submit(this::deleteStaleTempFiles));
        // LODs drawn with another palette or by another version (or none recorded yet) are
        // rebuilt in the background.
        for (String dimension : dimensions) {
            if (!lodPaletteMatches(dimension)) startFullLodRebuild(dimension);
        }
    }

    /**
     * Switches the LOD pyramid to a new palette: resident LOD tiles are dropped and every
     * dimension's pyramid is redrawn from its saved tiles on the writer thread.
     */
    public void setLodSignature(int signature) {
        if (closed || signature == lodSignature) return;
        lodSignature = signature;
        lodEpoch++;
        Iterator<Map.Entry<TileKey, Slot>> it = lru.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<TileKey, Slot> entry = it.next();
            if (entry.getKey().level > 0) {
                usedBytes -= entry.getValue().bytes;
                it.remove();
                resident.remove(entry.getKey());
            }
        }
        knownMissing.removeIf(key -> key.level > 0);
        // Drop queued LOD reads cleanly under readLock. Reads already taken by a reader stay in
        // loading until drainCompleted() discards their old-epoch result, preventing duplicates.
        synchronized (readLock) {
            Iterator<ReadRequest> readIt = readQueue.iterator();
            while (readIt.hasNext()) {
                ReadRequest request = readIt.next();
                if (request.key.level > 0) {
                    readIt.remove();
                    queuedReads.remove(request.key);
                    loading.remove(request.key);
                }
            }
        }
        askedWhileRead.removeIf(key -> key.level > 0);
        // Every image is drawn again with the new palette.
        revisions.keySet().removeIf(key -> key.level > 0);
        // Saved tiles still waiting for their parents are covered by the full rebuild.
        pendingLodSources.clear();
        lodPendingSinceNanos = 0L;
        for (String dimension : List.copyOf(dimensions)) startFullLodRebuild(dimension);
        releaseLodMarkers();
    }

    /**
     * What a dimension's marker holds once its LODs are drawn with this palette and version, up to
     * {@link #MAX_LOD}: a pyramid drawn to fewer levels is redrawn to add the coarser ones.
     */
    static String lodMarker(int signature) {
        return Integer.toHexString(signature)
                + " v"
                + Integer.toHexString(MapTile.LOD_VERSION)
                + " l"
                + MAX_LOD;
    }

    /** Leave the marker absent so the next open retries the entire dimension. */
    private void invalidateLodsOnWriter(String dimension) {
        incompleteLods.add(dimension);
        try {
            Files.deleteIfExists(
                    worldDir.resolve(dimensionFolderName(dimension)).resolve(LOD_SIGNATURE_FILE));
        } catch (IOException | RuntimeException exception) {
            warning.accept("Could not clear map LOD marker: " + exception.getMessage());
        }
    }

    /**
     * Takes a dimension's marker off disk before a tile whose LOD parents change is saved: should
     * the game stop before they are drawn, the next open redraws the whole pyramid.
     */
    private void holdLodMarkerOnWriter(String dimension) {
        if (heldLodMarkers.containsKey(dimension)) return;
        Path marker = worldDir.resolve(dimensionFolderName(dimension)).resolve(LOD_SIGNATURE_FILE);
        String held = null;
        try {
            if (Files.isRegularFile(marker)) {
                held = Files.readString(marker, StandardCharsets.UTF_8).trim();
                Files.delete(marker);
            }
        } catch (IOException | RuntimeException exception) {
            warning.accept("Could not clear map LOD marker: " + exception.getMessage());
        }
        heldLodMarkers.put(dimension, held);
    }

    /** Puts a held marker back once the LOD parents of the tiles saved meanwhile are drawn. */
    private void releaseLodMarkerOnWriter(String dimension) {
        String held = heldLodMarkers.remove(dimension);
        if (held == null || incompleteLods.contains(dimension)) return;
        try {
            Files.writeString(
                    worldDir.resolve(dimensionFolderName(dimension)).resolve(LOD_SIGNATURE_FILE),
                    held,
                    StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException exception) {
            warning.accept("Could not restore map LOD marker: " + exception.getMessage());
        }
    }

    /**
     * Once no saved tile waits for its LOD parents, queues putting the held markers back behind the
     * rebuilds that draw them.
     */
    private void releaseLodMarkers() {
        if (lodMarkersHeld.isEmpty() || !pendingLodSources.isEmpty()) return;
        List<String> held = List.copyOf(lodMarkersHeld);
        lodMarkersHeld.clear();
        pendingWriteFutures.add(writer.submit(() -> held.forEach(this::releaseLodMarkerOnWriter)));
    }

    private boolean lodPaletteMatches(String dimension) {
        Path marker = worldDir.resolve(dimensionFolderName(dimension)).resolve(LOD_SIGNATURE_FILE);
        try {
            return Files.isRegularFile(marker)
                    && lodMarker(lodSignature)
                            .equals(Files.readString(marker, StandardCharsets.UTF_8).trim());
        } catch (IOException exception) {
            return false;
        }
    }

    /**
     * Queues a redraw of a dimension's whole LOD pyramid. It runs on the writer thread one batch
     * per task, so tile saves queued meanwhile are written between batches instead of after it all.
     */
    private void startFullLodRebuild(String dimension) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        pendingWriteFutures.add(done);
        writer.submit(() -> rebuildAllLodsOnWriter(dimension, done));
    }

    /**
     * Lists a dimension's saved level-0 tiles and starts redrawing their LOD parents. Tiles of an
     * older layout, read for it anyway, are saved again in the current one.
     */
    private void rebuildAllLodsOnWriter(String dimension, CompletableFuture<Void> done) {
        incompleteLods.remove(dimension);
        int signature = lodSignature;
        Path folder = worldDir.resolve(dimensionFolderName(dimension));
        List<int[]> coords = new ArrayList<>();
        if (Files.isDirectory(folder)) {
            try (Stream<Path> files = Files.list(folder)) {
                files.forEach(
                        file -> {
                            String name = file.getFileName().toString();
                            if (!name.startsWith("t.") || !name.endsWith(".umap")) return;
                            String[] parts = name.substring(2, name.length() - 5).split("\\.");
                            if (parts.length != 2) return;
                            try {
                                coords.add(
                                        new int[] {
                                            Integer.parseInt(parts[0]), Integer.parseInt(parts[1])
                                        });
                            } catch (NumberFormatException ignored) {
                            }
                        });
            } catch (IOException | RuntimeException exception) {
                warning.accept(
                        "Could not list map tiles for LOD rebuild: " + exception.getMessage());
                done.complete(null);
                return;
            }
        }
        // Group tiles that share parents, coarse ones first, then in quadrants within them (Z
        // order): siblings come one after another, so a batch holds whole groups of them, each
        // parent is rewritten as few times as possible, and few siblings are read back to draw it.
        coords.sort(
                (a, b) -> {
                    int c = Integer.compare(a[1] >> MAX_LOD, b[1] >> MAX_LOD);
                    if (c != 0) return c;
                    c = Integer.compare(a[0] >> MAX_LOD, b[0] >> MAX_LOD);
                    return c != 0 ? c : Integer.compare(quadrantOrder(a), quadrantOrder(b));
                });
        rebuildLodSliceOnWriter(dimension, signature, coords, 0, done);
    }

    /** Where a tile comes in Z order within its coarsest parent: x and z bits interleaved. */
    private static int quadrantOrder(int[] coord) {
        int order = 0;
        for (int bit = 0; bit < MAX_LOD; bit++) {
            order |= ((coord[0] >> bit) & 1) << (bit * 2);
            order |= ((coord[1] >> bit) & 1) << (bit * 2 + 1);
        }
        return order;
    }

    /**
     * Redraws the LOD parents of one batch of listed tiles, then queues the next batch behind any
     * saves submitted meanwhile. Records the palette once the last batch is done.
     */
    private void rebuildLodSliceOnWriter(
            String dimension,
            int signature,
            List<int[]> coords,
            int start,
            CompletableFuture<Void> done) {
        boolean continued = false;
        try {
            if (closed) return; // resumes on the next open: the palette is not recorded yet
            if (lodSignature != signature) return; // superseded by a newer palette
            int end = Math.min(coords.size(), start + LOD_BATCH_TILES);
            LinkedHashMap<TileKey, MapTile.Snapshot> batch = new LinkedHashMap<>();
            for (int i = start; i < end; i++) {
                int[] coord = coords.get(i);
                TileKey key = new TileKey(dimension, 0, coord[0], coord[1]);
                MapTile.Snapshot snap = inFlightWrites.get(key);
                if (snap == null) {
                    Path path = tilePath(dimension, coord[0], coord[1]);
                    MapTile tile;
                    try {
                        tile = MapTile.readFile(path, coord[0], coord[1], blocks, biomes);
                    } catch (IOException | RuntimeException exception) {
                        continue; // reported (and backed up) when the tile itself is loaded
                    }
                    snap = tile.snapshot();
                    if (tile.savesToNewerLayout() && !unwritableTiles.contains(key)) {
                        // Read anyway: saved again in the current layout, it takes less room.
                        try {
                            MapTile.writeFile(path, snap, blocks, biomes);
                        } catch (IOException | RuntimeException exception) {
                            // It stays as it is, and is saved anew once it changes.
                        }
                    }
                }
                batch.put(key, snap);
            }
            if (!batch.isEmpty()) rebuildLodsOnWriter(batch);
            if (end < coords.size()) {
                writer.submit(
                        () -> rebuildLodSliceOnWriter(dimension, signature, coords, end, done));
                continued = true;
                return;
            }
            if (lodSignature != signature || incompleteLods.contains(dimension)) return;
            if (heldLodMarkers.containsKey(dimension)) {
                // Tiles saved meanwhile still wait for their parents: it goes back with theirs.
                heldLodMarkers.put(dimension, lodMarker(signature));
                return;
            }
            Path folder = worldDir.resolve(dimensionFolderName(dimension));
            Files.createDirectories(folder);
            Files.writeString(
                    folder.resolve(LOD_SIGNATURE_FILE),
                    lodMarker(signature),
                    StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException exception) {
            warning.accept("Could not rebuild map LODs: " + exception.getMessage());
        } finally {
            if (!continued) done.complete(null);
        }
    }

    public static Path worldDirectory(Path rootDirectory, String worldKey) {
        return rootDirectory.resolve(Pocket.sha256Hex(worldKey));
    }

    /** How much disk space a world's map takes: every file under its folder. */
    public record DiskUsage(long bytes, int files) {
        public static final DiskUsage NONE = new DiskUsage(0, 0);
    }

    /**
     * Measures a world's map folder. Files that vanish or cannot be read while it is walked (the
     * store may be writing) are skipped.
     */
    public static DiskUsage diskUsage(Path worldDirectory) throws IOException {
        if (!Files.isDirectory(worldDirectory)) return DiskUsage.NONE;
        long[] totals = new long[2];
        Files.walkFileTree(
                worldDirectory,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                        if (attributes.isRegularFile()) {
                            totals[0] += attributes.size();
                            totals[1]++;
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exception) {
                        return FileVisitResult.CONTINUE;
                    }
                });
        return new DiskUsage(totals[0], (int) Math.min(Integer.MAX_VALUE, totals[1]));
    }

    /**
     * Deletes a world's map folder and everything in it. Run it only while no store has that world
     * open. Deletes as much as it can.
     *
     * @return how many files or folders could not be deleted
     */
    public static int deleteWorld(Path worldDirectory, Consumer<String> warning) {
        if (!Files.exists(worldDirectory, LinkOption.NOFOLLOW_LINKS)) return 0;
        int[] failed = new int[1];
        try {
            Files.walkFileTree(
                    worldDirectory,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(
                                Path file, BasicFileAttributes attributes) {
                            delete(file);
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exception) {
                            delete(file);
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(
                                Path directory, @Nullable IOException exception) {
                            delete(directory);
                            return FileVisitResult.CONTINUE;
                        }

                        private void delete(Path path) {
                            try {
                                Files.deleteIfExists(path);
                            } catch (IOException exception) {
                                failed[0]++;
                                warning.accept(
                                        "Could not delete map file " + path + ": " + exception);
                            }
                        }
                    });
        } catch (IOException exception) {
            failed[0]++;
            warning.accept("Could not delete the map in " + worldDirectory + ": " + exception);
        }
        return failed[0];
    }

    /**
     * Folder name for a dimension. Plain identifiers keep a readable name ({@code
     * minecraft:overworld} becomes {@code minecraft__overworld}); anything else (unsafe characters,
     * names that could collide such as {@code a_:b} and {@code a:_b}, {@code .} or {@code ..},
     * Windows-reserved or overlong names) gets a sanitized prefix plus a hash, so every name stays
     * inside the world folder and belongs to a single dimension.
     */
    public static String dimensionFolderName(String dimension) {
        StringBuilder sb = new StringBuilder(dimension.length());
        boolean safe = true;
        for (int i = 0; i < dimension.length(); i++) {
            char c = dimension.charAt(i);
            if ((c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '_'
                    || c == '-'
                    || c == '.') {
                sb.append(c);
            } else if (c == ':') {
                sb.append("__");
            } else {
                sb.append('_');
                safe = false;
            }
        }
        // "__" reads back as ':' only while no '_' touches a ':' and the name has no "__" itself.
        boolean unambiguous =
                !dimension.contains("__") && !dimension.contains("_:") && !dimension.contains(":_");
        if (safe && unambiguous && isPortableName(sb)) return sb.toString();
        sb.setLength(Math.min(sb.length(), MAX_FOLDER_NAME - FOLDER_HASH_SUFFIX));
        sb.append('_').append(Pocket.sha256Hex(dimension, 6));
        if (isWindowsReserved(sb)) sb.insert(0, '_');
        return sb.toString();
    }

    /** Non-empty, not overlong, no trailing dot (which also rules out . and ..), not reserved. */
    private static boolean isPortableName(CharSequence name) {
        return !name.isEmpty()
                && name.length() <= MAX_FOLDER_NAME
                && name.charAt(name.length() - 1) != '.'
                && !isWindowsReserved(name);
    }

    /** Windows refuses device names such as {@code con} or {@code com1.txt} as file names. */
    private static boolean isWindowsReserved(CharSequence name) {
        String text = name.toString();
        int dot = text.indexOf('.');
        return WINDOWS_RESERVED_NAMES.contains(dot < 0 ? text : text.substring(0, dot));
    }

    private static Set<String> windowsReservedNames() {
        Set<String> names = new HashSet<>(List.of("con", "prn", "aux", "nul"));
        for (int i = 0; i <= 9; i++) {
            names.add("com" + i);
            names.add("lpt" + i);
        }
        return Set.copyOf(names);
    }

    public Path tilePath(String dimension, int tx, int tz) {
        return worldDir.resolve(dimensionFolderName(dimension))
                .resolve("t." + tx + "." + tz + ".umap");
    }

    public Path lodPath(String dimension, int level, int tx, int tz) {
        return worldDir.resolve(dimensionFolderName(dimension))
                .resolve("lod" + level)
                .resolve("t." + tx + "." + tz + ".ulod");
    }

    public Path worldDirectory() {
        return worldDir;
    }

    public Set<String> knownDimensions() {
        return Collections.unmodifiableSet(dimensions);
    }

    /** Marks the store key of a ceiling dimension's caverns ({@link #cavesKey}). */
    private static final String CAVES_SUFFIX = "#caves";

    /**
     * Store key of the caverns under a ceiling dimension's roof (The Nether), kept as a map of its
     * own beside the dimension's top. {@code #} never appears in a dimension id.
     */
    public static String cavesKey(String dimension) {
        return dimension + CAVES_SUFFIX;
    }

    /** Whether a store key holds a ceiling dimension's caverns. */
    public static boolean isCavesKey(String key) {
        return key.endsWith(CAVES_SUFFIX);
    }

    /** The dimension a store key belongs to. */
    public static String dimensionOf(String key) {
        return isCavesKey(key) ? key.substring(0, key.length() - CAVES_SUFFIX.length()) : key;
    }

    public void registerDimension(String dimension) {
        if (dimension != null && dimensions.add(dimension)) {
            dimensionsDirty = true;
        }
    }

    public void setMaxBytes(long maxBytes) {
        this.maxBytes = Math.max(4L * 1024 * 1024, maxBytes);
        evictIfNeeded();
    }

    public long usedBytes() {
        return usedBytes;
    }

    public long maxBytes() {
        return maxBytes;
    }

    /**
     * Starts a new use epoch (call once per rendered map frame and once per client tick). Entries
     * used during the current or previous epoch are pinned against eviction.
     */
    public void advanceEpoch() {
        epoch++;
    }

    /** Bytes held by entries that are pinned because they were used in the last two epochs. */
    public long pinnedBytes() {
        long pinned = 0;
        for (Slot slot : lru.values()) {
            if (isPinned(slot)) pinned += slot.bytes;
        }
        return pinned;
    }

    public int pendingLodTiles() {
        return pendingLodSources.size();
    }

    /**
     * Whether changes are waiting to reach the downsampled levels: chunks waiting for their tile to
     * load, tiles not saved yet, saved tiles waiting for their LOD rebuild, or a rebuild still
     * running.
     */
    public boolean hasPendingLodWork() {
        return !stashedOps.isEmpty()
                || !dirtyTiles.isEmpty()
                || !pendingLodSources.isEmpty()
                || !lodRebuilding.isEmpty();
    }

    /**
     * The level-0 tiles under LOD tile ({@code level}, {@code tx}, {@code tz}) of {@code dimension}
     * whose changes it does not show yet. Empty when it is up to date.
     */
    public List<TileKey> staleUnder(String dimension, int level, int tx, int tz) {
        List<TileKey> stale = new ArrayList<>();
        addStaleUnder(stashedOps.keySet(), dimension, level, tx, tz, stale);
        addStaleUnder(dirtyTiles, dimension, level, tx, tz, stale);
        addStaleUnder(pendingLodSources.keySet(), dimension, level, tx, tz, stale);
        addStaleUnder(lodRebuilding, dimension, level, tx, tz, stale);
        return stale;
    }

    private static void addStaleUnder(
            Collection<TileKey> keys,
            String dimension,
            int level,
            int tx,
            int tz,
            List<TileKey> out) {
        for (TileKey key : keys) {
            if (key.level == 0
                    && key.tx >> level == tx
                    && key.tz >> level == tz
                    && key.dimension.equals(dimension)
                    && !out.contains(key)) {
                out.add(key);
            }
        }
    }

    /**
     * Brings the downsampled levels up to date soon: saves up to {@code maxTiles} changed tiles and
     * rebuilds every queued LOD parent right away, instead of after the usual delay (used while the
     * map is zoomed out, where the levels are on screen).
     */
    public void rebuildLodsSoon(int maxTiles) {
        if (closed) return;
        saveDirtyAsync(maxTiles);
        rebuildLodsNow();
    }

    private boolean isPinned(Slot slot) {
        return epoch > 0 && slot.epoch >= epoch - 1;
    }

    private Slot touch(TileKey key) {
        Slot slot = lru.get(key);
        if (slot != null) slot.epoch = epoch;
        return slot;
    }

    /** Returns the level-0 tile if resident in RAM (touching LRU and pinning it), else null. */
    public MapTile getLoadedTile(String dimension, int tx, int tz) {
        Slot slot = touch(new TileKey(dimension, 0, tx, tz));
        return slot != null && slot.value instanceof MapTile tile ? tile : null;
    }

    /**
     * Returns the level-0 tile if resident without pinning it (for neighbor lookups and other
     * incidental reads that should not keep off-screen tiles in RAM).
     */
    public MapTile peekLoadedTile(String dimension, int tx, int tz) {
        Slot slot = resident.get(new TileKey(dimension, 0, tx, tz));
        return slot != null && slot.value instanceof MapTile tile ? tile : null;
    }

    /** Returns a downsampled LOD tile (level 1..MAX_LOD) if resident in RAM, else {@code null}. */
    public LodTile getLoadedLod(String dimension, int level, int tx, int tz) {
        Slot slot = touch(new TileKey(dimension, level, tx, tz));
        return slot != null && slot.value instanceof LodTile lod ? lod : null;
    }

    /** Returns {@code true} if the tile is confirmed not to exist on disk. */
    public boolean isKnownMissing(String dimension, int level, int tx, int tz) {
        return knownMissing.contains(new TileKey(dimension, level, tx, tz));
    }

    /** Returns {@code true} if an async disk load is currently in flight for this tile. */
    public boolean isLoading(String dimension, int level, int tx, int tz) {
        return loading.contains(new TileKey(dimension, level, tx, tz));
    }

    /**
     * Schedules an asynchronous disk load for a level-0 or LOD tile if not cached or in flight. It
     * is read after the tiles the map view asks for, and whatever the map shows.
     */
    public void requestTileAsync(String dimension, int level, int tx, int tz) {
        request(new TileKey(dimension, level, tx, tz), ReadRequest.BACKGROUND);
    }

    /**
     * Schedules an asynchronous disk load of a tile the map view shows ({@link #setViewport}): read
     * nearest the view's center first, and not at all once out of view.
     */
    public void requestViewTileAsync(String dimension, int level, int tx, int tz) {
        request(new TileKey(dimension, level, tx, tz), ReadRequest.VIEW);
    }

    private void request(TileKey key, int kind) {
        if (closed) return;
        if (lru.containsKey(key) || knownMissing.contains(key)) return;
        if (loading.contains(key)) {
            if (!raise(key, kind) && kind == ReadRequest.BACKGROUND) askedWhileRead.add(key);
            return;
        }
        loading.add(key);
        long gen = currentGen(key);
        synchronized (readLock) {
            ReadRequest request = new ReadRequest(key, gen, nextReadOrder++, kind);
            readQueue.add(request);
            queuedReads.put(key, request);
            readLock.notify();
        }
    }

    /**
     * Raises a queued read to {@code kind} when that is more pressing (a lower one), and keeps one
     * of the map view that is now asked for otherwise from being dropped with the view. Returns
     * whether the read was still queued.
     */
    private boolean raise(TileKey key, int kind) {
        synchronized (readLock) {
            ReadRequest queued = queuedReads.get(key);
            if (queued == null) return false;
            if (kind != ReadRequest.VIEW) queued.kept = true;
            if (kind < queued.kind) queued.kind = kind;
            return true;
        }
    }

    /**
     * Tells what the map shows ({@code null} when it is not shown): its tiles are read nearest its
     * center first, and those it asked for but no longer shows are dropped before they are read.
     */
    public void setViewport(@Nullable Viewport next) {
        viewport = next;
        if (next == null) return;
        synchronized (readLock) {
            Iterator<ReadRequest> it = readQueue.iterator();
            while (it.hasNext()) {
                ReadRequest request = it.next();
                if (request.kind != ReadRequest.VIEW
                        || request.kept
                        || next.distance(request.key) >= 0) {
                    continue;
                }
                it.remove();
                queuedReads.remove(request.key);
                loading.remove(request.key);
            }
        }
    }

    /** How many reads are waiting to begin. */
    public int queuedReads() {
        synchronized (readLock) {
            return readQueue.size();
        }
    }

    /** Reads tiles as they are asked for, best first, until the store closes. */
    private void readLoop() {
        while (true) {
            ReadRequest next;
            synchronized (readLock) {
                while ((next = takeBest()) == null) {
                    if (closed) return;
                    try {
                        readLock.wait();
                    } catch (InterruptedException exception) {
                        return;
                    }
                }
            }
            if (closed) return;
            Viewport view = viewport;
            if (next.kind == ReadRequest.VIEW
                    && !next.kept
                    && view != null
                    && view.distance(next.key) < 0) {
                // Scrolled out of view since it was asked for: not read at all.
                completedLoads.add(LoadedResult.skipped(next.key));
                continue;
            }
            try {
                loadOnReader(next.key, next.gen);
            } catch (Throwable error) {
                // Never leave the tile taken for loading, nor this thread gone.
                completedLoads.add(LoadedResult.skipped(next.key));
                warning.accept("Could not load map tile " + next.key + ": " + error);
            }
        }
    }

    /** Takes the most pressing queued read (see {@link #readQueue}), or {@code null}. */
    private @Nullable ReadRequest takeBest() {
        Viewport view = viewport;
        int best = -1;
        double bestRank = Double.POSITIVE_INFINITY;
        for (int i = 0; i < readQueue.size(); i++) {
            ReadRequest request = readQueue.get(i);
            double rank;
            if (request.kind == ReadRequest.STASHED) {
                rank = -1;
            } else if (request.kind == ReadRequest.VIEW && view != null) {
                double distance = view.distance(request.key);
                rank = distance < 0 ? Double.MAX_VALUE : distance;
            } else {
                rank = Double.MAX_VALUE;
            }
            if (best < 0
                    || rank < bestRank
                    || (rank == bestRank && request.order < readQueue.get(best).order)) {
                best = i;
                bestRank = rank;
            }
        }
        if (best < 0) return null;
        ReadRequest taken = readQueue.remove(best);
        queuedReads.remove(taken.key);
        return taken;
    }

    /**
     * The revision of a tile's content: it changes whenever the tile does (a chunk put, changed or
     * removed, a zoomed-out image redrawn, the palette), never when it is merely read again.
     */
    public long revision(TileKey key) {
        return sync(key).content;
    }

    /** The revision a level-0 tile's edge chunks last changed at (see {@link #revision}). */
    public long edgeRevision(String dimension, int tx, int tz) {
        return sync(new TileKey(dimension, 0, tx, tz)).edge;
    }

    /** A tile's revision, brought up to date with the changes made to it in RAM since. */
    private Revision sync(TileKey key) {
        Revision revision = revisions.get(key);
        if (revision == null) {
            // Unknown (or forgotten): it may hold anything, so it gets a revision of its own.
            revision = new Revision();
            revision.content = revision.edge = nextRevision++;
            revisions.put(key, revision);
        }
        if (key.level != 0) return revision;
        Slot slot = resident.get(key);
        if (slot != null && slot.value instanceof MapTile tile) syncTile(revision, tile);
        return revision;
    }

    private void syncTile(Revision revision, MapTile tile) {
        if (revision.seen != tile.id()) {
            // Read again: it holds what it held when it was last seen.
            watch(revision, tile);
        } else if (tile.version() != revision.seenVersion) {
            revision.content = nextRevision++;
            if (tile.edgeVersion() != revision.seenEdgeVersion) revision.edge = revision.content;
            watch(revision, tile);
        }
    }

    private static void watch(Revision revision, MapTile tile) {
        revision.seen = tile.id();
        revision.seenVersion = tile.version();
        revision.seenEdgeVersion = tile.edgeVersion();
    }

    /** Gives a tile a new revision, its content (and edge) changed as {@code tile} now holds it. */
    private void changed(TileKey key, @Nullable MapTile tile) {
        Revision revision = revisions.get(key);
        if (revision == null) {
            revision = new Revision();
            revisions.put(key, revision);
        }
        revision.content = revision.edge = nextRevision++;
        if (tile != null) watch(revision, tile);
    }

    private long currentGen(TileKey key) {
        return keyGenerations.getOrDefault(key, 0L);
    }

    private long bumpGen(TileKey key) {
        long gen = nextGeneration++;
        keyGenerations.put(key, gen);
        return gen;
    }

    /**
     * Records a chunk's surface data without blocking the caller. If the tile is already resident
     * or has no file on disk, updates in RAM immediately; if a saved file exists on disk, stashes
     * the chunk and loads the tile asynchronously so existing saved chunks are never overwritten.
     */
    public void putChunk(
            String dimension,
            int chunkX,
            int chunkZ,
            byte[] colors,
            int colorOff,
            short[] heights,
            int hOff,
            long stamp) {
        putChunk(
                dimension, chunkX, chunkZ, colors, colorOff, heights, hOff, null, null, 0, null,
                stamp);
    }

    /**
     * Like the overload above, also recording the chunk's block and column words and the layer
     * words under its columns.
     */
    public void putChunk(
            String dimension,
            int chunkX,
            int chunkZ,
            byte[] colors,
            int colorOff,
            short[] heights,
            int hOff,
            int @Nullable [] blocks,
            int @Nullable [] columns,
            int blockOff,
            int @Nullable [] layers,
            long stamp) {
        if (closed) return;
        registerDimension(dimension);
        int tx = MapTile.tileCoord(chunkX);
        int tz = MapTile.tileCoord(chunkZ);
        int localIdx = MapTile.localIndex(chunkX, chunkZ);
        TileKey key = new TileKey(dimension, 0, tx, tz);

        Slot existing = lru.get(key);
        if (existing != null && existing.value instanceof MapTile tile) {
            int beforeBytes = tile.estimatedBytes();
            if (tile.putChunk(
                    localIdx, colors, colorOff, heights, hOff, blocks, columns, blockOff, layers,
                    stamp, true)) {
                adjustBytes(existing, tile.estimatedBytes() - beforeBytes);
                dirtyTiles.add(key);
                evictIfNeeded();
            }
            return;
        }
        // Unless the tile is confirmed missing, it may exist on disk (or be mid-write): stash the
        // chunk and let the reader thread load or confirm it, so saved chunks are never lost and
        // this thread never touches the file system.
        if (!knownMissing.contains(key)
                || loading.contains(key)
                || inFlightWrites.containsKey(key)) {
            byte[] cCopy = new byte[SurfaceData.COLUMNS];
            short[] hCopy = new short[SurfaceData.COLUMNS];
            System.arraycopy(colors, colorOff, cCopy, 0, SurfaceData.COLUMNS);
            System.arraycopy(heights, hOff, hCopy, 0, SurfaceData.COLUMNS);
            stashOp(
                    key,
                    new PendingChunkOp(
                            localIdx,
                            cCopy,
                            hCopy,
                            copyWords(blocks, blockOff),
                            copyWords(columns, blockOff),
                            // Short layers are refused here as when the tile is loaded.
                            MapTile.chunkLayers(columns, blockOff, layers),
                            stamp,
                            false));
            return;
        }
        knownMissing.remove(key);
        bumpGen(key);
        MapTile tile = new MapTile(tx, tz);
        tile.putChunk(
                localIdx, colors, colorOff, heights, hOff, blocks, columns, blockOff, layers, stamp,
                true);
        putInLru(key, tile, tile.estimatedBytes());
        changed(key, tile);
        dirtyTiles.add(key);
        evictIfNeeded();
    }

    /**
     * Forgets a saved chunk the server no longer has, without blocking; a chunk that was never
     * saved stays unsaved.
     */
    public void removeChunk(String dimension, int chunkX, int chunkZ) {
        if (closed) return;
        int tx = MapTile.tileCoord(chunkX);
        int tz = MapTile.tileCoord(chunkZ);
        int localIdx = MapTile.localIndex(chunkX, chunkZ);
        TileKey key = new TileKey(dimension, 0, tx, tz);
        Slot existing = lru.get(key);
        if (existing != null && existing.value instanceof MapTile tile) {
            int beforeBytes = tile.estimatedBytes();
            if (tile.removeChunk(localIdx, true)) {
                adjustBytes(existing, tile.estimatedBytes() - beforeBytes);
                dirtyTiles.add(key);
            }
            return;
        }
        if (!knownMissing.contains(key)
                || loading.contains(key)
                || inFlightWrites.containsKey(key)) {
            stashOp(key, new PendingChunkOp(localIdx, null, null, null, null, null, 0, true));
        }
    }

    /**
     * Updates only the server stamp of a currently loaded chunk (for unchanged refresh replies).
     */
    public void updateStamp(String dimension, int chunkX, int chunkZ, long stamp) {
        if (closed || stamp == 0) return;
        int tx = MapTile.tileCoord(chunkX);
        int tz = MapTile.tileCoord(chunkZ);
        TileKey key = new TileKey(dimension, 0, tx, tz);
        Slot existing = lru.get(key);
        if (existing != null && existing.value instanceof MapTile tile) {
            if (tile.updateStamp(MapTile.localIndex(chunkX, chunkZ), stamp)) {
                dirtyTiles.add(key);
            }
        }
    }

    /**
     * Marks a resident tile dirty after in-place modification (e.g. single-column block update).
     */
    public void markResidentDirty(String dimension, MapTile tile, int previousBytes) {
        TileKey key = new TileKey(dimension, 0, tile.tileX, tile.tileZ);
        Slot slot = lru.get(key);
        if (slot != null && slot.value == tile) {
            adjustBytes(slot, tile.estimatedBytes() - previousBytes);
        }
        dirtyTiles.add(key);
        evictIfNeeded();
    }

    /**
     * Drains completed async loads and LOD updates onto the owner thread. Call once per client tick
     * or frame; costs virtually nothing when the queues are empty.
     */
    public int drainCompleted() {
        int processed = 0;
        LoadedResult result;
        while ((result = completedLoads.poll()) != null) {
            processed++;
            loading.remove(result.key);
            boolean askedAgain = askedWhileRead.remove(result.key);
            if (result.skipped) {
                // Chunks stashed on it since it was taken still need it read, and so does whoever
                // else asked for it since.
                if (stashedOps.containsKey(result.key)) {
                    request(result.key, ReadRequest.STASHED);
                } else if (askedAgain) {
                    request(result.key, ReadRequest.BACKGROUND);
                }
                continue;
            }
            // Ignore LOD reads superseded by a rebuild while they ran. Level-0 generations only
            // move while the tile is resident, when no read of it is in flight.
            if (result.generation < currentGen(result.key)) continue;
            if (result.missing) {
                if (result.key.level > 0 && result.lodEpoch != lodEpoch) {
                    if (askedAgain) request(result.key, ReadRequest.BACKGROUND);
                    continue;
                }
                List<PendingChunkOp> stashed = stashedOps.remove(result.key);
                if (stashed != null && result.key.level == 0) {
                    MapTile tile = new MapTile(result.key.tx, result.key.tz);
                    applyStashed(tile, stashed);
                    putInLru(result.key, tile, tile.estimatedBytes());
                    changed(result.key, tile);
                    dirtyTiles.add(result.key);
                } else {
                    knownMissing.add(result.key);
                }
            } else if (result.tile != null) {
                knownMissing.remove(result.key);
                List<PendingChunkOp> stashed = stashedOps.remove(result.key);
                if (stashed != null) {
                    applyStashed(result.tile, stashed);
                    dirtyTiles.add(result.key);
                }
                putInLru(result.key, result.tile, result.tile.estimatedBytes());
                // Chunks that arrived while it was on disk change it; reading it alone does not,
                // but what changes it from here on does, whenever its revision is next asked.
                Revision revision = revisions.get(result.key);
                if (stashed != null) changed(result.key, result.tile);
                else if (revision != null) watch(revision, result.tile);
            } else if (result.lod != null) {
                if (result.lodEpoch != lodEpoch) {
                    if (askedAgain) request(result.key, ReadRequest.BACKGROUND);
                    continue; // drawn with an older palette
                }
                knownMissing.remove(result.key);
                putInLru(result.key, result.lod, LOD_TILE_BYTES);
            }
        }
        while ((result = updatedLods.poll()) != null) {
            processed++;
            if (result.lodEpoch != lodEpoch) continue;
            knownMissing.remove(result.key);
            bumpGen(result.key);
            changed(result.key, null);
            Slot cur = lru.get(result.key);
            if (cur != null && cur.value instanceof LodTile existing && result.lod != null) {
                System.arraycopy(result.lod.argb, 0, existing.argb, 0, existing.argb.length);
                existing.version++;
            } else if (result.lod != null && usedBytes + LOD_TILE_BYTES <= maxBytes) {
                putInLru(result.key, result.lod, LOD_TILE_BYTES);
            }
        }
        if (processed > 0) evictIfNeeded();
        return processed;
    }

    private void stashOp(TileKey key, PendingChunkOp op) {
        stashedOps.computeIfAbsent(key, ignored -> new ArrayList<>()).add(op);
        knownMissing.remove(key);
        // Its chunks wait on it: read before anything else, and never dropped.
        request(key, ReadRequest.STASHED);
    }

    private static int @Nullable [] copyWords(int @Nullable [] words, int off) {
        return words == null ? null : Arrays.copyOfRange(words, off, off + SurfaceData.COLUMNS);
    }

    private static void applyStashed(MapTile tile, List<PendingChunkOp> ops) {
        for (PendingChunkOp op : ops) {
            if (op.remove) {
                tile.removeChunk(op.localIdx, true);
            } else {
                tile.putChunk(
                        op.localIdx,
                        op.colors,
                        0,
                        op.heights,
                        0,
                        op.blocks,
                        op.columns,
                        0,
                        op.layers,
                        op.stamp,
                        true);
            }
        }
    }

    /**
     * Submits dirty tiles (up to {@code maxTiles}) for asynchronous disk writing and LOD update.
     */
    public void saveDirtyAsync(int maxTiles) {
        if (closed) return;
        pruneCompletedFutures();
        retryFailedWrites(false);
        if (dimensionsDirty) {
            dimensionsDirty = false;
            List<String> dimsCopy = List.copyOf(dimensions);
            pendingWriteFutures.add(writer.submit(() -> writeDimensionIndex(dimsCopy)));
        }
        Iterator<TileKey> it = dirtyTiles.iterator();
        int count = 0;
        while (it.hasNext() && count < maxTiles) {
            TileKey key = it.next();
            it.remove();
            Slot entry = lru.get(key);
            if (entry != null && entry.value instanceof MapTile tile && tile.isDirtyDisk()) {
                submitTileWrite(key, tile);
                count++;
            }
        }
        if (!pendingLodSources.isEmpty()
                && System.nanoTime() - lodPendingSinceNanos >= LOD_REBUILD_DELAY_NANOS) {
            submitLodRebuild(LOD_BATCH_TILES);
        }
    }

    /** Rebuilds all queued LOD parents now (e.g. when the map screen opens). */
    public void rebuildLodsNow() {
        if (closed) return;
        while (!pendingLodSources.isEmpty()) submitLodRebuild(LOD_BATCH_TILES);
        releaseLodMarkers();
    }

    private void submitLodRebuild(int maxTiles) {
        LinkedHashMap<TileKey, MapTile.Snapshot> batch = new LinkedHashMap<>();
        Iterator<Map.Entry<TileKey, MapTile.Snapshot>> it = pendingLodSources.entrySet().iterator();
        while (it.hasNext() && batch.size() < maxTiles) {
            Map.Entry<TileKey, MapTile.Snapshot> entry = it.next();
            batch.put(entry.getKey(), entry.getValue());
            it.remove();
        }
        if (pendingLodSources.isEmpty()) {
            lodPendingSinceNanos = 0L;
        }
        if (!batch.isEmpty()) {
            lodRebuilding.addAll(batch.keySet());
            pendingWriteFutures.add(
                    writer.submit(
                            () -> {
                                try {
                                    rebuildLodsOnWriter(batch);
                                } finally {
                                    lodRebuilding.removeAll(batch.keySet());
                                }
                            }));
        }
        releaseLodMarkers();
    }

    /**
     * Requeues failed tile and dimension list writes a few seconds after they failed (all of them
     * when {@code now}), giving up on a tile after {@value #MAX_WRITE_ATTEMPTS} attempts.
     */
    private void retryFailedWrites(boolean now) {
        if (closed) return;
        long nowNanos = System.nanoTime();
        Long dimensionsFailedAt = dimensionsFailedAtNanos;
        if (dimensionsFailedAt != null
                && (now || nowNanos - dimensionsFailedAt >= WRITE_RETRY_DELAY_NANOS)) {
            dimensionsFailedAtNanos = null;
            dimensionsDirty = true;
        }
        FailedWrite failed;
        while ((failed = failedWrites.peek()) != null
                && (now || nowNanos - failed.failedAtNanos >= WRITE_RETRY_DELAY_NANOS)) {
            failedWrites.poll();
            TileKey key = failed.key;
            MapTile.Snapshot snap = failed.snap;
            // A newer save of the same tile holds everything this one did.
            if (inFlightWrites.get(key) != snap) continue;
            if (writeFailures.getOrDefault(key, 0) >= MAX_WRITE_ATTEMPTS) {
                warning.accept("Giving up saving map tile " + key.tx + "," + key.tz);
                writeFailures.remove(key);
                inFlightWrites.remove(key, snap);
                continue;
            }
            Slot slot = lru.get(key);
            if (slot != null && slot.value instanceof MapTile tile) {
                // The resident tile has every chunk of the failed snapshot: save it afresh.
                inFlightWrites.remove(key, snap);
                tile.markDirtyDisk();
                dirtyTiles.add(key);
            } else {
                pendingWriteFutures.add(writer.submit(() -> writeTileOnWriter(key, snap)));
            }
        }
    }

    /**
     * Synchronously flushes all pending dirty tiles and waits for all background writes to finish.
     */
    public void flush() {
        // Let in-flight loads land first so stashed chunks of not-yet-resident tiles are saved.
        long deadline = System.nanoTime() + 5_000_000_000L;
        drainCompleted();
        while (!loading.isEmpty() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(1);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                break;
            }
            drainCompleted();
        }
        retryFailedWrites(true);
        saveDirtyAsync(Integer.MAX_VALUE);
        rebuildLodsNow();
        List<Future<?>> toWait = new ArrayList<>(pendingWriteFutures);
        pendingWriteFutures.clear();
        for (Future<?> f : toWait) {
            try {
                f.get();
            } catch (Exception exception) {
                warning.accept("Map tile save interrupted: " + exception.getMessage());
            }
        }
        drainCompleted();
    }

    /**
     * Snapshots any remaining dirty tiles (and flushes stashed operations on not-yet-loaded tiles)
     * for background writing and shuts down I/O executors without blocking the calling (render)
     * thread.
     */
    public CompletableFuture<Void> closeAsync() {
        if (closed) return CompletableFuture.completedFuture(null);
        drainCompleted();
        if (dimensionsFailedAtNanos != null) dimensionsDirty = true;
        saveDirtyAsync(Integer.MAX_VALUE);
        Map<TileKey, List<PendingChunkOp>> remainingStashed =
                stashedOps.isEmpty() ? Map.of() : new LinkedHashMap<>(stashedOps);
        stashedOps.clear();
        rebuildLodsNow();
        closed = true;
        synchronized (readLock) {
            readQueue.clear();
            queuedReads.clear();
            readLock.notifyAll();
        }
        lru.clear();
        resident.clear();
        usedBytes = 0;
        pendingWriteFutures.clear();
        CompletableFuture<Void> done = new CompletableFuture<>();
        writer.submit(
                () -> {
                    try {
                        if (!remainingStashed.isEmpty()) {
                            flushStashedOnWriter(remainingStashed);
                        }
                        retryFailedWritesOnWriter();
                    } finally {
                        done.complete(null);
                        writer.shutdown();
                    }
                });
        return done;
    }

    private void flushStashedOnWriter(Map<TileKey, List<PendingChunkOp>> remainingStashed) {
        LinkedHashMap<TileKey, MapTile.Snapshot> lodBatch = new LinkedHashMap<>();
        Set<String> held = new HashSet<>();
        for (Map.Entry<TileKey, List<PendingChunkOp>> entry : remainingStashed.entrySet()) {
            TileKey key = entry.getKey();
            if (key.level != 0) continue;
            if (held.add(key.dimension)) holdLodMarkerOnWriter(key.dimension);
            // One bad tile must not cost the stashed chunks of the others.
            try {
                MapTile.Snapshot snap = flushStashedTileOnWriter(key, entry.getValue());
                if (snap != null) lodBatch.put(key, snap);
            } catch (IOException | RuntimeException exception) {
                warning.accept(
                        "Could not save stashed map tile "
                                + key.tx
                                + ","
                                + key.tz
                                + ": "
                                + exception.getMessage());
            }
        }
        if (!lodBatch.isEmpty()) {
            try {
                rebuildLodsOnWriter(lodBatch);
            } catch (RuntimeException exception) {
                warning.accept("Could not update map LODs: " + exception.getMessage());
                return;
            }
        }
        held.forEach(this::releaseLodMarkerOnWriter);
    }

    /**
     * Merges stashed chunks into a tile's saved state and writes it; returns it if LODs changed.
     */
    private MapTile.@Nullable Snapshot flushStashedTileOnWriter(
            TileKey key, List<PendingChunkOp> ops) throws IOException {
        Path path = tilePath(key.dimension, key.tx, key.tz);
        MapTile tile = null;
        MapTile.Snapshot pending = inFlightWrites.get(key);
        if (pending != null) {
            tile = MapTile.fromSnapshot(pending);
        } else if (!unwritableTiles.contains(key) && Files.exists(path)) {
            try {
                tile = MapTile.readFile(path, key.tx, key.tz, blocks, biomes);
            } catch (IOException | RuntimeException exception) {
                setAsideUnreadable(key, path, exception);
            }
        }
        if (unwritableTiles.contains(key)) return null;
        if (tile == null) tile = new MapTile(key.tx, key.tz);
        applyStashed(tile, ops);
        MapTile.Snapshot snap = tile.snapshot();
        MapTile.writeFile(path, snap, blocks, biomes);
        // Supersedes a failed write of the same tile, which must not be retried over it.
        if (pending != null) inFlightWrites.remove(key, pending);
        return tile.isDirtyLod() ? snap : null;
    }

    @Override
    public void close() {
        closeAsync().join();
    }

    private void submitTileWrite(TileKey key, MapTile tile) {
        boolean updateLod = tile.isDirtyLod();
        MapTile.Snapshot snap = tile.snapshot();
        tile.clearDirtyDisk();
        tile.clearDirtyLod();
        knownMissing.remove(key);
        bumpGen(key);
        inFlightWrites.put(key, snap);
        if (updateLod) {
            if (pendingLodSources.isEmpty()) lodPendingSinceNanos = System.nanoTime();
            pendingLodSources.put(key, snap);
            if (lodMarkersHeld.add(key.dimension)) {
                writer.submit(() -> holdLodMarkerOnWriter(key.dimension));
            }
        }
        pendingWriteFutures.add(writer.submit(() -> writeTileOnWriter(key, snap)));
    }

    /**
     * Writes a tile snapshot. On failure the snapshot stays in {@code inFlightWrites} (so reloads
     * still see it) and is queued for a later retry by the owner.
     */
    private void writeTileOnWriter(TileKey key, MapTile.Snapshot snap) {
        if (unwritableTiles.contains(key)) {
            // Its unreadable original could not be backed up, so it is left untouched.
            inFlightWrites.remove(key, snap);
            return;
        }
        try {
            MapTile.writeFile(tilePath(key.dimension, key.tx, key.tz), snap, blocks, biomes);
            writeFailures.remove(key);
            inFlightWrites.remove(key, snap);
        } catch (IOException | RuntimeException exception) {
            int failures = writeFailures.merge(key, 1, Integer::sum);
            warning.accept(
                    "Could not save map tile "
                            + key.tx
                            + ","
                            + key.tz
                            + " (attempt "
                            + failures
                            + "): "
                            + exception.getMessage());
            failedWrites.add(new FailedWrite(key, snap, System.nanoTime()));
        }
    }

    /** Gives every write that is still failing one last attempt while the store closes. */
    private void retryFailedWritesOnWriter() {
        FailedWrite failed;
        while ((failed = failedWrites.poll()) != null) {
            TileKey key = failed.key;
            if (inFlightWrites.get(key) != failed.snap) continue;
            try {
                MapTile.writeFile(
                        tilePath(key.dimension, key.tx, key.tz), failed.snap, blocks, biomes);
            } catch (IOException | RuntimeException exception) {
                warning.accept(
                        "Could not save map tile "
                                + key.tx
                                + ","
                                + key.tz
                                + ": "
                                + exception.getMessage());
            }
            inFlightWrites.remove(key, failed.snap);
        }
    }

    /**
     * Rebuilds the LOD pyramid above a batch of saved level-0 tiles: every affected parent is drawn
     * once from its four children, the changed ones as they are now, and is written once per level.
     */
    private void rebuildLodsOnWriter(Map<TileKey, MapTile.Snapshot> batch) {
        int signature = lodSignature;
        int epoch = lodEpoch;
        Map<TileKey, int[]> current = new LinkedHashMap<>();
        for (Map.Entry<TileKey, MapTile.Snapshot> entry : batch.entrySet()) {
            int[] argb = new int[MapTile.TILE_PIXELS * MapTile.TILE_PIXELS];
            try {
                MapTile.rasterizeSnapshotArgb(entry.getValue(), argb);
            } catch (RuntimeException exception) {
                invalidateLodsOnWriter(entry.getKey().dimension);
                warning.accept("Could not draw map LOD source: " + exception.getMessage());
                continue;
            }
            current.put(entry.getKey(), argb);
        }
        for (int level = 1; level <= MAX_LOD && !current.isEmpty(); level++) {
            Map<TileKey, int[]> children = current;
            Map<TileKey, int[]> parents = new LinkedHashMap<>();
            for (Map.Entry<TileKey, int[]> child : children.entrySet()) {
                TileKey childKey = child.getKey();
                TileKey parentKey =
                        new TileKey(childKey.dimension, level, childKey.tx >> 1, childKey.tz >> 1);
                int[] parentArgb =
                        parents.computeIfAbsent(
                                parentKey,
                                parent -> drawLodForRebuild(parent, signature, children));
                SurfaceData.downsample2x2(
                        child.getValue(),
                        MapTile.TILE_PIXELS,
                        parentArgb,
                        (childKey.tx & 1) * (MapTile.TILE_PIXELS >>> 1),
                        (childKey.tz & 1) * (MapTile.TILE_PIXELS >>> 1),
                        MapTile.TILE_PIXELS);
            }
            Map<TileKey, int[]> written = new LinkedHashMap<>();
            for (Map.Entry<TileKey, int[]> parent : parents.entrySet()) {
                TileKey key = parent.getKey();
                int[] argb = parent.getValue();
                inFlightLodWrites.put(key, argb);
                try {
                    MapTile.writeLodFile(
                            lodPath(key.dimension, key.level, key.tx, key.tz),
                            key.level,
                            key.tx,
                            key.tz,
                            argb,
                            signature);
                    written.put(key, argb);
                    // The writer never mutates argb again, so the owner can take it as is.
                    updatedLods.add(
                            new LoadedResult(
                                    key,
                                    0L,
                                    null,
                                    new LodTile(key.level, key.tx, key.tz, argb),
                                    false,
                                    epoch));
                } catch (IOException | RuntimeException exception) {
                    invalidateLodsOnWriter(key.dimension);
                    warning.accept(
                            "Could not save LOD"
                                    + key.level
                                    + " map tile: "
                                    + exception.getMessage());
                } finally {
                    inFlightLodWrites.remove(key, argb);
                }
            }
            current = written;
        }
    }

    /**
     * A parent to draw changed children into, with its unchanged quadrants drawn anew from the
     * children saved under it (blank where there are none, or none drawn yet in a full rebuild).
     *
     * <p>Never from the parent's own saved image: its colors are a JPEG, and decoding it only to
     * encode it again with one quadrant changed lost a little more of the other three every time.
     * Thin lines over empty ground (glass over the void) drifted into rainbow colors after a few
     * dozen saves nearby. Drawn from the level under it, an image is at most one JPEG per level
     * away from the tiles themselves, however often it is redrawn.
     */
    private int[] drawLodForRebuild(
            TileKey key, int signature, Map<TileKey, int[]> changedChildren) {
        int[] argb = new int[MapTile.TILE_PIXELS * MapTile.TILE_PIXELS];
        int half = MapTile.TILE_PIXELS >>> 1;
        for (int dz = 0; dz < 2; dz++) {
            for (int dx = 0; dx < 2; dx++) {
                TileKey child =
                        new TileKey(
                                key.dimension,
                                key.level - 1,
                                (key.tx << 1) + dx,
                                (key.tz << 1) + dz);
                if (changedChildren.containsKey(child)) continue; // the caller draws these
                int[] childArgb = savedArgbForRebuild(child, signature);
                if (childArgb != null) {
                    SurfaceData.downsample2x2(
                            childArgb,
                            MapTile.TILE_PIXELS,
                            argb,
                            dx * half,
                            dz * half,
                            MapTile.TILE_PIXELS);
                }
            }
        }
        return argb;
    }

    /** A saved tile or LOD tile drawn at full size, or {@code null} if none can be read. */
    private int @Nullable [] savedArgbForRebuild(TileKey key, int signature) {
        try {
            if (key.level == 0) {
                MapTile.Snapshot snap = inFlightWrites.get(key);
                if (snap == null) {
                    Path path = tilePath(key.dimension, key.tx, key.tz);
                    if (!Files.exists(path)) return null;
                    snap = MapTile.readFile(path, key.tx, key.tz, blocks, biomes).snapshot();
                }
                int[] argb = new int[MapTile.TILE_PIXELS * MapTile.TILE_PIXELS];
                MapTile.rasterizeSnapshotArgb(snap, argb);
                return argb;
            }
            int[] pending = inFlightLodWrites.get(key);
            if (pending != null) return pending;
            Path path = lodPath(key.dimension, key.level, key.tx, key.tz);
            if (!Files.exists(path)) return null;
            return MapTile.readLodFile(path, key.level, key.tx, key.tz, signature);
        } catch (IOException | RuntimeException exception) {
            return null;
        }
    }

    /** Loads one tile off-thread and always posts a result, so the key never stays loading. */
    private void loadOnReader(TileKey key, long gen) {
        LoadedResult result;
        try {
            result = key.level == 0 ? loadTileOnReader(key, gen) : loadLodOnReader(key, gen);
        } catch (RuntimeException | Error failure) {
            // Errors too (no memory to inflate it, a codec that does not load): a read that only
            // gave the tile back would be asked for, and fail, again every frame.
            warning.accept("Could not load map tile " + key + ": " + failure);
            // Shown as empty, but whatever is on disk is left alone this session.
            if (key.level == 0) unwritableTiles.add(key);
            result = new LoadedResult(key, gen, null, null, true, lodEpoch);
        }
        completedLoads.add(result);
    }

    private LoadedResult loadTileOnReader(TileKey key, long gen) {
        MapTile.Snapshot pending = inFlightWrites.get(key);
        if (pending != null) {
            return new LoadedResult(key, gen, MapTile.fromSnapshot(pending), null, false);
        }
        Path path = tilePath(key.dimension, key.tx, key.tz);
        if (!Files.exists(path)) return new LoadedResult(key, gen, null, null, true);
        try {
            return new LoadedResult(
                    key, gen, MapTile.readFile(path, key.tx, key.tz, blocks, biomes), null, false);
        } catch (IOException | RuntimeException exception) {
            setAsideUnreadable(key, path, exception);
            return new LoadedResult(key, gen, null, null, true);
        }
    }

    /**
     * Handles a tile file that exists but cannot be read (corrupt, torn, from a newer version, or
     * locked): it is backed up so it can then be replaced like a missing tile, or, when even that
     * fails, protected from being overwritten for the rest of the session.
     */
    private void setAsideUnreadable(TileKey key, Path path, Exception cause) {
        boolean firstReport = reportedUnreadable.add(key);
        try {
            BrokenFileBackup.copy(path);
            if (firstReport) {
                warning.accept(
                        "Could not read map tile "
                                + path
                                + " ("
                                + cause.getMessage()
                                + "); kept a .broken copy and started it over");
            }
        } catch (IOException | RuntimeException backupFailure) {
            unwritableTiles.add(key);
            if (firstReport) {
                warning.accept(
                        "Could not read or back up map tile "
                                + path
                                + " ("
                                + cause.getMessage()
                                + "); it will not be saved this session");
            }
        }
    }

    private LoadedResult loadLodOnReader(TileKey key, long gen) {
        int epoch = lodEpoch;
        int[] pending = inFlightLodWrites.get(key);
        if (pending != null) {
            return new LoadedResult(
                    key,
                    gen,
                    null,
                    new LodTile(key.level, key.tx, key.tz, pending.clone()),
                    false,
                    epoch);
        }
        Path path = lodPath(key.dimension, key.level, key.tx, key.tz);
        if (!Files.exists(path)) return new LoadedResult(key, gen, null, null, true, epoch);
        try {
            int[] argb = MapTile.readLodFile(path, key.level, key.tx, key.tz, lodSignature);
            return new LoadedResult(
                    key, gen, null, new LodTile(key.level, key.tx, key.tz, argb), false, epoch);
        } catch (MapTile.StaleLodException stale) {
            // Being redrawn with the current palette; the rebuild publishes it when done.
            return new LoadedResult(key, gen, null, null, true, epoch);
        } catch (IOException | RuntimeException exception) {
            // Derived data: shown as missing until a child change redraws it.
            warning.accept(
                    "Could not read LOD map tile "
                            + path.getFileName()
                            + ": "
                            + exception.getMessage());
            return new LoadedResult(key, gen, null, null, true, epoch);
        }
    }

    private void putInLru(TileKey key, Object value, int bytes) {
        Slot slot = new Slot(value, bytes, epoch);
        Slot prev = lru.put(key, slot);
        resident.put(key, slot);
        if (prev != null) usedBytes -= prev.bytes;
        usedBytes += bytes;
    }

    private void adjustBytes(Slot slot, int delta) {
        if (delta == 0) return;
        slot.bytes += delta;
        usedBytes += delta;
    }

    private void evictIfNeeded() {
        if (usedBytes <= maxBytes) return;
        Iterator<Map.Entry<TileKey, Slot>> it = lru.entrySet().iterator();
        while (usedBytes > maxBytes && it.hasNext()) {
            Map.Entry<TileKey, Slot> entry = it.next();
            Slot slot = entry.getValue();
            // Never evict what the current or previous frame drew (or is about to draw).
            if (isPinned(slot)) continue;
            TileKey key = entry.getKey();
            if (slot.value instanceof MapTile tile) {
                // Its changes count before it goes: read again, it is taken as unchanged.
                Revision revision = revisions.get(key);
                if (revision != null) syncTile(revision, tile);
                if (tile.isDirtyDisk()) {
                    dirtyTiles.remove(key);
                    submitTileWrite(key, tile);
                }
            }
            it.remove();
            resident.remove(key);
            usedBytes -= slot.bytes;
        }
    }

    private void pruneCompletedFutures() {
        pendingWriteFutures.removeIf(Future::isDone);
    }

    private void loadDimensionIndex() {
        Path index = worldDir.resolve("dimensions.txt");
        if (!Files.isRegularFile(index)) return;
        try {
            for (String line : Files.readAllLines(index, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) dimensions.add(trimmed);
            }
        } catch (IOException exception) {
            warning.accept("Could not read the map's dimension list: " + exception.getMessage());
        }
    }

    private void writeDimensionIndex(List<String> dims) {
        Path index = worldDir.resolve("dimensions.txt");
        try {
            StringBuilder text = new StringBuilder();
            for (String dim : dims) text.append(dim).append(System.lineSeparator());
            byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
            AtomicFiles.write(index, "dims-", ".txt.tmp", out -> out.write(bytes));
            dimensionsFailureReported = false;
        } catch (IOException exception) {
            // Reported once: a disk that stays full would otherwise warn every few seconds.
            if (!dimensionsFailureReported) {
                dimensionsFailureReported = true;
                warning.accept(
                        "Could not save the map's dimension list: " + exception.getMessage());
            }
            dimensionsFailedAtNanos = System.nanoTime();
        }
    }

    /** Deletes temp files that interrupted writes (e.g. a crash) left behind. */
    private void deleteStaleTempFiles() {
        if (!Files.isDirectory(worldDir)) return;
        long cutoff = System.currentTimeMillis() - STALE_TEMP_MILLIS;
        deleteTempFilesIn(worldDir, "dims-*.txt.tmp", cutoff);
        try (DirectoryStream<Path> folders =
                Files.newDirectoryStream(worldDir, Files::isDirectory)) {
            for (Path folder : folders) {
                deleteTempFilesIn(folder, "tile-*.umap.tmp", cutoff);
                for (int level = 1; level <= MAX_LOD; level++) {
                    deleteTempFilesIn(folder.resolve("lod" + level), "lod-*.ulod.tmp", cutoff);
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private static void deleteTempFilesIn(Path folder, String glob, long cutoffMillis) {
        if (!Files.isDirectory(folder)) return;
        try (DirectoryStream<Path> temps = Files.newDirectoryStream(folder, glob)) {
            for (Path tmp : temps) {
                try {
                    if (Files.getLastModifiedTime(tmp).toMillis() < cutoffMillis) {
                        Files.deleteIfExists(tmp);
                    }
                } catch (IOException ignored) {
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }
}
