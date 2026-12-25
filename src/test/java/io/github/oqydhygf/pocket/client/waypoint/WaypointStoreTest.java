package io.github.oqydhygf.pocket.client.waypoint;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.waypoint.SharedWaypoint;
import io.github.oqydhygf.pocket.waypoint.Waypoint;
import io.github.oqydhygf.pocket.waypoint.WaypointPayloads;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class WaypointStoreTest {
    private static final String WORLD = "server:example.org:25565";

    @TempDir Path root;

    @Test
    void savedWaypointsLoadBack() {
        Waypoint base = Waypoint.create("Base", "minecraft:overworld", 100, 64, -200, 0xFF5AB0F0);
        Waypoint mine = Waypoint.create("Mine", "minecraft:the_nether", -8, 30, 12, 0xFFE5686B);
        WaypointStore store = open();
        store.add(base);
        store.add(mine);
        store.update(mine.withVisible(false).withName("Old mine"));
        store.close();

        List<Waypoint> loaded = open().all();
        assertEquals(List.of(base, mine.withVisible(false).withName("Old mine")), loaded);
    }

    @Test
    void unreadableFileIsBackedUpBeforeItIsReplaced() throws Exception {
        Path file = write("{ \"waypoints\": [ broken");

        WaypointStore store = open();
        assertTrue(store.all().isEmpty());
        store.add(Waypoint.create("New", "minecraft:overworld", 1, 2, 3, 0));
        store.close();

        assertEquals(List.of("{ \"waypoints\": [ broken"), backups(file));
        assertEquals(1, open().all().size());
    }

    @Test
    void invalidEntriesAreSkippedAndTheOriginalKept() throws Exception {
        String text =
                """
                {"version": 1, "waypoints": [
                  {"id": "a", "name": "Good", "dimension": "minecraft:overworld", "x": 1, "y": 2, "z": 3,
                   "color": "#5AB0F0"},
                  {"id": "b", "name": "No x", "dimension": "minecraft:overworld", "y": 2, "z": 3},
                  {"id": "c", "name": "Bad color", "dimension": "minecraft:overworld", "x": 1, "y": 2,
                   "z": 3, "color": "#nothex"},
                  {"id": "d", "name": "Bad dimension", "dimension": "minecraft:overworld run kick @a",
                   "x": 1, "y": 2, "z": 3},
                  {"id": "e", "name": "Too far", "dimension": "minecraft:overworld", "x": 99999999,
                   "y": 2, "z": 3},
                  "not a waypoint"
                ]}
                """;
        Path file = write(text);

        WaypointStore store = open();
        assertEquals(List.of("Good"), store.all().stream().map(Waypoint::name).toList());
        assertEquals(0xFF5AB0F0, store.all().getFirst().color());
        store.add(Waypoint.create("New", "minecraft:overworld", 4, 5, 6, 0));
        store.close();

        assertEquals(List.of(text), backups(file));
        assertEquals(2, open().all().size());
    }

    @Test
    void newerVersionIsBackedUpBeforeItIsReplaced() throws Exception {
        String text =
                """
                {"version": 2, "waypoints": [
                  {"id": "a", "name": "Future", "dimension": "minecraft:overworld", "x": 1, "y": 2,
                   "z": 3, "icon": "star"}
                ]}
                """;
        Path file = write(text);

        WaypointStore store = open();
        assertEquals(List.of("Future"), store.all().stream().map(Waypoint::name).toList());
        store.add(Waypoint.create("New", "minecraft:overworld", 4, 5, 6, 0));
        store.close();

        assertEquals(List.of(text), backups(file));
        assertTrue(Files.readString(file).contains("\"version\": 1"));
    }

    @Test
    void readableCurrentFileIsNotBackedUp() throws Exception {
        WaypointStore store = open();
        store.add(Waypoint.create("Base", "minecraft:overworld", 1, 2, 3, 0));
        store.close();
        WaypointStore again = open();
        again.add(Waypoint.create("Other", "minecraft:overworld", 4, 5, 6, 0));
        again.close();
        assertTrue(backups(again.file(WORLD)).isEmpty());
    }

    @Test
    void dimensionsAndWorldsAreSeparate() {
        WaypointStore store = open();
        Waypoint overworld = Waypoint.create("Base", "minecraft:overworld", 1, 64, 1, 0);
        Waypoint nether = Waypoint.create("Base", "minecraft:the_nether", 1, 64, 1, 0);
        store.add(overworld);
        assertSame(nether, store.add(nether), "The same spot in another dimension is another one");
        assertEquals(List.of(overworld), store.inDimension("minecraft:overworld"));
        assertEquals(List.of(nether), store.inDimension("minecraft:the_nether"));
        assertTrue(store.inDimension("minecraft:the_end").isEmpty());
        assertEquals(
                List.of(nether, overworld),
                store.sorted("minecraft:the_nether", 0, 64, 0),
                "The current dimension's waypoints come first");

        store.open("server:other.example.org:25565");
        assertTrue(store.all().isEmpty(), "Another server has its own waypoints");
        store.add(Waypoint.create("Elsewhere", "minecraft:overworld", 9, 9, 9, 0));
        store.close();

        assertEquals(List.of(overworld, nether), open().all());
    }

    @Test
    void defaultNamesSkipTakenOnes() {
        WaypointStore store = open();
        assertEquals("Waypoint 1", store.nextName());
        store.add(Waypoint.create("Waypoint 2", "minecraft:overworld", 0, 0, 0, 0));
        assertEquals("Waypoint 3", store.nextName());

        // A shared waypoint stands in for the local one with its ID, whose name stays taken.
        String id = store.personal().getFirst().id();
        store.applySharedAccess(new WaypointPayloads.Access(true, 16, false));
        store.applySharedSnapshot(0L, List.of());
        assertTrue(
                store.applySharedUpsert(
                        new SharedWaypoint(
                                UUID.fromString(id),
                                "Shared",
                                "minecraft:overworld",
                                0,
                                0,
                                0,
                                0xFF5AB0F0,
                                10L,
                                UUID.randomUUID(),
                                "Me",
                                1L)));
        assertEquals("Waypoint 3", store.nextName());
        store.close();
    }

    @Test
    void switchingBackReadsTheSaveQueuedBeforeIt() {
        WaypointStore store = open();
        Waypoint base = Waypoint.create("Base", "minecraft:overworld", 1, 2, 3, 0);
        store.add(base);
        store.open("server:other.example.org:25565");
        store.open(WORLD);
        assertFalse(store.ready(), "The file is read off the client thread");
        store.awaitLoaded();
        assertTrue(store.ready());
        assertEquals(List.of(base), store.all());
        store.close();
    }

    @Test
    void waypointsAddedWhileLoadingAreKept() throws Exception {
        WaypointStore first = open();
        Waypoint saved = Waypoint.create("Saved", "minecraft:overworld", 1, 2, 3, 0);
        first.add(saved);
        first.close();

        WaypointStore store = new WaypointStore(root);
        store.open(WORLD);
        Waypoint linked = Waypoint.create("Linked", "minecraft:overworld", 4, 5, 6, 0);
        store.add(linked);
        store.awaitLoaded();
        assertEquals(List.of(saved, linked), store.all());
        store.close();

        assertEquals(List.of(saved, linked), open().all());
    }

    @Test
    void editsMadeWhileLoadingSurviveSwitchingWorlds() {
        WaypointStore first = open();
        Waypoint saved = Waypoint.create("Saved", "minecraft:overworld", 1, 2, 3, 0);
        first.add(saved);
        first.close();

        WaypointStore store = new WaypointStore(root);
        store.open(WORLD);
        Waypoint linked = Waypoint.create("Linked", "minecraft:overworld", 4, 5, 6, 0);
        store.add(linked);
        String shared = UUID.randomUUID().toString();
        store.setSharedVisible(shared, false);
        store.open("server:other.example.org:25565");
        store.awaitLoaded();
        assertTrue(store.all().isEmpty(), "The other world does not get them");
        store.close();

        WaypointStore again = open();
        assertEquals(List.of(saved, linked), again.all());
        assertTrue(again.isSharedHidden(shared));
    }

    @Test
    void sharedWaypointsStaySeparateAndLocalVisibilityPersists() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID sharedId = UUID.randomUUID();
        SharedWaypoint shared =
                new SharedWaypoint(
                        sharedId,
                        "Shared Hub",
                        "minecraft:overworld",
                        50,
                        70,
                        -50,
                        0xFF7DD08F,
                        1000L,
                        owner,
                        "Alex",
                        1L);

        WaypointStore store = open();
        Waypoint local = Waypoint.create("Local", "minecraft:overworld", 1, 64, 1, 0xFF5AB0F0);
        store.add(local);
        store.applySharedAccess(new WaypointPayloads.Access(true, 16, false));
        store.applySharedSnapshot(1L, List.of(shared));

        // Exposed via existing lookup/query methods, never added to personal list or file.
        assertEquals(2, store.all().size());
        assertEquals(1, store.personal().size());
        assertTrue(store.byId(sharedId.toString()).isPresent());
        assertEquals(2, store.inDimension("minecraft:overworld").size());
        assertEquals(2, store.sorted("minecraft:overworld", 0, 64, 0).size());
        assertTrue(store.canEditShared(sharedId.toString(), owner));
        assertFalse(store.canEditShared(sharedId.toString(), other));

        // Updating a shared waypoint only changes local visibility.
        Waypoint hidden = store.byId(sharedId.toString()).orElseThrow().withVisible(false);
        store.update(hidden);
        assertTrue(store.inDimension("minecraft:the_nether").isEmpty());
        assertTrue(store.inDimension("minecraft:overworld").contains(hidden));
        assertFalse(store.byId(sharedId.toString()).orElseThrow().visible());
        assertTrue(store.isSharedHidden(sharedId.toString()));
        // Personal remove never drops a shared waypoint.
        store.remove(sharedId.toString());
        assertTrue(store.isShared(sharedId.toString()));

        // Stale revisions are ignored; newer revisions apply while keeping local visibility hidden.
        SharedWaypoint stale =
                new SharedWaypoint(
                        sharedId,
                        "Stale",
                        "minecraft:overworld",
                        50,
                        70,
                        -50,
                        0xFF7DD08F,
                        1000L,
                        owner,
                        "Alex",
                        1L);
        assertFalse(store.applySharedUpsert(stale));
        SharedWaypoint updated =
                new SharedWaypoint(
                        sharedId,
                        "Updated Hub",
                        "minecraft:the_nether",
                        5,
                        70,
                        -5,
                        0xFF7DD08F,
                        1000L,
                        owner,
                        "Alex",
                        2L);
        assertTrue(store.applySharedUpsert(updated));
        assertFalse(store.inDimension("minecraft:overworld").contains(hidden));
        assertEquals("Updated Hub", store.byId(sharedId.toString()).orElseThrow().name());
        assertFalse(store.byId(sharedId.toString()).orElseThrow().visible());

        // Revoking access clears shared entries while keeping local hide preference.
        store.applySharedAccess(WaypointPayloads.Access.NONE);
        assertTrue(store.sharedAll().isEmpty());
        assertEquals(List.of(local), store.all());
        assertTrue(store.isSharedHidden(sharedId.toString()));
        store.close();

        String savedJson = Files.readString(store.file(WORLD));
        assertFalse(
                savedJson.contains("Updated Hub"), "Shared waypoint must never be saved locally");
        assertTrue(savedJson.contains(sharedId.toString()), "Local hide override must persist");

        // Reconnecting and loading the file keeps the local hide override.
        WaypointStore reopened = open();
        assertEquals(List.of(local), reopened.all());
        assertTrue(reopened.isSharedHidden(sharedId.toString()));
        reopened.applySharedAccess(new WaypointPayloads.Access(true, 16, true));
        reopened.applySharedSnapshot(2L, List.of(updated));
        assertFalse(reopened.byId(sharedId.toString()).orElseThrow().visible());
        assertTrue(reopened.canEditShared(sharedId.toString(), other), "Operator can edit others");
        assertFalse(reopened.applySharedRemove(2L, sharedId), "Stale remove revision ignored");
        assertTrue(reopened.applySharedRemove(3L, sharedId));
        assertTrue(reopened.sharedAll().isEmpty());
        reopened.close();
    }

    @Test
    void loginSharedSnapshotSurvivesInitialWorldOpenAndClearsOnSwitch() {
        UUID owner = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        SharedWaypoint shared =
                new SharedWaypoint(
                        id,
                        "Spawn",
                        "minecraft:overworld",
                        0,
                        64,
                        0,
                        0xFFE5686B,
                        1L,
                        owner,
                        "Alex",
                        1L);
        WaypointStore store = new WaypointStore(root);
        // Packets arrive before synchronize() calls open(worldKey).
        store.applySharedAccess(new WaypointPayloads.Access(true, 16, false));
        store.applySharedSnapshot(1L, List.of(shared));
        store.open(WORLD);
        store.awaitLoaded();
        assertTrue(store.isShared(id.toString()));

        // Direct switch to another world clears shared waypoints.
        store.open("server:other.example.org:25565");
        assertTrue(store.sharedAll().isEmpty());
        assertFalse(store.serverSharedAllowed());
        store.close();
    }

    @Test
    void promoteLocalToSharedRemovesDuplicateWithoutLosingHiddenState() {
        UUID id = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        WaypointStore store = open();
        Waypoint local =
                new Waypoint(
                        id.toString(),
                        "Base",
                        "minecraft:overworld",
                        1,
                        2,
                        3,
                        0xFF5AB0F0,
                        false,
                        10L);
        store.add(local);
        store.setSharedVisible(id.toString(), false);
        store.applySharedAccess(new WaypointPayloads.Access(true, 16, false));
        store.applySharedSnapshot(0L, List.of());
        SharedWaypoint shared =
                new SharedWaypoint(
                        id,
                        "Base",
                        "minecraft:overworld",
                        1,
                        2,
                        3,
                        0xFF5AB0F0,
                        10L,
                        owner,
                        "Me",
                        1L);
        assertTrue(store.applySharedUpsert(shared));
        store.promoteLocalToShared(id.toString());
        assertEquals(1, store.all().size());
        assertTrue(store.personal().isEmpty());
        assertFalse(store.byId(id.toString()).orElseThrow().visible());
        store.close();
    }

    @Test
    void sharedVisibilityToggledWhileLoadingIsKept() {
        UUID id = UUID.randomUUID();
        WaypointStore first = open();
        first.add(Waypoint.create("Saved", "minecraft:overworld", 1, 2, 3, 0));
        first.close();

        WaypointStore store = new WaypointStore(root);
        store.open(WORLD);
        store.setSharedVisible(id.toString(), false);
        store.awaitLoaded();
        assertTrue(store.isSharedHidden(id.toString()));
        store.close();

        assertTrue(open().isSharedHidden(id.toString()));
    }

    private WaypointStore open() {
        WaypointStore store = new WaypointStore(root);
        store.open(WORLD);
        store.awaitLoaded();
        return store;
    }

    private Path write(String text) throws Exception {
        WaypointStore probe = new WaypointStore(root);
        Path file = probe.file(WORLD);
        probe.close();
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    private static List<String> backups(Path file) throws Exception {
        String prefix = file.getFileName() + ".broken-";
        try (var files = Files.list(file.getParent())) {
            return files.filter(path -> path.getFileName().toString().startsWith(prefix))
                    .map(
                            path -> {
                                try {
                                    return Files.readString(path);
                                } catch (IOException exception) {
                                    throw new UncheckedIOException(exception);
                                }
                            })
                    .toList();
        }
    }
}
