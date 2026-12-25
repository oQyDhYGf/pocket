package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapStorageTest {
    @TempDir Path root;

    private Path world(String key) throws IOException {
        Path world = MapTileStore.worldDirectory(root, key);
        Files.createDirectories(world.resolve("minecraft__overworld").resolve("lod1"));
        Files.write(world.resolve("dimensions.txt"), new byte[10]);
        Files.write(world.resolve("minecraft__overworld").resolve("t.0.0.umap"), new byte[300]);
        Files.write(
                world.resolve("minecraft__overworld").resolve("lod1").resolve("t.0.0.ulod"),
                new byte[42]);
        return world;
    }

    @Test
    void measuresEveryFileOfTheWorld() throws IOException {
        Path world = world("one");
        world("two");
        assertEquals(new MapTileStore.DiskUsage(352, 3), MapTileStore.diskUsage(world));
    }

    @Test
    void aWorldWithoutAMapTakesNothing() throws IOException {
        assertEquals(
                MapTileStore.DiskUsage.NONE,
                MapTileStore.diskUsage(MapTileStore.worldDirectory(root, "never")));
    }

    @Test
    void deletingAWorldKeepsTheOthers() throws IOException {
        Path one = world("one");
        Path two = world("two");
        List<String> warnings = new ArrayList<>();
        assertEquals(0, MapTileStore.deleteWorld(one, warnings::add));
        assertFalse(Files.exists(one));
        assertEquals(List.of(), warnings);
        assertEquals(new MapTileStore.DiskUsage(352, 3), MapTileStore.diskUsage(two));
        assertEquals(0, MapTileStore.deleteWorld(one, warnings::add), "Nothing left to delete");
    }

    @Test
    void deletingFollowsNoLinks() throws IOException {
        Path outside = Files.createDirectories(root.resolve("outside"));
        Path kept = Files.write(outside.resolve("keep.txt"), new byte[5]);
        Path world = world("linked");
        try {
            Files.createSymbolicLink(world.resolve("link"), outside);
        } catch (UnsupportedOperationException | IOException exception) {
            Assumptions.abort("No symbolic links here");
        }
        assertEquals(0, MapTileStore.deleteWorld(world, ignored -> {}));
        assertFalse(Files.exists(world));
        assertTrue(Files.exists(kept), "A linked folder's files are not the world's");
    }
}
