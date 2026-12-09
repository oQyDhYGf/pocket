package io.github.oqydhygf.pocket.map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oqydhygf.pocket.AtomicFiles;
import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Server-side configuration for world map features, saved in {@code config/pocket/server.json}.
 *
 * <p>Security notes for server administrators:
 *
 * <ul>
 *   <li>{@code allowMapFill}: sends map chunks a player has not explored, and updates of explored
 *       ones. It reveals unexplored terrain.
 *   <li>{@code allowMapSync}: lets a player who may fill the map download every saved chunk of a
 *       dimension at once, and so learn where the world was explored and, from the save times,
 *       roughly where players were recently.
 *   <li>{@code allow3DView}: streams underground blocks as simplified voxels and works like x-ray.
 * </ul>
 *
 * All three are limited to operators by default; the host of a singleplayer or LAN world counts as
 * one.
 *
 * <p>A file that cannot be parsed, or holds a value of the wrong type, never falls back to the
 * defaults: at startup every map feature is disabled, and on a live reload the current settings are
 * kept, until the file is fixed.
 */
public final class MapServerConfig implements Cloneable {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Set<String> KEYS =
            Set.of(
                    "allowMapFill",
                    "mapFillOperatorsOnly",
                    "allowMapSync",
                    "mapSyncOperatorsOnly",
                    "allow3DView",
                    "view3DOperatorsOnly",
                    "max3DAreaChunks",
                    "mapFillChunksPerSecond",
                    "view3DChunksPerSecond");

    public boolean allowMapFill = true;
    public boolean mapFillOperatorsOnly = true;
    public boolean allowMapSync = true;
    public boolean mapSyncOperatorsOnly = true;
    public boolean allow3DView = true;
    public boolean view3DOperatorsOnly = true;

    /** Maximum visible area (in chunks) permitted for 3D view (default 256 = 16×16 chunks). */
    public int max3DAreaChunks = 256;

    /** Per-player rate limit for map surfaces; a check of an unchanged chunk costs 1/8. */
    public int mapFillChunksPerSecond = 64;

    /** Per-player rate limit for 3D voxel chunks. */
    public int view3DChunksPerSecond = 16;

