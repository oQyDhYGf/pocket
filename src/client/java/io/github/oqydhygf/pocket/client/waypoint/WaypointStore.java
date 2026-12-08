package io.github.oqydhygf.pocket.client.waypoint;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oqydhygf.pocket.AtomicFiles;
import io.github.oqydhygf.pocket.BrokenFileBackup;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.text.UiText;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;

/**
 * Waypoints of the world (singleplayer save or server) the client is in, one small JSON file per
 * world under {@code config/pocket/waypoints}. Loads when a world is joined and saves on every
 * change, both on one background thread so a load always sees the saves queued before it. A file
 * this version cannot fully read (corrupt, with invalid entries, or written by a newer version) is
 * backed up before it is first replaced. Client thread only, apart from the file work.
 */
public final class WaypointStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int VERSION = 1;

    private final Path root;
    private final ExecutorService saver =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("pocket-waypoint-save").factory());
    private final List<Waypoint> waypoints = new ArrayList<>();
    private String worldKey;
    private Object lastLevel;
    private int revision;

    /** The current world's file being read; {@link #waypoints} then holds only additions. */
    private @Nullable CompletableFuture<List<Waypoint>> loading;

    /**
     * The file on disk holds data saving would lose, and backing it up failed so far. Only touched
     * on the {@link #saver} thread, where loads and saves run in order.
     */
    private boolean protectedFile;

    public WaypointStore(Path root) {
        this.root = root;
    }

    /** Changes whenever the list or any waypoint changes. */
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
        worldKey = key;
        waypoints.clear();
        loading = null;
        revision++;
        if (key == null) return;
        Path file = file(key);
        try {
            loading = CompletableFuture.supplyAsync(() -> load(file), saver);
        } catch (RejectedExecutionException exception) {
            loading = CompletableFuture.completedFuture(List.of());
        }
    }

    /** Waits for the current world's waypoints to be read and takes them. */
    void awaitLoaded() {
        if (loading != null) finishLoading();
    }

    /**
     * Takes the waypoints read from disk, keeping any added meanwhile (such as from a chat link),
     * and saves once if there were some.
     */
    private void finishLoading() {
        List<Waypoint> added = new ArrayList<>(waypoints);
        List<Waypoint> loaded = loading.join();
        loading = null;
        waypoints.clear();
        waypoints.addAll(loaded);
        revision++;
        if (added.isEmpty()) return;
        for (Waypoint waypoint : added) {
            if (waypoints.stream().noneMatch(existing -> existing.sameSpot(waypoint))) {
                waypoints.add(waypoint);
            }
        }
        changed();
    }

    /** Reads a world's file on the saver thread. */
    private List<Waypoint> load(Path file) {
        protectedFile = false;
        List<Waypoint> found = new ArrayList<>();
        if (!Files.isRegularFile(file)) return found;
        boolean keepOriginal = false;
        try {
            JsonObject json =
                    JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                            .getAsJsonObject();
            if (json.get("version").getAsInt() != VERSION) {
                Pocket.LOGGER.warn("Waypoints in {} were saved in another format", file);
                keepOriginal = true;
            }
            int skipped = 0;
            for (JsonElement element : json.getAsJsonArray("waypoints")) {
                Waypoint waypoint = read(element);
                if (waypoint != null) found.add(waypoint);
                else skipped++;
            }
            if (skipped > 0) {
                Pocket.LOGGER.warn("Skipped {} invalid waypoints in {}", skipped, file);
                keepOriginal = true;
            }
        } catch (RuntimeException | IOException exception) {
            Pocket.LOGGER.warn(
                    "Could not read waypoints from {}: {}", file, exception.getMessage());
            found.clear();
            keepOriginal = true;
        }
        if (keepOriginal) protectedFile = !backUp(file);
        return found;
    }

    private static boolean backUp(Path file) {
        try {
            BrokenFileBackup.copy(file);
            return true;
        } catch (IOException exception) {
            Pocket.LOGGER.warn(
                    "Could not back up waypoints in {}; they are not saved, to keep the original: {}",
                    file,
                    exception.getMessage());
            return false;
        }
    }

    public List<Waypoint> all() {
        return List.copyOf(waypoints);
    }

    public List<Waypoint> inDimension(String dimension) {
        List<Waypoint> out = new ArrayList<>();
        for (Waypoint waypoint : waypoints) {
            if (waypoint.dimension().equals(dimension)) out.add(waypoint);
        }
        return out;
    }

    public Optional<Waypoint> byId(String id) {
        return waypoints.stream().filter(waypoint -> waypoint.id().equals(id)).findFirst();
    }

    /** Adds a waypoint unless the same name already marks the same spot; returns the stored one. */
    public Waypoint add(Waypoint waypoint) {
        for (Waypoint existing : waypoints) {
            if (existing.sameSpot(waypoint)) return existing;
        }
        waypoints.add(waypoint);
        changed();
        return waypoint;
    }

    public void update(Waypoint waypoint) {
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

    public void remove(String id) {
        if (waypoints.removeIf(waypoint -> waypoint.id().equals(id))) changed();
    }

    /** A free default name such as "Waypoint 3". */
    public String nextName() {
        for (int n = waypoints.size() + 1; ; n++) {
            String candidate = UiText.format("Waypoint %s", n);
            if (waypoints.stream().noneMatch(waypoint -> waypoint.name().equals(candidate))) {
                return candidate;
            }
        }
    }

    /** The next color from {@link Waypoint#PALETTE}. */
    public int nextColor() {
        return Waypoint.PALETTE[waypoints.size() % Waypoint.PALETTE.length];
    }

    /** All waypoints sorted by distance from a point, those in {@code dimension} first. */
    public List<Waypoint> sorted(String dimension, double x, double y, double z) {
        List<Waypoint> out = new ArrayList<>(waypoints);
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
        JsonObject json = new JsonObject();
        json.addProperty("version", VERSION);
        JsonArray list = new JsonArray();
        for (Waypoint waypoint : waypoints) list.add(write(waypoint));
        json.add("waypoints", list);
        String text = GSON.toJson(json);
        saver.execute(() -> save(file, text));
    }

    /** Writes a world's file on the saver thread, unless that would lose an unread original. */
    private void save(Path file, String text) {
        if (protectedFile) {
            if (!Files.notExists(file) && !backUp(file)) return;
            protectedFile = false;
        }
        try {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            AtomicFiles.write(file, "waypoints-", ".json.tmp", out -> out.write(bytes));
        } catch (IOException exception) {
            Pocket.LOGGER.warn("Could not save waypoints to {}: {}", file, exception.getMessage());
        }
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

    private static JsonObject write(Waypoint waypoint) {
        JsonObject json = new JsonObject();
        json.addProperty("id", waypoint.id());
        json.addProperty("name", waypoint.name());
        json.addProperty("dimension", waypoint.dimension());
        json.addProperty("x", waypoint.x());
        json.addProperty("y", waypoint.y());
        json.addProperty("z", waypoint.z());
        json.addProperty("color", String.format("#%06X", waypoint.color() & 0xFFFFFF));
        json.addProperty("visible", waypoint.visible());
        json.addProperty("created", waypoint.createdAt());
        return json;
    }

    /** The waypoint an entry describes, or null when it is missing fields or invalid. */
    private static @Nullable Waypoint read(JsonElement element) {
        if (!element.isJsonObject()) return null;
        JsonObject json = element.getAsJsonObject();
        try {
            int color = Waypoint.PALETTE[0];
            if (json.has("color")) {
                String hex = json.get("color").getAsString().replace("#", "");
                color = 0xFF000000 | Integer.parseInt(hex, 16);
            }
            String dimension = Waypoint.dimensionId(json.get("dimension").getAsString());
            int x = json.get("x").getAsInt();
            int y = json.get("y").getAsInt();
            int z = json.get("z").getAsInt();
            if (dimension == null || !Waypoint.inWorld(x, y, z)) return null;
            return new Waypoint(
                    json.get("id").getAsString(),
                    json.get("name").getAsString(),
                    dimension,
                    x,
                    y,
                    z,
                    color,
                    !json.has("visible") || json.get("visible").getAsBoolean(),
                    json.has("created") ? json.get("created").getAsLong() : 0L);
        } catch (RuntimeException exception) {
            return null;
        }
    }
}
