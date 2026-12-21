package io.github.oqydhygf.pocket.waypoint;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oqydhygf.pocket.AtomicFiles;
import io.github.oqydhygf.pocket.BrokenFileBackup;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * JSON serialization and safe file I/O (atomic replace + corrupt/newer-version backup) shared by
 * local personal waypoints and server-authoritative shared waypoints.
 */
public final class WaypointJson {
    public static final int VERSION = 1;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private WaypointJson() {}

    /** A version-1 local personal waypoint entry, matching the existing client JSON schema. */
    public record LocalEntry(
            String id,
            String name,
            String dimension,
            int x,
            int y,
            int z,
            int color,
            boolean visible,
            long createdAt) {}

    /** Result of reading a local waypoints file, including per-player hidden shared IDs. */
    public record LoadedLocal(
            List<LocalEntry> waypoints, Set<String> sharedHidden, boolean keepOriginal) {
        public static final LoadedLocal EMPTY = new LoadedLocal(List.of(), Set.of(), false);
    }

    /** Result of reading a server shared waypoints file. */
    public record LoadedShared(
            long revision, List<SharedWaypoint> waypoints, boolean keepOriginal) {
        public static final LoadedShared EMPTY = new LoadedShared(0L, List.of(), false);
    }

    public static LoadedLocal readLocal(Path file, Consumer<String> warn) {
        if (!Files.isRegularFile(file)) return LoadedLocal.EMPTY;
        List<LocalEntry> found = new ArrayList<>();
        Set<String> sharedHidden = new LinkedHashSet<>();
        boolean keepOriginal = false;
        try {
            JsonObject json =
                    JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                            .getAsJsonObject();
            if (json.get("version").getAsInt() != VERSION) {
                warn.accept("Waypoints in " + file + " were saved in another format");
                keepOriginal = true;
            }
            int skipped = 0;
            for (JsonElement element : json.getAsJsonArray("waypoints")) {
                LocalEntry entry = readLocalEntry(element);
                if (entry != null) found.add(entry);
                else skipped++;
            }
            if (skipped > 0) {
                warn.accept("Skipped " + skipped + " invalid waypoints in " + file);
                keepOriginal = true;
            }
            if (json.has("sharedHidden")) {
                int badHidden = 0;
                for (JsonElement element : json.getAsJsonArray("sharedHidden")) {
                    UUID uuid =
                            element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                                    ? SharedWaypoint.parseUuid(element.getAsString())
                                    : null;
                    if (uuid != null) sharedHidden.add(uuid.toString());
                    else badHidden++;
                }
                if (badHidden > 0) {
                    warn.accept("Skipped " + badHidden + " invalid hidden shared IDs in " + file);
                    keepOriginal = true;
                }
            }
        } catch (RuntimeException | IOException exception) {
            warn.accept("Could not read waypoints from " + file + ": " + exception.getMessage());
            found.clear();
            sharedHidden.clear();
            keepOriginal = true;
        }
        return new LoadedLocal(found, sharedHidden, keepOriginal);
    }

    public static String writeLocal(
            Collection<LocalEntry> waypoints, Collection<String> sharedHidden) {
        JsonObject json = new JsonObject();
        json.addProperty("version", VERSION);
        JsonArray list = new JsonArray();
        for (LocalEntry entry : waypoints) list.add(writeLocalEntry(entry));
        json.add("waypoints", list);
        if (!sharedHidden.isEmpty()) {
            JsonArray hidden = new JsonArray();
            for (String id : new TreeSet<>(sharedHidden)) hidden.add(id);
            json.add("sharedHidden", hidden);
        }
        return GSON.toJson(json);
    }

    public static LoadedShared readShared(Path file, Consumer<String> warn) {
        if (!Files.isRegularFile(file)) return LoadedShared.EMPTY;
        Map<UUID, SharedWaypoint> byId = new LinkedHashMap<>();
        long revision = 0L;
        boolean keepOriginal = false;
        try {
            JsonObject json =
                    JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                            .getAsJsonObject();
            if (json.get("version").getAsInt() != VERSION) {
                warn.accept("Shared waypoints in " + file + " were saved in another format");
                keepOriginal = true;
            }
            if (json.has("revision")) {
                long fileRevision = json.get("revision").getAsLong();
                if (fileRevision >= 0L) revision = fileRevision;
                else keepOriginal = true;
            } else {
                keepOriginal = true;
            }
            int skipped = 0;
            int duplicates = 0;
            for (JsonElement element : json.getAsJsonArray("waypoints")) {
                SharedWaypoint entry = readSharedEntry(element);
                if (entry == null) {
                    skipped++;
                    continue;
                }
                if (entry.revision() > revision) revision = entry.revision();
                SharedWaypoint previous = byId.get(entry.id());
                if (previous != null) {
                    duplicates++;
                    if (entry.revision() >= previous.revision()) byId.put(entry.id(), entry);
                } else {
                    byId.put(entry.id(), entry);
                }
            }
            if (skipped > 0) {
                warn.accept("Skipped " + skipped + " invalid shared waypoints in " + file);
                keepOriginal = true;
            }
            if (duplicates > 0) {
                warn.accept("Collapsed " + duplicates + " duplicate shared waypoints in " + file);
                keepOriginal = true;
            }
        } catch (RuntimeException | IOException exception) {
            warn.accept(
                    "Could not read shared waypoints from " + file + ": " + exception.getMessage());
            byId.clear();
            revision = 0L;
            keepOriginal = true;
        }
        return new LoadedShared(revision, List.copyOf(byId.values()), keepOriginal);
    }

