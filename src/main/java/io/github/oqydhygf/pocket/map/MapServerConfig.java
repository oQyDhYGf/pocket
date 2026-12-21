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
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.ObjIntConsumer;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import org.jspecify.annotations.Nullable;

/**
 * Server-side configuration for Pocket's server features, saved in {@code
 * config/pocket/server.json}.
 *
 * <p>Security notes for server administrators:
 *
 * <ul>
 *   <li>{@code allowMapFill}: sends map chunks a player has not explored, and updates of explored
 *       ones. It reveals unexplored terrain.
 *   <li>{@code allowMapSync}: lets a player who may fill the map download every saved chunk of a
 *       dimension at once, and so learn where the world was explored and, from the save times,
 *       roughly where players were recently.
 *   <li>{@code allowFastMapSync}: lets a player who may sync do it as fast as the server can read
 *       the chunks, past {@code mapFillChunksPerSecond}, which keeps the server's disk and map
 *       threads busy while it runs.
 *   <li>{@code allow3DView}: streams underground blocks as simplified voxels and works like x-ray.
 *   <li>{@code allowEntitySync}: sends exact entity data, piston and shulker box shapes for
 *       entities and blocks the player can already see; operators also get who owns them.
 *   <li>{@code allowExplosionSync}: sends what caused each explosion and which rays reach the
 *       entities around it.
 *   <li>{@code allowLootSync}: sends mob drop chances worked out from the loot tables, data-pack
 *       changes included.
 *   <li>{@code allowWaypointSync}: syncs server-shared waypoints between Pocket players while
 *       keeping personal waypoints local.
 * </ul>
 *
 * The map features are limited to operators by default; the host of a singleplayer or LAN world
 * counts as one. Entity, explosion, loot and shared waypoint sync go to every player by default.
 *
 * <p>A file that cannot be parsed, or holds a value of the wrong type, never falls back to the
 * defaults: at startup every feature is disabled, and on a live reload the current settings are
 * kept, until the file is fixed.
 *
 * <p>Every setting is listed in {@link #OPTIONS}, which the file and the {@code /pocketserver}
 * command both read and change it through.
 */
public final class MapServerConfig implements Cloneable {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** The largest 3D area a server may allow, which clients also hold servers to. */
    public static final int MAX_3D_AREA_CHUNKS = 1024;

    /** The largest number of shared waypoints a server may allow, which clients also enforce. */
    public static final int MAX_SHARED_WAYPOINTS = 2048;

    /** A setting of the file: its key and what it does. */
    public sealed interface Option permits Toggle, Amount {
        String key();

        String meaning();

        /** Its value in {@code cfg}, as the file writes it. */
        String value(MapServerConfig cfg);
    }

    /** A setting that is on or off. */
    public record Toggle(
            String key,
            String meaning,
            Predicate<MapServerConfig> get,
            BiConsumer<MapServerConfig, Boolean> set)
            implements Option {
        @Override
        public String value(MapServerConfig cfg) {
            return Boolean.toString(get.test(cfg));
        }
    }

    /** A whole number, kept between {@code min} and {@code max}. */
    public record Amount(
            String key,
            String meaning,
            int min,
            int max,
            ToIntFunction<MapServerConfig> get,
            ObjIntConsumer<MapServerConfig> set)
            implements Option {
        @Override
        public String value(MapServerConfig cfg) {
            return Integer.toString(get.applyAsInt(cfg));
        }
    }

