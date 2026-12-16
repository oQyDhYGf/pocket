package io.github.oqydhygf.pocket.client.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldSeedsTest {
    @TempDir Path directory;

    @Test
    void theFirstSeedKeepsThePlainKeyAndOthersGetTheirOwn() {
        Path file = directory.resolve("world-seeds.json");
        var seeds = new WorldSeeds(file, message -> {});
        String base = "server:play.example.org:25565";
        assertEquals(base, seeds.key(base, 42), "What was saved before stays with the first");
        assertEquals(base, seeds.key(base, 42));
        String other = seeds.key(base, -7);
        assertNotEquals(base, other, "A world behind the same address keeps its own data");
        assertEquals(other, seeds.key(base, -7));
        assertEquals(
                "singleplayer:/saves/New World", seeds.key("singleplayer:/saves/New World", 9));

        // Remembered by the next session, without the address in the file.
        var later = new WorldSeeds(file, message -> {});
        assertEquals(other, later.key(base, -7));
        assertEquals(base, later.key(base, 42));
        assertFalse(readString(file).contains("example.org"));
    }

    @Test
    void anUnknownSeedNeitherClaimsNorSplits() {
        var seeds = new WorldSeeds(directory.resolve("world-seeds.json"), message -> {});
        assertEquals("realm:1:slot:2", seeds.key("realm:1:slot:2", 0));
        assertEquals("realm:1:slot:2", seeds.key("realm:1:slot:2", 5), "0 claimed nothing");
    }

    @Test
    void aBrokenFileIsKeptAsideAndReported() throws IOException {
        Path file = directory.resolve("world-seeds.json");
        Files.writeString(file, "{not json");
        List<String> warnings = new ArrayList<>();
        var seeds = new WorldSeeds(file, warnings::add);
        assertEquals("server:a:1", seeds.key("server:a:1", 3));
        assertEquals(1, warnings.size());
        try (var files = Files.list(directory)) {
            assertTrue(files.anyMatch(path -> path.getFileName().toString().contains("broken")));
        }
    }

    private static String readString(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
    }
}