    public static String writeShared(long revision, Collection<SharedWaypoint> waypoints) {
        JsonObject json = new JsonObject();
        json.addProperty("version", VERSION);
        json.addProperty("revision", Math.max(0L, revision));
        JsonArray list = new JsonArray();
        for (SharedWaypoint waypoint : waypoints) list.add(writeSharedEntry(waypoint));
        json.add("waypoints", list);
        return GSON.toJson(json);
    }

    public static boolean backUp(Path file, Consumer<String> warn) {
        try {
            BrokenFileBackup.copy(file);
            return true;
        } catch (IOException exception) {
            warn.accept(
                    "Could not back up waypoints in "
                            + file
                            + "; they are not saved, to keep the original: "
                            + exception.getMessage());
            return false;
        }
    }

    public static boolean saveAtomic(Path file, String prefix, String text, Consumer<String> warn) {
        try {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            AtomicFiles.write(file, prefix, ".json.tmp", out -> out.write(bytes));
            return true;
        } catch (IOException exception) {
            warn.accept("Could not save waypoints to " + file + ": " + exception.getMessage());
            return false;
        }
    }

    private static JsonObject writeLocalEntry(LocalEntry entry) {
        JsonObject json = new JsonObject();
        json.addProperty("id", entry.id());
        json.addProperty("name", SharedWaypoint.sanitizeName(entry.name()));
        json.addProperty("dimension", entry.dimension());
        json.addProperty("x", entry.x());
        json.addProperty("y", entry.y());
        json.addProperty("z", entry.z());
        json.addProperty("color", SharedWaypoint.formatHexColor(entry.color()));
        json.addProperty("visible", entry.visible());
        json.addProperty("created", entry.createdAt());
        return json;
    }

    private static @Nullable LocalEntry readLocalEntry(JsonElement element) {
        if (!element.isJsonObject()) return null;
        JsonObject json = element.getAsJsonObject();
        try {
            int color = SharedWaypoint.DEFAULT_COLOR;
            if (json.has("color")) {
                Integer parsed = SharedWaypoint.parseHexColor(json.get("color").getAsString());
                if (parsed == null) return null;
                color = parsed;
            }
            String dimension = SharedWaypoint.dimensionId(json.get("dimension").getAsString());
            int x = json.get("x").getAsInt();
            int y = json.get("y").getAsInt();
            int z = json.get("z").getAsInt();
            if (dimension == null || !SharedWaypoint.inWorld(x, y, z)) return null;
            return new LocalEntry(
                    json.get("id").getAsString(),
                    SharedWaypoint.sanitizeName(json.get("name").getAsString()),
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

    private static JsonObject writeSharedEntry(SharedWaypoint waypoint) {
        JsonObject json = new JsonObject();
        json.addProperty("id", waypoint.id().toString());
        json.addProperty("name", waypoint.name());
        json.addProperty("dimension", waypoint.dimension());
        json.addProperty("x", waypoint.x());
        json.addProperty("y", waypoint.y());
        json.addProperty("z", waypoint.z());
        json.addProperty("color", SharedWaypoint.formatHexColor(waypoint.color()));
        json.addProperty("created", waypoint.createdAt());
        json.addProperty("ownerId", waypoint.ownerId().toString());
        json.addProperty("ownerName", waypoint.ownerName());
        json.addProperty("revision", waypoint.revision());
        return json;
    }

    private static @Nullable SharedWaypoint readSharedEntry(JsonElement element) {
        if (!element.isJsonObject()) return null;
        JsonObject json = element.getAsJsonObject();
        try {
            UUID id = SharedWaypoint.parseUuid(json.get("id").getAsString());
            UUID ownerId = SharedWaypoint.parseUuid(json.get("ownerId").getAsString());
            if (id == null || ownerId == null) return null;
            int color = SharedWaypoint.DEFAULT_COLOR;
            if (json.has("color")) {
                Integer parsed = SharedWaypoint.parseHexColor(json.get("color").getAsString());
                if (parsed == null) return null;
                color = parsed;
            }
            String dimension = SharedWaypoint.syncDimensionId(json.get("dimension").getAsString());
            int x = json.get("x").getAsInt();
            int y = json.get("y").getAsInt();
            int z = json.get("z").getAsInt();
            if (dimension == null || !SharedWaypoint.inWorld(x, y, z)) return null;
            long revision = json.has("revision") ? json.get("revision").getAsLong() : 0L;
            if (revision < 0L) return null;
            String ownerName =
                    json.has("ownerName")
                            ? json.get("ownerName").getAsString()
                            : SharedWaypoint.UNKNOWN_OWNER;
            long created = json.has("created") ? json.get("created").getAsLong() : 0L;
            return new SharedWaypoint(
                    id,
                    json.get("name").getAsString(),
                    dimension,
                    x,
                    y,
                    z,
                    color,
                    created,
                    ownerId,
                    ownerName,
                    revision);
        } catch (RuntimeException exception) {
            return null;
        }
    }
}