    /** Every setting, in the order the file lists them. */
    public static final List<Option> OPTIONS =
            List.of(
                    new Toggle(
                            "allowMapFill",
                            "Send map chunks a player has not explored, and updates of explored"
                                    + " ones. Reveals unexplored terrain.",
                            cfg -> cfg.allowMapFill,
                            (cfg, on) -> cfg.allowMapFill = on),
                    new Toggle(
                            "mapFillOperatorsOnly",
                            "Only operators may fill the map.",
                            cfg -> cfg.mapFillOperatorsOnly,
                            (cfg, on) -> cfg.mapFillOperatorsOnly = on),
                    new Toggle(
                            "allowMapSync",
                            "Let players who may fill the map sync a whole dimension at once.",
                            cfg -> cfg.allowMapSync,
                            (cfg, on) -> cfg.allowMapSync = on),
                    new Toggle(
                            "mapSyncOperatorsOnly",
                            "Only operators may sync the map.",
                            cfg -> cfg.mapSyncOperatorsOnly,
                            (cfg, on) -> cfg.mapSyncOperatorsOnly = on),
                    new Toggle(
                            "allowFastMapSync",
                            "Let players who may sync the map do it as fast as the server can read"
                                    + " the chunks, past mapFillChunksPerSecond.",
                            cfg -> cfg.allowFastMapSync,
                            (cfg, on) -> cfg.allowFastMapSync = on),
                    new Toggle(
                            "fastMapSyncOperatorsOnly",
                            "Only operators may sync the map fast.",
                            cfg -> cfg.fastMapSyncOperatorsOnly,
                            (cfg, on) -> cfg.fastMapSyncOperatorsOnly = on),
                    new Toggle(
                            "allow3DView",
                            "Stream blocks for the 3D view, underground included (works like"
                                    + " x-ray).",
                            cfg -> cfg.allow3DView,
                            (cfg, on) -> cfg.allow3DView = on),
                    new Toggle(
                            "view3DOperatorsOnly",
                            "Only operators may use the 3D view.",
                            cfg -> cfg.view3DOperatorsOnly,
                            (cfg, on) -> cfg.view3DOperatorsOnly = on),
                    new Toggle(
                            "allowEntitySync",
                            "Send exact entity data, and piston and shulker box shapes, for what a"
                                    + " player can already see.",
                            cfg -> cfg.allowEntitySync,
                            (cfg, on) -> cfg.allowEntitySync = on),
                    new Toggle(
                            "entitySyncOperatorsOnly",
                            "Only operators get exact entity data.",
                            cfg -> cfg.entitySyncOperatorsOnly,
                            (cfg, on) -> cfg.entitySyncOperatorsOnly = on),
                    new Toggle(
                            "allowExplosionSync",
                            "Send what caused each explosion and which of its rays reach nearby"
                                    + " entities.",
                            cfg -> cfg.allowExplosionSync,
                            (cfg, on) -> cfg.allowExplosionSync = on),
                    new Toggle(
                            "explosionSyncOperatorsOnly",
                            "Only operators get explosion data.",
                            cfg -> cfg.explosionSyncOperatorsOnly,
                            (cfg, on) -> cfg.explosionSyncOperatorsOnly = on),
                    new Toggle(
                            "allowLootSync",
                            "Send mob drop chances from the loot tables, data-pack changes"
                                    + " included.",
                            cfg -> cfg.allowLootSync,
                            (cfg, on) -> cfg.allowLootSync = on),
                    new Toggle(
                            "lootSyncOperatorsOnly",
                            "Only operators get mob drop chances.",
                            cfg -> cfg.lootSyncOperatorsOnly,
                            (cfg, on) -> cfg.lootSyncOperatorsOnly = on),
                    new Toggle(
                            "allowWaypointSync",
                            "Sync shared waypoints between Pocket players on this server.",
                            cfg -> cfg.allowWaypointSync,
                            (cfg, on) -> cfg.allowWaypointSync = on),
                    new Toggle(
                            "waypointSyncOperatorsOnly",
                            "Only operators may view or change shared waypoints.",
                            cfg -> cfg.waypointSyncOperatorsOnly,
                            (cfg, on) -> cfg.waypointSyncOperatorsOnly = on),
                    new Amount(
                            "maxSharedWaypoints",
                            "Maximum number of shared waypoints stored for this world.",
                            1,
                            MAX_SHARED_WAYPOINTS,
                            cfg -> cfg.maxSharedWaypoints,
                            (cfg, n) -> cfg.maxSharedWaypoints = n),
                    new Amount(
                            "max3DAreaChunks",
                            "Largest area, in chunks, the 3D view may show at once.",
                            1,
                            MAX_3D_AREA_CHUNKS,
                            cfg -> cfg.max3DAreaChunks,
                            (cfg, n) -> cfg.max3DAreaChunks = n),
                    new Amount(
                            "mapFillChunksPerSecond",
                            "Map chunks per second each player may get, shared with map sync.",
                            1,
                            2048,
                            cfg -> cfg.mapFillChunksPerSecond,
                            (cfg, n) -> cfg.mapFillChunksPerSecond = n),
                    new Amount(
                            "view3DChunksPerSecond",
                            "3D chunks per second each player may get.",
                            1,
                            512,
                            cfg -> cfg.view3DChunksPerSecond,
                            (cfg, n) -> cfg.view3DChunksPerSecond = n));

    public boolean allowMapFill = true;
    public boolean mapFillOperatorsOnly = true;
    public boolean allowMapSync = true;
    public boolean mapSyncOperatorsOnly = true;
    public boolean allowFastMapSync = true;
    public boolean fastMapSyncOperatorsOnly = true;
    public boolean allow3DView = true;
    public boolean view3DOperatorsOnly = true;
    public boolean allowEntitySync = true;
    public boolean entitySyncOperatorsOnly = false;
    public boolean allowExplosionSync = true;
    public boolean explosionSyncOperatorsOnly = false;
    public boolean allowLootSync = true;
    public boolean lootSyncOperatorsOnly = false;
    public boolean allowWaypointSync = true;
    public boolean waypointSyncOperatorsOnly = false;

