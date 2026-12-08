package io.github.oqydhygf.pocket.client.waypoint;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
