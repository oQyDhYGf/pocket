package io.github.oqydhygf.pocket.client.waypoint;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.text.UiText;
import io.github.oqydhygf.pocket.waypoint.SharedWaypoint;
import io.github.oqydhygf.pocket.waypoint.WaypointJson;
import io.github.oqydhygf.pocket.waypoint.WaypointPayloads;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;

/**
 * Waypoints of the world (singleplayer save or server) the client is in, one small JSON file per
 * world under {@code config/pocket/waypoints}. Personal waypoints stay local in that file, while
 * server-shared waypoints live in memory only and are cleared on disconnect or world switch. Local
 * visibility overrides for shared waypoints are persisted in the same file by shared waypoint ID.
 * Client thread only, apart from the file work.
 */
public final class WaypointStore {
    private final Path root;
    private final ExecutorService saver =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("pocket-waypoint-save").factory());
    private final List<Waypoint> waypoints = new ArrayList<>();
    private final Map<String, SharedWaypoint> sharedWaypoints = new LinkedHashMap<>();
    private final Set<String> sharedHidden = new LinkedHashSet<>();
    private final Map<String, Boolean> pendingSharedVisibility = new LinkedHashMap<>();
    private WaypointPayloads.Access sharedAccess = WaypointPayloads.Access.NONE;
    private boolean hasSharedSnapshot;
    private long sharedRevision;
    private String worldKey;
    private Object lastLevel;
    private int revision;

    /** The current world's file being read; {@link #waypoints} then holds only additions. */
    private @Nullable CompletableFuture<WaypointJson.LoadedLocal> loading;

    /**
     * The file on disk holds data saving would lose, and backing it up failed so far. Only touched
     * on the {@link #saver} thread, where loads and saves run in order.
     */
    private boolean protectedFile;

    public WaypointStore(Path root) {
        this.root = root;
    }

    /** Changes whenever the list, any waypoint, shared access, or local visibility changes. */
    public int revision() {
        return revision;
    }

    /** Whether a world's waypoints are loaded. */
    public boolean ready() {
        return worldKey != null && loading == null;
    }

    /** Loads the joined world's waypoints when the world changes, and takes them once read. */
    public void synchronize(Minecraft client) {
        if (loading != null && loading.isDone()) finishLoading();
        // The world key only changes along with the level object (join, leave, dimension change).
        if (client.level == lastLevel && (lastLevel == null || worldKey != null)) return;
        lastLevel = client.level;
        open(client.level == null ? null : BlockScanner.worldKey(client));
    }

    /** Switches to the waypoints of the world with this key (none for null). */
    void open(@Nullable String key) {
        if (Objects.equals(key, worldKey)) return;
        // Edits made while the last world's file was still being read are not saved anywhere yet.
        if (loading != null && !(waypoints.isEmpty() && pendingSharedVisibility.isEmpty())) {
            finishLoading();
        }
        boolean leavingOrSwitching = worldKey != null;
        worldKey = key;
        waypoints.clear();
        sharedHidden.clear();
        pendingSharedVisibility.clear();
        loading = null;
        if (key == null || leavingOrSwitching) clearSharedState();
        revision++;
        if (key == null) return;
        Path file = file(key);
        try {
            loading = CompletableFuture.supplyAsync(() -> load(file), saver);
        } catch (RejectedExecutionException exception) {
            loading = CompletableFuture.completedFuture(WaypointJson.LoadedLocal.EMPTY);
        }
    }

    /** Waits for the current world's waypoints to be read and takes them. */
    void awaitLoaded() {
        if (loading != null) finishLoading();
    }

    /**
     * Takes the waypoints read from disk, keeping any added or toggled meanwhile (such as from a
     * chat link or a shared waypoint visibility click), and saves once if there were some.
     */
    private void finishLoading() {
        List<Waypoint> added = new ArrayList<>(waypoints);
        Map<String, Boolean> visibilityEdits = new LinkedHashMap<>(pendingSharedVisibility);
        WaypointJson.LoadedLocal loaded = loading.join();
        loading = null;
        waypoints.clear();
        for (WaypointJson.LocalEntry entry : loaded.waypoints()) {
            waypoints.add(fromLocalEntry(entry));
        }
        sharedHidden.clear();
        sharedHidden.addAll(loaded.sharedHidden());
        pendingSharedVisibility.clear();
        revision++;
        boolean dirty = false;
        for (Waypoint waypoint : added) {
            if (waypoints.stream().noneMatch(existing -> existing.sameSpot(waypoint))) {
                waypoints.add(waypoint);
                dirty = true;
            }
        }
        for (var entry : visibilityEdits.entrySet()) {
            if (entry.getValue()) dirty |= sharedHidden.remove(entry.getKey());
            else dirty |= sharedHidden.add(entry.getKey());
        }
        if (dirty) changed();
    }

    /** Reads a world's file on the saver thread. */
    private WaypointJson.LoadedLocal load(Path file) {
        protectedFile = false;
        WaypointJson.LoadedLocal loaded = WaypointJson.readLocal(file, Pocket.LOGGER::warn);
        if (loaded.keepOriginal()) protectedFile = !WaypointJson.backUp(file, Pocket.LOGGER::warn);
        return loaded;
    }

    /** All personal and shared waypoints; when an ID exists in both, the shared entry wins. */
    public List<Waypoint> all() {
        List<Waypoint> out = new ArrayList<>(waypoints.size() + sharedWaypoints.size());
        for (Waypoint waypoint : waypoints) {
            if (!sharedWaypoints.containsKey(waypoint.id())) out.add(waypoint);
        }
        for (SharedWaypoint shared : sharedWaypoints.values()) out.add(toWaypoint(shared));
        return out;
    }

    /** Personal local waypoints only (never includes synced shared waypoints). */
    public List<Waypoint> personal() {
        return List.copyOf(waypoints);
    }

    public List<SharedWaypoint> sharedAll() {
        return List.copyOf(sharedWaypoints.values());
    }

    public boolean isShared(String id) {
        return sharedWaypoints.containsKey(id);
    }

    public Optional<SharedWaypoint> sharedById(String id) {
        return Optional.ofNullable(sharedWaypoints.get(id));
    }

    public WaypointPayloads.Access sharedAccess() {
        return sharedAccess;
    }

    public boolean serverSharedAllowed() {
        return sharedAccess.allowed();
    }

    public boolean canShareToServer() {
        return sharedAccess.allowed() && sharedWaypoints.size() < sharedAccess.maxCount();
    }

    public boolean canEditShared(String id, @Nullable UUID playerId) {
        if (!sharedAccess.allowed()) return false;
        SharedWaypoint shared = sharedWaypoints.get(id);
        if (shared == null) return false;
        return sharedAccess.canEditOthers()
                || (playerId != null && shared.ownerId().equals(playerId));
    }

    public boolean isSharedHidden(String id) {
        return sharedHidden.contains(id);
    }

    public void setSharedVisible(String id, boolean visible) {
        boolean changed = visible ? sharedHidden.remove(id) : sharedHidden.add(id);
        if (loading != null) {
            pendingSharedVisibility.put(id, visible);
            revision++;
            return;
        }
        if (changed) changed();
    }

    public Waypoint toWaypoint(SharedWaypoint shared) {
        String id = shared.id().toString();
        return new Waypoint(
                id,
                shared.name(),
                shared.dimension(),
                shared.x(),
                shared.y(),
                shared.z(),
                shared.color(),
                !sharedHidden.contains(id),
                shared.createdAt());
    }

    public void applySharedAccess(WaypointPayloads.Access access) {
        if (sharedAccess.equals(access) && (access.allowed() || sharedWaypoints.isEmpty())) return;
        sharedAccess = access;
        if (!access.allowed()) {
            sharedWaypoints.clear();
            hasSharedSnapshot = false;
            sharedRevision = 0L;
        }
        revision++;
    }

    public void applySharedSnapshot(long rev, List<SharedWaypoint> list) {
        sharedWaypoints.clear();
        for (SharedWaypoint waypoint : list) {
            sharedWaypoints.put(waypoint.id().toString(), waypoint);
        }
        sharedRevision = rev;
        hasSharedSnapshot = true;
        revision++;
    }

    public boolean applySharedUpsert(SharedWaypoint waypoint) {
        if (!hasSharedSnapshot || waypoint.revision() <= sharedRevision) return false;
        sharedWaypoints.put(waypoint.id().toString(), waypoint);
        sharedRevision = waypoint.revision();
        revision++;
        return true;
    }

    public boolean applySharedRemove(long rev, UUID id) {
        if (!hasSharedSnapshot || rev <= sharedRevision) return false;
        sharedWaypoints.remove(id.toString());
        sharedRevision = rev;
        revision++;
        return true;
    }

    /** Clears synced server waypoints and access while keeping local hide overrides. */
    public void clearShared() {
        if (sharedWaypoints.isEmpty()
                && !hasSharedSnapshot
                && sharedRevision == 0L
                && sharedAccess.equals(WaypointPayloads.Access.NONE)) {
            return;
        }
        clearSharedState();
        revision++;
    }

    private void clearSharedState() {
        sharedWaypoints.clear();
        sharedAccess = WaypointPayloads.Access.NONE;
        hasSharedSnapshot = false;
        sharedRevision = 0L;
    }

    /** Removes a local waypoint after the server confirmed publishing it as a shared waypoint. */
    public void promoteLocalToShared(String localId) {
        if (waypoints.removeIf(waypoint -> waypoint.id().equals(localId))) changed();
    }

    // Beams, labels and the map query this every frame. Reuse the immutable projection
    // until the store changes instead of sanitizing every shared name on each pass.
    private int cachedRevision;
    private @Nullable String cachedDimension;
    private List<Waypoint> cachedWaypoints = List.of();

    public List<Waypoint> inDimension(String dimension) {
        if (cachedRevision == revision && dimension.equals(cachedDimension)) return cachedWaypoints;
        List<Waypoint> out = new ArrayList<>();
        for (Waypoint waypoint : waypoints) {
            if (!sharedWaypoints.containsKey(waypoint.id())
                    && waypoint.dimension().equals(dimension)) {
                out.add(waypoint);
            }
        }
        for (SharedWaypoint shared : sharedWaypoints.values()) {
            if (shared.dimension().equals(dimension)) out.add(toWaypoint(shared));
        }
        cachedDimension = dimension;
        cachedRevision = revision;
        cachedWaypoints = List.copyOf(out);
        return cachedWaypoints;
    }

    public Optional<Waypoint> byId(String id) {
        SharedWaypoint shared = sharedWaypoints.get(id);
        if (shared != null) return Optional.of(toWaypoint(shared));
        return waypoints.stream().filter(waypoint -> waypoint.id().equals(id)).findFirst();
    }

    /**
     * Adds a personal waypoint unless the same name already marks the same spot locally; returns
     * the stored one.
     */
    public Waypoint add(Waypoint waypoint) {
        for (Waypoint existing : waypoints) {
            if (existing.sameSpot(waypoint)) return existing;
        }
        waypoints.add(waypoint);
        changed();
        return waypoint;
    }

    /**
     * Updates a personal waypoint, or for a shared waypoint updates only its local per-player
     * visibility override (never writes shared waypoints into the local list).
     */
    public void update(Waypoint waypoint) {
        if (sharedWaypoints.containsKey(waypoint.id())) {
            setSharedVisible(waypoint.id(), waypoint.visible());
            return;
        }
        for (int i = 0; i < waypoints.size(); i++) {
            if (waypoints.get(i).id().equals(waypoint.id())) {
                if (!waypoints.get(i).equals(waypoint)) {
                    waypoints.set(i, waypoint);
                    changed();
                }
                return;
            }
        }
        add(waypoint);
    }

    /** Removes a personal waypoint. Shared waypoints are only removed via the server. */
    public void remove(String id) {
        if (waypoints.removeIf(waypoint -> waypoint.id().equals(id))) changed();
    }

    /** A free default name such as "Waypoint 3", avoiding names of local and shared waypoints. */
    public String nextName() {
        List<Waypoint> shown = all();
        // Local waypoints a shared copy stands in for are not among those shown.
        Set<String> taken = new HashSet<>();
        for (Waypoint waypoint : shown) taken.add(waypoint.name());
        for (Waypoint waypoint : waypoints) taken.add(waypoint.name());
        for (int n = shown.size() + 1; ; n++) {
            // As the waypoint will store it.
            String candidate = SharedWaypoint.sanitizeName(UiText.format("Waypoint %s", n));
            if (!taken.contains(candidate)) return candidate;
        }
    }

    /** The next color from {@link Waypoint#PALETTE}. */
    public int nextColor() {
        int count = waypoints.size() + sharedWaypoints.size();
        return Waypoint.PALETTE[count % Waypoint.PALETTE.length];
    }

    /** All waypoints sorted by distance from a point, those in {@code dimension} first. */
    public List<Waypoint> sorted(String dimension, double x, double y, double z) {
        List<Waypoint> out = all();
        out.sort(
                Comparator.<Waypoint>comparingInt(w -> w.dimension().equals(dimension) ? 0 : 1)
                        .thenComparingDouble(w -> w.distanceSq(x, y, z)));
        return out;
    }

    private void changed() {
        revision++;
        // Additions made while loading are saved once the file has been read.
        if (worldKey == null || loading != null) return;
        Path file = file(worldKey);
        List<WaypointJson.LocalEntry> entries = new ArrayList<>(waypoints.size());
        for (Waypoint waypoint : waypoints) entries.add(toLocalEntry(waypoint));
        String text = WaypointJson.writeLocal(entries, sharedHidden);
        saver.execute(() -> save(file, text));
    }

    /** Writes a world's file on the saver thread, unless that would lose an unread original. */
    private void save(Path file, String text) {
        if (protectedFile) {
            if (!Files.notExists(file) && !WaypointJson.backUp(file, Pocket.LOGGER::warn)) return;
            protectedFile = false;
        }
        WaypointJson.saveAtomic(file, "waypoints-", text, Pocket.LOGGER::warn);
    }

    /** Waits for pending saves (shutdown). */
    public void close() {
        awaitLoaded();
        saver.shutdown();
        try {
            saver.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    Path file(String key) {
        Path dir = MapTileStore.worldDirectory(root, key);
        return dir.resolveSibling(dir.getFileName() + ".json");
    }

    private static WaypointJson.LocalEntry toLocalEntry(Waypoint waypoint) {
        return new WaypointJson.LocalEntry(
                waypoint.id(),
                waypoint.name(),
                waypoint.dimension(),
                waypoint.x(),
                waypoint.y(),
                waypoint.z(),
                waypoint.color(),
                waypoint.visible(),
                waypoint.createdAt());
    }

    private static Waypoint fromLocalEntry(WaypointJson.LocalEntry entry) {
        return new Waypoint(
                entry.id(),
                entry.name(),
                entry.dimension(),
                entry.x(),
                entry.y(),
                entry.z(),
                entry.color(),
                entry.visible(),
                entry.createdAt());
    }
}
