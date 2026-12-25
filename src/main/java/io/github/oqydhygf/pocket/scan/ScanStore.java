package io.github.oqydhygf.pocket.scan;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/** Coalesces saves per world and retains failed snapshots until an acknowledged commit. */
public final class ScanStore implements AutoCloseable {
    /** Per-world library capacity shared by scan creation and the file format. */
    public static final int MAX_SAVED_SCANS = 1024;

    public static final long ENTRY_HEADROOM = 10_000;
    public static final long BYTE_HEADROOM = 2L * 1024 * 1024;

    /**
     * Estimated file usage at which scans stop growing. The headroom below the file format's hard
     * limits absorbs one tick of growth, so a world's library always remains saveable.
     */
    public static final long STORAGE_ENTRY_LIMIT = ScanFile.MAX_ENTRIES - ENTRY_HEADROOM;

    public static final long STORAGE_BYTE_LIMIT = ScanFile.MAX_DECODED_BYTES - BYTE_HEADROOM;

    public enum SaveStatus {
        QUEUED,
        WRITING,
        FAILED,
        COMMITTED,
        SUPERSEDED
    }

    public static final class SaveHandle {
        private volatile SaveStatus status = SaveStatus.QUEUED;
        private volatile String failure;

        private SaveHandle() {}

        public SaveStatus status() {
            return status;
        }

        public String failure() {
            return failure;
        }
    }

    /** An area scan's unchecked chunks wait for their chunks to load, even across sessions. */
    public record PendingArea(
            String scanId,
            List<String> blocks,
            int minX,
            int minY,
            int minZ,
            int maxX,
            int maxY,
            int maxZ,
            Set<Long> checkedChunks,
            Set<String> immovableOnly) {
        public PendingArea {
            blocks = List.copyOf(blocks);
            immovableOnly = Set.copyOf(immovableOnly);
            if (!blocks.containsAll(immovableOnly))
                throw new IllegalArgumentException("Unknown filtered block");
            // A frozen generation is already immutable; anything else is copied.
            if (!(checkedChunks instanceof SnapshotChunks chunks && chunks.frozen()))
                checkedChunks = Set.copyOf(checkedChunks);
            if (minX > maxX || minY > maxY || minZ > maxZ) {
                throw new IllegalArgumentException("Reversed saved area");
            }
        }
    }

    /**
     * Metadata for one search. All section, query, color and pending maps use its scan ID. Its area
     * is outlined in game while {@code areaVisible} and on the 2D map while {@code mapVisible}; a
     * null {@code areaColor} follows the scan area color setting. {@code stopped} marks a scan of
     * loaded chunks that the storage limit ended before it checked them all; unlike an area, it
     * does not resume.
     */
    public record ScanInfo(
            String dimension,
            String query,
            long createdAt,
            int minX,
            int minY,
            int minZ,
            int maxX,
            int maxY,
            int maxZ,
            boolean areaVisible,
            @Nullable Integer areaColor,
            boolean mapVisible,
            boolean stopped) {
        public ScanInfo {
            Objects.requireNonNull(dimension);
            Objects.requireNonNull(query);
            if (minX > maxX || minY > maxY || minZ > maxZ)
                throw new IllegalArgumentException("Reversed scan bounds");
        }

        /** A scan that was not stopped. */
        public ScanInfo(
                String dimension,
                String query,
                long createdAt,
                int minX,
                int minY,
                int minZ,
                int maxX,
                int maxY,
                int maxZ,
                boolean areaVisible,
                @Nullable Integer areaColor,
                boolean mapVisible) {
            this(
                    dimension,
                    query,
                    createdAt,
                    minX,
                    minY,
                    minZ,
                    maxX,
                    maxY,
                    maxZ,
                    areaVisible,
                    areaColor,
                    mapVisible,
                    false);
        }

        /** A scan whose area follows the scan area color setting and is shown on the map. */
        public ScanInfo(
                String dimension,
                String query,
                long createdAt,
                int minX,
                int minY,
                int minZ,
                int maxX,
                int maxY,
                int maxZ,
                boolean areaVisible) {
            this(
                    dimension,
                    query,
                    createdAt,
                    minX,
                    minY,
                    minZ,
                    maxX,
                    maxY,
                    maxZ,
                    areaVisible,
                    null,
                    true);
        }

        public ScanInfo withAreaVisible(boolean visible) {
            return new ScanInfo(
                    dimension,
                    query,
                    createdAt,
                    minX,
                    minY,
                    minZ,
                    maxX,
                    maxY,
                    maxZ,
                    visible,
                    areaColor,
                    mapVisible,
                    stopped);
        }

        public ScanInfo withAreaColor(@Nullable Integer color) {
            return new ScanInfo(
                    dimension,
                    query,
                    createdAt,
                    minX,
                    minY,
                    minZ,
                    maxX,
                    maxY,
                    maxZ,
                    areaVisible,
                    color,
                    mapVisible,
                    stopped);
        }

        public ScanInfo withStopped() {
            return new ScanInfo(
                    dimension,
                    query,
                    createdAt,
                    minX,
                    minY,
                    minZ,
                    maxX,
                    maxY,
                    maxZ,
                    areaVisible,
                    areaColor,
                    mapVisible,
                    true);
        }

        public ScanInfo withMapVisible(boolean visible) {
            return new ScanInfo(
                    dimension,
                    query,
                    createdAt,
                    minX,
                    minY,
                    minZ,
                    maxX,
                    maxY,
                    maxZ,
                    areaVisible,
                    areaColor,
                    visible,
                    stopped);
        }
    }

