package io.github.oqydhygf.pocket.waypoint;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * Pure server-side state and validation for shared waypoints: monotonic revisions, owner/operator
 * permissions, coordinate and dimension validation, {@code maxSharedWaypoints} enforcement, and
 * JSON persistence with corrupt-file backup.
 */
final class SharedWaypointRegistry {
    record Outcome(
            boolean ok,
            boolean changed,
            byte errorReason,
            String errorMessage,
            @Nullable SharedWaypoint waypoint,
            long revision) {
        static Outcome ok(@Nullable SharedWaypoint waypoint, long revision, boolean changed) {
            return new Outcome(true, changed, (byte) 0, "", waypoint, revision);
        }

        static Outcome error(byte reason, String message, long revision) {
            return new Outcome(false, false, reason, message, null, revision);
        }
    }

    private final Object fileLock = new Object();
    private final Map<UUID, SharedWaypoint> waypoints = new LinkedHashMap<>();
    private long revision;
    private boolean protectedFile;

    long revision() {
        return revision;
    }

    int size() {
        return waypoints.size();
    }

    List<SharedWaypoint> all() {
        return List.copyOf(waypoints.values());
    }

    Optional<SharedWaypoint> byId(UUID id) {
        return Optional.ofNullable(waypoints.get(id));
    }

    WaypointPayloads.Snapshot snapshot() {
        return new WaypointPayloads.Snapshot(revision, List.copyOf(waypoints.values()));
    }

    void clear() {
        waypoints.clear();
        revision = 0L;
        synchronized (fileLock) {
            protectedFile = false;
        }
    }

    void load(Path file, Consumer<String> warn) {
        waypoints.clear();
        revision = 0L;
        synchronized (fileLock) {
            protectedFile = false;
            WaypointJson.LoadedShared loaded = WaypointJson.readShared(file, warn);
            revision = loaded.revision();
            for (SharedWaypoint waypoint : loaded.waypoints()) {
                waypoints.put(waypoint.id(), waypoint);
            }
            if (loaded.keepOriginal()) {
                protectedFile = !WaypointJson.backUp(file, warn);
            }
        }
    }

    String toJson() {
        return WaypointJson.writeShared(revision, waypoints.values());
    }

    boolean saveJson(Path file, String text, Consumer<String> warn) {
        synchronized (fileLock) {
            if (protectedFile) {
                if (!Files.notExists(file) && !WaypointJson.backUp(file, warn)) return false;
                protectedFile = false;
            }
            return WaypointJson.saveAtomic(file, "shared-waypoints-", text, warn);
        }
    }

    Outcome create(
            @Nullable UUID id,
            @Nullable String rawName,
            @Nullable String rawDimension,
            int x,
            int y,
            int z,
            int color,
            @Nullable UUID ownerId,
            @Nullable String ownerName,
            long createdAt,
            int maxCount) {
        if (id == null || ownerId == null) {
            return Outcome.error(WaypointPayloads.ERROR_INVALID, "Invalid waypoint ID.", revision);
        }
        String dimension = SharedWaypoint.syncDimensionId(rawDimension);
        if (dimension == null) {
            return Outcome.error(
                    WaypointPayloads.ERROR_INVALID, "Invalid waypoint dimension.", revision);
        }
        if (!SharedWaypoint.inWorld(x, y, z)) {
            return Outcome.error(
                    WaypointPayloads.ERROR_INVALID,
                    "Waypoint coordinates are outside the world.",
                    revision);
        }
        if (waypoints.containsKey(id)) {
            return Outcome.error(
                    WaypointPayloads.ERROR_DUPLICATE,
                    "A shared waypoint with that ID already exists.",
                    revision);
        }
        if (waypoints.size() >= Math.max(0, maxCount)) {
            return Outcome.error(
                    WaypointPayloads.ERROR_LIMIT,
                    "The server has reached its shared waypoint limit.",
                    revision);
        }
        long nextRevision = ++revision;
        SharedWaypoint created =
                new SharedWaypoint(
                        id,
                        rawName,
                        dimension,
                        x,
                        y,
                        z,
                        color,
                        createdAt,
                        ownerId,
                        ownerName,
                        nextRevision);
        waypoints.put(id, created);
        return Outcome.ok(created, nextRevision, true);
    }

    Outcome update(
            @Nullable UUID id,
            @Nullable String rawName,
            @Nullable String rawDimension,
            int x,
            int y,
            int z,
            int color,
            @Nullable UUID actorId,
            boolean operator) {
        if (id == null || actorId == null) {
            return Outcome.error(WaypointPayloads.ERROR_INVALID, "Invalid waypoint ID.", revision);
        }
        SharedWaypoint existing = waypoints.get(id);
        if (existing == null) {
            return Outcome.error(
                    WaypointPayloads.ERROR_NOT_FOUND,
                    "That shared waypoint no longer exists.",
                    revision);
        }
        if (!existing.ownerId().equals(actorId) && !operator) {
            return Outcome.error(
                    WaypointPayloads.ERROR_PERMISSION,
                    "Only the owner or an operator can edit this shared waypoint.",
                    revision);
        }
        String dimension = SharedWaypoint.syncDimensionId(rawDimension);
        if (dimension == null) {
            return Outcome.error(
                    WaypointPayloads.ERROR_INVALID, "Invalid waypoint dimension.", revision);
        }
        if (!SharedWaypoint.inWorld(x, y, z)) {
            return Outcome.error(
                    WaypointPayloads.ERROR_INVALID,
                    "Waypoint coordinates are outside the world.",
                    revision);
        }
        String name = SharedWaypoint.sanitizeName(rawName);
        int opaqueColor = SharedWaypoint.opaqueColor(color);
        if (existing.name().equals(name)
                && existing.dimension().equals(dimension)
                && existing.x() == x
                && existing.y() == y
                && existing.z() == z
                && existing.color() == opaqueColor) {
            return Outcome.ok(existing, revision, false);
        }
        long nextRevision = ++revision;
        SharedWaypoint updated =
                new SharedWaypoint(
                        existing.id(),
                        name,
                        dimension,
                        x,
                        y,
                        z,
                        opaqueColor,
                        existing.createdAt(),
                        existing.ownerId(),
                        existing.ownerName(),
                        nextRevision);
        waypoints.put(id, updated);
        return Outcome.ok(updated, nextRevision, true);
    }

    Outcome delete(@Nullable UUID id, @Nullable UUID actorId, boolean operator) {
        if (id == null || actorId == null) {
            return Outcome.error(WaypointPayloads.ERROR_INVALID, "Invalid waypoint ID.", revision);
        }
        SharedWaypoint existing = waypoints.get(id);
        if (existing == null) {
            return Outcome.error(
                    WaypointPayloads.ERROR_NOT_FOUND,
                    "That shared waypoint no longer exists.",
                    revision);
        }
        if (!existing.ownerId().equals(actorId) && !operator) {
            return Outcome.error(
                    WaypointPayloads.ERROR_PERMISSION,
                    "Only the owner or an operator can delete this shared waypoint.",
                    revision);
        }
        long nextRevision = ++revision;
        waypoints.remove(id);
        return Outcome.ok(existing, nextRevision, true);
    }
}
