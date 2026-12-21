package io.github.oqydhygf.pocket.waypoint;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SharedWaypointTest {
    @TempDir Path tempDir;

    @Test
    void sanitizesNamesAndOwnerNamesWithoutSplittingSurrogatePairs() {
        assertEquals("Base", SharedWaypoint.sanitizeName("§aB\u0000as\u007Fe\n"));
        assertEquals("Waypoint", SharedWaypoint.sanitizeName("§\t\u0001  "));
        assertEquals("n".repeat(47), SharedWaypoint.sanitizeName("n".repeat(47) + "😀"));
        assertEquals("Steve", SharedWaypoint.sanitizeOwnerName("§6St\u0000eve\n"));
        assertEquals("Unknown", SharedWaypoint.sanitizeOwnerName("   "));
        assertEquals("o".repeat(31), SharedWaypoint.sanitizeOwnerName("o".repeat(31) + "😀"));
    }

    @Test
    void validatesCoordinatesDimensionsUuidsAndHexColors() {
        assertTrue(SharedWaypoint.inWorld(30_000_000, 20_000, -30_000_000));
        assertFalse(SharedWaypoint.inWorld(30_000_001, 0, 0));
        assertFalse(SharedWaypoint.inWorld(0, -20_001, 0));
        assertEquals("minecraft:overworld", SharedWaypoint.dimensionId("overworld"));
        assertNull(SharedWaypoint.dimensionId("minecraft:../bad"));
        assertNull(SharedWaypoint.syncDimensionId("mod:" + "a".repeat(125)));
        assertNotNull(SharedWaypoint.syncDimensionId("mod:" + "a".repeat(124)));

        UUID id = UUID.randomUUID();
        assertEquals(id, SharedWaypoint.parseUuid(id.toString()));
        assertEquals(id, SharedWaypoint.parseUuid(id.toString().toUpperCase()));
        assertNull(SharedWaypoint.parseUuid("1-1-1-1-1"));
        assertNull(SharedWaypoint.parseUuid("not-a-uuid"));
        assertNull(SharedWaypoint.parseUuid(null));

        assertEquals(0xFF12AB34, SharedWaypoint.parseHexColor("#12ab34"));
        assertEquals(0xFF12AB34, SharedWaypoint.parseHexColor("12AB34"));
        assertNull(SharedWaypoint.parseHexColor("-12345"));
        assertNull(SharedWaypoint.parseHexColor("#12345"));
        assertNull(SharedWaypoint.parseHexColor("#1234567"));
        assertNull(SharedWaypoint.parseHexColor("#nothex"));
        assertEquals("#12AB34", SharedWaypoint.formatHexColor(0x0012AB34));
    }

    @Test
    void localJsonPreservesVersion1CompatibilityAndSharedHiddenIds() throws Exception {
        Path file = tempDir.resolve("local.json");
        UUID hiddenId = UUID.randomUUID();
        WaypointJson.LocalEntry entry =
                new WaypointJson.LocalEntry(
                        "local-1",
                        "Home",
                        "minecraft:overworld",
                        10,
                        64,
                        -20,
                        0xFF5AB0F0,
                        true,
                        1234L);
        String text = WaypointJson.writeLocal(List.of(entry), Set.of(hiddenId.toString()));
        Files.writeString(file, text, StandardCharsets.UTF_8);

        List<String> warnings = new ArrayList<>();
        WaypointJson.LoadedLocal loaded = WaypointJson.readLocal(file, warnings::add);
        assertTrue(warnings.isEmpty());
        assertFalse(loaded.keepOriginal());
        assertEquals(List.of(entry), loaded.waypoints());
        assertEquals(Set.of(hiddenId.toString()), loaded.sharedHidden());

        // Legacy version-1 file without sharedHidden loads cleanly with empty hidden set.
        String legacy = WaypointJson.writeLocal(List.of(entry), Set.of());
        assertFalse(legacy.contains("sharedHidden"));
        Files.writeString(file, legacy, StandardCharsets.UTF_8);
        WaypointJson.LoadedLocal legacyLoaded = WaypointJson.readLocal(file, warnings::add);
        assertFalse(legacyLoaded.keepOriginal());
        assertTrue(legacyLoaded.sharedHidden().isEmpty());
    }

    @Test
    void sharedJsonRoundTripsAndFlagsCorruptDuplicatesAndNewerVersion() throws Exception {
        Path file = tempDir.resolve("shared.json");
        UUID id = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        SharedWaypoint wp =
                new SharedWaypoint(
                        id,
                        "Spawn",
                        "minecraft:overworld",
                        0,
                        70,
                        0,
                        0x123456,
                        500L,
                        owner,
                        "Alex",
                        7L);
        Files.writeString(file, WaypointJson.writeShared(7L, List.of(wp)), StandardCharsets.UTF_8);

        List<String> warnings = new ArrayList<>();
        WaypointJson.LoadedShared loaded = WaypointJson.readShared(file, warnings::add);
        assertTrue(warnings.isEmpty());
        assertFalse(loaded.keepOriginal());
        assertEquals(7L, loaded.revision());
        assertEquals(List.of(wp), loaded.waypoints());

        // Duplicate entry picks the higher revision and requests backup.
        String dup =
                """
                {"version": 1, "revision": 5, "waypoints": [
                  {"id": "%s", "name": "Old", "dimension": "minecraft:overworld", "x": 1, "y": 2, "z": 3,
                   "color": "#5AB0F0", "ownerId": "%s", "ownerName": "Alex", "revision": 3},
                  {"id": "%s", "name": "New", "dimension": "minecraft:overworld", "x": 4, "y": 5, "z": 6,
                   "color": "#5AB0F0", "ownerId": "%s", "ownerName": "Alex", "revision": 9},
                  {"id": "bad-uuid", "name": "Bad", "dimension": "minecraft:overworld", "x": 0, "y": 0, "z": 0,
                   "ownerId": "%s", "revision": 10}
                ]}
                """
                        .formatted(id, owner, id, owner, owner);
        Files.writeString(file, dup, StandardCharsets.UTF_8);
        WaypointJson.LoadedShared dupLoaded = WaypointJson.readShared(file, warnings::add);
        assertTrue(dupLoaded.keepOriginal());
        assertEquals(9L, dupLoaded.revision());
        assertEquals(1, dupLoaded.waypoints().size());
        assertEquals("New", dupLoaded.waypoints().getFirst().name());

        // Newer version sets keepOriginal.
        String newer = "{\"version\": 2, \"revision\": 1, \"waypoints\": []}";
        Files.writeString(file, newer, StandardCharsets.UTF_8);
        assertTrue(WaypointJson.readShared(file, warnings::add).keepOriginal());
    }
}