    public record State(
            Map<String, Map<Long, BitSet>> marks,
            Map<String, Map<Long, Map<String, BitSet>>> types,
            Map<String, Set<String>> queried,
            List<PendingArea> pending,
            Map<String, Map<String, Integer>> colors,
            Map<String, Map<Long, BitSet>> immovableMarks,
            Map<String, ScanInfo> scans) {
        public static State empty() {
            return new State(
                    new HashMap<>(),
                    new HashMap<>(),
                    new HashMap<>(),
                    new ArrayList<>(),
                    new HashMap<>(),
                    new HashMap<>(),
                    new HashMap<>());
        }

        /** Call only on the owner thread of a mutable state. */
        public State detached() {
            Map<String, Map<Long, BitSet>> marksCopy = new TreeMap<>();
            marks.forEach(
                    (dimension, sections) -> {
                        Map<Long, BitSet> copy = new TreeMap<>();
                        sections.forEach(
                                (section, bits) -> {
                                    if (!bits.isEmpty()) copy.put(section, (BitSet) bits.clone());
                                });
                        if (!copy.isEmpty()) marksCopy.put(dimension, copy);
                    });
            Map<String, Map<Long, Map<String, BitSet>>> typesCopy = new HashMap<>();
            types.forEach(
                    (dimension, sections) ->
                            sections.forEach(
                                    (section, groups) -> {
                                        Map<String, BitSet> copy = new TreeMap<>();
                                        groups.forEach(
                                                (block, bits) -> {
                                                    if (!bits.isEmpty())
                                                        copy.put(block, (BitSet) bits.clone());
                                                });
                                        if (!copy.isEmpty()) {
                                            typesCopy
                                                    .computeIfAbsent(
                                                            dimension, ignored -> new HashMap<>())
                                                    .put(section, copy);
                                        }
                                    }));
            Map<String, Set<String>> queriesCopy = new TreeMap<>();
            queried.forEach((dimension, ids) -> queriesCopy.put(dimension, new HashSet<>(ids)));
            Map<String, Map<String, Integer>> colorsCopy = new HashMap<>();
            colors.forEach((dimension, values) -> colorsCopy.put(dimension, new HashMap<>(values)));
            Map<String, Map<Long, BitSet>> restrictions = new HashMap<>();
            immovableMarks.forEach(
                    (dimension, sections) ->
                            sections.forEach(
                                    (key, bits) -> {
                                        if (!bits.isEmpty())
                                            restrictions
                                                    .computeIfAbsent(
                                                            dimension, ignored -> new HashMap<>())
                                                    .put(key, (BitSet) bits.clone());
                                    }));
            return new State(
                    marksCopy,
                    typesCopy,
                    queriesCopy,
                    List.copyOf(pending),
                    colorsCopy,
                    restrictions,
                    new HashMap<>(scans));
        }
    }

    /** {@code state} is built when the request is written or read, on that thread. */
    private record Request(String world, Supplier<State> state, SaveHandle handle) {}

