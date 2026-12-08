package io.github.oqydhygf.pocket;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BrokenFileBackupTest {
    @TempDir Path directory;

    @Test
    void eachUnreadableVersionIsBackedUpOnce() throws Exception {
        Path file = directory.resolve("pocket.json");
        Files.writeString(file, "{ broken");
        BrokenFileBackup.copy(file);
        BrokenFileBackup.copy(file);
        assertEquals(1, backups());
        Files.writeString(file, "{ broken differently");
        BrokenFileBackup.copy(file);
        BrokenFileBackup.copy(file);
        assertEquals(2, backups());
    }

    private long backups() throws Exception {
        try (var files = Files.list(directory)) {
            return files.filter(
                            path -> path.getFileName().toString().startsWith("pocket.json.broken-"))
                    .count();
        }
    }
}