    /** Maximum number of shared waypoints stored for this server world. */
    public int maxSharedWaypoints = 256;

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
        for (Option option : OPTIONS) {
            if (option instanceof Amount amount) {
                amount.set.accept(
                        this, Math.clamp(amount.get.applyAsInt(this), amount.min, amount.max));
            }
        }
    }

    /** The setting with this key, or null when there is none. */
    public static @Nullable Option option(String key) {
        for (Option option : OPTIONS) {
            if (option.key().equals(key)) return option;
        }
        return null;
    }

    /** Defaults with every feature switched off, used when the config file is broken. */
    public static MapServerConfig disabled() {
        MapServerConfig cfg = new MapServerConfig();
        cfg.allowMapFill = false;
        cfg.allowMapSync = false;
        cfg.allowFastMapSync = false;
        cfg.allow3DView = false;
        cfg.allowEntitySync = false;
        cfg.allowExplosionSync = false;
        cfg.allowLootSync = false;
        cfg.allowWaypointSync = false;
        return cfg;
    }

    /** Whether a player may view and publish shared waypoints. */
    public boolean waypointSync(boolean operator) {
        return allowWaypointSync && (operator || !waypointSyncOperatorsOnly);
    }

    /** Whether a player gets exact entity data. */
    public boolean entitySync(boolean operator) {
        return allowEntitySync && (operator || !entitySyncOperatorsOnly);
    }

    /** Whether a player gets explosion data. */
    public boolean explosionSync(boolean operator) {
        return allowExplosionSync && (operator || !explosionSyncOperatorsOnly);
    }

    /** Whether a player gets mob drop chances. */
    public boolean lootSync(boolean operator) {
        return allowLootSync && (operator || !lootSyncOperatorsOnly);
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
            for (Option option : OPTIONS) {
                switch (option) {
                    case Toggle toggle ->
                            toggle.set.accept(cfg, bool(obj, toggle.key, toggle.get.test(cfg)));
                    case Amount amount ->
                            amount.set.accept(
                                    cfg, integer(obj, amount.key, amount.get.applyAsInt(cfg)));
                }
            }
            cfg.clamp();
            Set<String> unknown = new TreeSet<>(obj.keySet());
            for (Option option : OPTIONS) unknown.remove(option.key());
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
        try {
            write(path);
        } catch (IOException exception) {
            warning.accept(
                    "Could not save server map config " + path + ": " + exception.getMessage());
        }
    }

    private void write(Path path) throws IOException {
        clamp();
        byte[] text = (GSON.toJson(this) + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
        AtomicFiles.write(path, out -> out.write(text));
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
     * A change made in game ({@link Watcher#edit}): the settings to apply now (or {@code null} for
     * none) and why the change was not saved (or {@code null} once it is).
     */
    record Edited(@Nullable MapServerConfig config, @Nullable String problem) {}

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
        // What the file held when it was last read or written.
        private @Nullable MapServerConfig latest;

        Watcher(Path path, Consumer<String> warning) {
            this.path = path;
            this.warning = warning;
        }

        /** Startup read. A broken file fails closed and is left as is for the admin to fix. */
        synchronized MapServerConfig loadInitial() {
            MapServerConfig cfg =
                    read(
                            mtime(path),
                            "every Pocket server feature stays disabled until it is fixed");
            return cfg != null ? cfg : disabled();
        }

        /**
         * Changes settings in game and saves them, so a later poll does not read them back as an
         * edit. The change is made to what the file holds: edits made to it by hand since it was
         * last read are read first and kept. A file that could not be read is read again first, so
         * a fix made since the last poll counts; while it still cannot be read, nothing is saved,
         * so the edits in it are not lost.
         */
        synchronized Edited edit(Consumer<MapServerConfig> change) {
            MapServerConfig base = latest;
            boolean reloaded = false;
            FileTime mtime = mtime(path);
            if (lastFailure != null
                    || base == null
                    || (mtime != null && !mtime.equals(appliedMtime))) {
                base = read(mtime, "keeping the current settings");
                if (base == null) return new Edited(null, lastFailure);
                reloaded = true;
            }
            MapServerConfig next = base.copy();
            change.accept(next);
            try {
                next.write(path);
            } catch (IOException exception) {
                // What was read by hand still applies, as a poll would have applied it.
                return new Edited(
                        reloaded ? base : null,
                        "Could not save server map config " + path + ": " + exception.getMessage());
            }
            appliedMtime = mtime(path);
            latest = next;
            return new Edited(next, null);
        }

        /**
         * Whether settings read by {@link #poll} are still what the file holds: a change made in
         * game since then was made over them, so they are not applied over it.
         */
        synchronized boolean isLatest(MapServerConfig cfg) {
            return cfg == latest;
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
            latest = cfg;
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