    private final ScanFile files;
    private final Consumer<String> warning;
    private final ExecutorService writer;
    private final ExecutorService reader = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, Request> latest = new HashMap<>();
    private final Map<String, Request> pending = new LinkedHashMap<>();
    private final Map<String, String> reportedFailures = new HashMap<>();
    private Future<?> drain;
    private boolean running;
    private boolean closed;

    public ScanStore(Path directory, Consumer<String> warning) {
        this(
                directory,
                warning,
                Executors.newSingleThreadExecutor(
                        Thread.ofPlatform().daemon().name("pocket-scan-save").factory()));
    }

    // A controllable executor makes queue ordering and slow-writer tests deterministic.
    ScanStore(Path directory, Consumer<String> warning, ExecutorService writer) {
        files = new ScanFile(directory, warning);
        this.warning = warning;
        this.writer = writer;
        // On the writer, so it is done before the first save and cannot meet one of this store's.
        writer.submit(files::deleteStaleTemporaries);
    }

    public State loadState(String world) {
        Request request;
        synchronized (this) {
            request = latest.get(world);
        }
        // Reconnects see the latest accepted snapshot, including after an I/O failure.
        return request == null ? files.read(world) : request.state().get().detached();
    }

    public CompletableFuture<State> loadStateAsync(String world) {
        return CompletableFuture.supplyAsync(() -> loadState(world), reader);
    }

    /** Saves a copy of {@code data}, which the caller may go on changing. */
    public SaveHandle save(String world, State data) {
        State copy = data.detached();
        return save(world, () -> copy);
    }

    /** Saves a generation captured while scans keep running. */
    public SaveHandle save(String world, ScanSnapshot snapshot) {
        return save(world, snapshot::state);
    }

    private synchronized SaveHandle save(String world, Supplier<State> snapshot) {
        if (closed) throw new IllegalStateException("Scan store is closed");
        SaveHandle handle = new SaveHandle();
        Request request = new Request(world, snapshot, handle);
        Request previous = latest.put(world, request);
        if (previous != null && previous.handle().status != SaveStatus.WRITING) {
            previous.handle().status = SaveStatus.SUPERSEDED;
        }
        pending.put(world, request);
        schedule();
        return handle;
    }

    public synchronized void retryFailed() {
        latest.values().stream()
                .filter(request -> request.handle().status == SaveStatus.FAILED)
                .forEach(
                        request -> {
                            request.handle().status = SaveStatus.QUEUED;
                            pending.put(request.world(), request);
                        });
        schedule();
    }

    public synchronized int pendingWorlds() {
        return latest.size();
    }

    private void schedule() {
        if (running || pending.isEmpty()) return;
        running = true;
        drain = writer.submit(this::writePending);
    }

    private void writePending() {
        while (true) {
            Request request;
            synchronized (this) {
                if (pending.isEmpty()) {
                    running = false;
                    return;
                }
                var iterator = pending.values().iterator();
                request = iterator.next();
                iterator.remove();
                request.handle().status = SaveStatus.WRITING;
            }
            try {
                if (!files.writable(request.world())) {
                    throw new IOException("Saving disabled to preserve an unbacked-up scan file");
                }
                files.write(request.world(), request.state().get());
                synchronized (this) {
                    request.handle().failure = null;
                    request.handle().status = SaveStatus.COMMITTED;
                    latest.remove(request.world(), request);
                    reportedFailures.remove(request.world());
                }
            } catch (IOException | RuntimeException exception) {
                synchronized (this) {
                    String message =
                            Objects.toString(
                                    exception.getMessage(), exception.getClass().getSimpleName());
                    request.handle().failure = message;
                    request.handle().status = SaveStatus.FAILED;
                    if (!message.equals(reportedFailures.put(request.world(), message))) {
                        warning.accept(
                                "Could not save block scans; snapshot retained for retry: "
                                        + message);
                    }
                }
            }
        }
    }

    /** Retries failed snapshots once and waits for current writes without hiding failures. */
    public boolean flush() {
        retryFailed();
        Future<?> current;
        synchronized (this) {
            current = drain;
        }
        if (current != null) {
            try {
                current.get();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return false;
            } catch (ExecutionException exception) {
                warning.accept("Could not finish saving block scans: " + exception.getCause());
                return false;
            }
        }
        synchronized (this) {
            return latest.isEmpty();
        }
    }

    @Override
    public void close() {
        flush();
        synchronized (this) {
            closed = true;
        }
        writer.shutdown();
        reader.close();
    }
}