    public MapServerConfig copy() {
        try {
            return (MapServerConfig) clone();
        } catch (CloneNotSupportedException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public void clamp() {
        max3DAreaChunks = Math.clamp(max3DAreaChunks, 1, 1024);
        mapFillChunksPerSecond = Math.clamp(mapFillChunksPerSecond, 1, 2048);
        view3DChunksPerSecond = Math.clamp(view3DChunksPerSecond, 1, 512);
    }

    /** Defaults with every map feature switched off, used when the config file is broken. */
    public static MapServerConfig disabled() {
        MapServerConfig cfg = new MapServerConfig();
        cfg.allowMapFill = false;
        cfg.allowMapSync = false;
        cfg.allow3DView = false;
        return cfg;
    }

    /**
     * Reads and clamps the config, creating the file with defaults when it does not exist. Returns
     * {@code null} after a warning when the file exists but cannot be read, is not valid JSON, or
     * holds a value of the wrong type, so callers never mistake a broken file for the defaults.
     */
    public static MapServerConfig load(Path path, Consumer<String> warning) {
        if (Files.notExists(path)) {
            MapServerConfig cfg = new MapServerConfig();
            cfg.save(path, warning);
            return cfg;
        }
        try (Reader reader = Files.newBufferedReader(path)) {
            JsonElement root = JsonParser.parseReader(reader);
            if (!root.isJsonObject()) throw new IllegalArgumentException("expected a JSON object");
            JsonObject obj = root.getAsJsonObject();
            MapServerConfig cfg = new MapServerConfig();
            cfg.allowMapFill = bool(obj, "allowMapFill", cfg.allowMapFill);
            cfg.mapFillOperatorsOnly = bool(obj, "mapFillOperatorsOnly", cfg.mapFillOperatorsOnly);
            cfg.allowMapSync = bool(obj, "allowMapSync", cfg.allowMapSync);
            cfg.mapSyncOperatorsOnly = bool(obj, "mapSyncOperatorsOnly", cfg.mapSyncOperatorsOnly);
            cfg.allow3DView = bool(obj, "allow3DView", cfg.allow3DView);
            cfg.view3DOperatorsOnly = bool(obj, "view3DOperatorsOnly", cfg.view3DOperatorsOnly);
            cfg.max3DAreaChunks = integer(obj, "max3DAreaChunks", cfg.max3DAreaChunks);
            cfg.mapFillChunksPerSecond =
                    integer(obj, "mapFillChunksPerSecond", cfg.mapFillChunksPerSecond);
            cfg.view3DChunksPerSecond =
                    integer(obj, "view3DChunksPerSecond", cfg.view3DChunksPerSecond);
            cfg.clamp();
            Set<String> unknown = new TreeSet<>(obj.keySet());
            unknown.removeAll(KEYS);
            if (!unknown.isEmpty()) {
                warning.accept(
                        "Ignoring unknown keys in server map config " + path + ": " + unknown);
            }
            return cfg;
        } catch (IOException | RuntimeException exception) {
            warning.accept(
                    "Could not read server map config " + path + ": " + exception.getMessage());
            return null;
        }
    }

    public void save(Path path, Consumer<String> warning) {
        clamp();
        try {
            byte[] text =
                    (GSON.toJson(this) + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
            AtomicFiles.write(path, out -> out.write(text));
        } catch (IOException exception) {
            warning.accept(
                    "Could not save server map config " + path + ": " + exception.getMessage());
        }
    }

    private static boolean bool(JsonObject obj, String key, boolean fallback) {
        JsonElement value = obj.get(key);
        if (value == null) return fallback;
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()) {
            return value.getAsBoolean();
        }
        throw new IllegalArgumentException(key + " must be true or false, not " + value);
    }

    private static int integer(JsonObject obj, String key, int fallback) {
        JsonElement value = obj.get(key);
        if (value == null) return fallback;
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            try {
                BigDecimal number = value.getAsBigDecimal();
                if (number.stripTrailingZeros().scale() <= 0) {
                    // Whole but out of int range: saturate, then clamp() applies the real bounds.
                    return number.max(BigDecimal.valueOf(Integer.MIN_VALUE))
                            .min(BigDecimal.valueOf(Integer.MAX_VALUE))
                            .intValue();
                }
            } catch (NumberFormatException ignored) {
                // NaN or Infinity in a lenient file.
            }
        }
        throw new IllegalArgumentException(key + " must be a whole number, not " + value);
    }

    /**
     * Tracks the config file across live reloads. A broken file never falls back to the defaults:
     * at startup it disables every map feature, and afterwards it keeps the settings in use. While
     * broken it is re-read on every poll (a fix may land within the same mtime tick), but each
     * distinct failure is reported only once.
     */
    static final class Watcher {
        private final Path path;
        private final Consumer<String> warning;
        private FileTime appliedMtime;
        private String lastFailure;

        Watcher(Path path, Consumer<String> warning) {
            this.path = path;
            this.warning = warning;
        }

        /** Startup read. A broken file fails closed and is left as is for the admin to fix. */
        synchronized MapServerConfig loadInitial() {
            MapServerConfig cfg =
                    read(mtime(path), "all world map features stay disabled until it is fixed");
            return cfg != null ? cfg : disabled();
        }

        /** Returns the new config when the file changed and reads cleanly, else {@code null}. */
        synchronized MapServerConfig poll() {
            FileTime mtime = mtime(path);
            if (mtime == null || (lastFailure == null && mtime.equals(appliedMtime))) return null;
            return read(mtime, "keeping the current settings");
        }

        private MapServerConfig read(FileTime mtime, String consequence) {
            List<String> problems = new ArrayList<>();
            MapServerConfig cfg = load(path, problems::add);
            if (cfg == null) {
                String failure = String.join("; ", problems);
                if (!failure.equals(lastFailure)) {
                    warning.accept(failure + " (" + consequence + ")");
                }
                lastFailure = failure;
                return null;
            }
            problems.forEach(warning);
            lastFailure = null;
            // A missing file was just written with the defaults.
            appliedMtime = mtime != null ? mtime : mtime(path);
            return cfg;
        }

        private static FileTime mtime(Path path) {
            try {
                return Files.exists(path) ? Files.getLastModifiedTime(path) : null;
            } catch (IOException ignored) {
                return null;
            }
        }
    }
}
