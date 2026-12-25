package io.github.oqydhygf.pocket.waypoint;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SharedWaypointRegistryTest {
    @TempDir Path tempDir;

    @Test
    void enforcesOwnerAndOperatorPermissionsAndMonotonicRevisions() {
        SharedWaypointRegistry registry = new SharedWaypointRegistry();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID op = UUID.randomUUID();
        UUID wpId = UUID.randomUUID();

        var created =
                registry.create(
                        wpId,
                        "§cBase\u0000",
                        "overworld",
                        10,
                        64,
                        -10,
                        0x123456,
                        owner,
                        "§aOwner\n",
                        100L,
                        10);
        assertTrue(created.ok());
        assertTrue(created.changed());
        assertEquals(1L, created.revision());
        assertEquals("Base", created.waypoint().name());
        assertEquals("minecraft:overworld", created.waypoint().dimension());
        assertEquals(0xFF123456, created.waypoint().color());
        assertEquals("Owner", created.waypoint().ownerName());

        // Non-owner cannot update or delete.
        var deniedUpdate =
                registry.update(wpId, "Stolen", "overworld", 0, 64, 0, 0xFFFFFF, other, false);
        assertFalse(deniedUpdate.ok());
        assertEquals(WaypointPayloads.ERROR_PERMISSION, deniedUpdate.errorReason());
        var deniedDelete = registry.delete(wpId, other, false);
        assertFalse(deniedDelete.ok());
        assertEquals(WaypointPayloads.ERROR_PERMISSION, deniedDelete.errorReason());
        assertEquals(1L, registry.revision());

        // No-op update does not bump revision.
        var noop =
                registry.update(
                        wpId, "Base", "minecraft:overworld", 10, 64, -10, 0x123456, owner, false);
        assertTrue(noop.ok());
        assertFalse(noop.changed());
        assertEquals(1L, registry.revision());

        // Owner can update; owner metadata and createdAt stay preserved.
        var updated =
                registry.update(wpId, "New Base", "the_nether", 2, 70, 3, 0x654321, owner, false);
        assertTrue(updated.ok());
        assertTrue(updated.changed());
        assertEquals(2L, updated.revision());
        assertEquals(owner, updated.waypoint().ownerId());
        assertEquals("Owner", updated.waypoint().ownerName());
        assertEquals(100L, updated.waypoint().createdAt());
        assertEquals("minecraft:the_nether", updated.waypoint().dimension());

        // Operator can update and delete someone else's waypoint.
        var opUpdate =
                registry.update(wpId, "Admin Base", "the_nether", 2, 70, 3, 0x654321, op, true);
        assertTrue(opUpdate.ok());
        assertEquals(3L, opUpdate.revision());
        assertEquals(owner, opUpdate.waypoint().ownerId());

        var opDelete = registry.delete(wpId, op, true);
        assertTrue(opDelete.ok());
        assertTrue(opDelete.changed());
        assertEquals(4L, opDelete.revision());
        assertEquals(0, registry.all().size());

        // Deleting again returns NOT_FOUND without bumping revision.
        var missing = registry.delete(wpId, op, true);
        assertFalse(missing.ok());
        assertEquals(WaypointPayloads.ERROR_NOT_FOUND, missing.errorReason());
        assertEquals(4L, registry.revision());
    }

    @Test
    void enforcesMaxSharedWaypointsAndRejectsInvalidOrDuplicateEntries() {
        SharedWaypointRegistry registry = new SharedWaypointRegistry();
        UUID owner = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();

        assertTrue(registry.create(first, "One", "overworld", 0, 64, 0, 0, owner, "A", 1L, 2).ok());
        var duplicate = registry.create(first, "Dup", "overworld", 1, 64, 1, 0, owner, "A", 2L, 2);
        assertFalse(duplicate.ok());
        assertEquals(WaypointPayloads.ERROR_DUPLICATE, duplicate.errorReason());

        assertFalse(
                registry.create(
                                second,
                                "BadDim",
                                "minecraft:../oops",
                                0,
                                64,
                                0,
                                0,
                                owner,
                                "A",
                                2L,
                                2)
                        .ok());
        assertFalse(
                registry.create(second, "Far", "overworld", 30_000_001, 64, 0, 0, owner, "A", 2L, 2)
                        .ok());

        assertTrue(
                registry.create(second, "Two", "overworld", 5, 64, 5, 0, owner, "A", 2L, 2).ok());
        var capped = registry.create(third, "Three", "overworld", 9, 64, 9, 0, owner, "A", 3L, 2);
        assertFalse(capped.ok());
        assertEquals(WaypointPayloads.ERROR_LIMIT, capped.errorReason());

        // Lowering maxCount keeps existing waypoints editable and deletable while blocking creates.
        assertTrue(
                registry.update(first, "One Edited", "overworld", 0, 64, 0, 0, owner, false).ok());
        assertFalse(
                registry.create(third, "Three", "overworld", 9, 64, 9, 0, owner, "A", 3L, 1).ok());
        assertTrue(registry.delete(second, owner, false).ok());
    }

    @Test
    void persistsToDiskAndBacksUpCorruptFile() throws Exception {
        Path file = tempDir.resolve("data").resolve("pocket-shared-waypoints.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{ broken", StandardCharsets.UTF_8);

        List<String> warnings = new ArrayList<>();
        SharedWaypointRegistry registry = new SharedWaypointRegistry();
        registry.load(file, warnings::add);
        assertEquals(0, registry.all().size());

        UUID owner = UUID.randomUUID();
        UUID wpId = UUID.randomUUID();
        registry.create(wpId, "Hub", "overworld", 10, 65, 20, 0xFF5AB0F0, owner, "Alex", 42L, 16);
        assertTrue(
                registry.saveJson(
                        file,
                        WaypointJson.writeShared(registry.revision(), registry.all()),
                        warnings::add));

        try (var files = Files.list(file.getParent())) {
            List<Path> backups =
                    files.filter(
                                    p ->
                                            p.getFileName()
                                                    .toString()
                                                    .startsWith(
                                                            "pocket-shared-waypoints.json.broken-"))
                            .toList();
            assertEquals(1, backups.size());
            assertEquals("{ broken", Files.readString(backups.getFirst()));
        }

        SharedWaypointRegistry reloaded = new SharedWaypointRegistry();
        reloaded.load(file, warnings::add);
        assertEquals(1L, reloaded.revision());
        assertEquals(1, reloaded.all().size());
        assertEquals("Hub", reloaded.all().getFirst().name());
    }
}
