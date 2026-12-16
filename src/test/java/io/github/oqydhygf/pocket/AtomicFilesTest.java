package io.github.oqydhygf.pocket;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AtomicFilesTest {
    @TempDir Path directory;

    private List<String> files() throws IOException {
        try (Stream<Path> list = Files.list(directory)) {
            return list.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void writesAndReplacesInPlace() throws IOException {
        Path file = directory.resolve("nested").resolve("settings.json");
        AtomicFiles.write(file, out -> out.write("one".getBytes(StandardCharsets.UTF_8)));
        assertEquals("one", Files.readString(file));
        AtomicFiles.write(file, out -> out.write("two".getBytes(StandardCharsets.UTF_8)));
        assertEquals("two", Files.readString(file));
        try (Stream<Path> list = Files.list(file.getParent())) {
            assertEquals(1, list.count(), "No temporary file is left behind");
        }
    }

    @Test
    void failedWriteKeepsTheOriginalAndCleansUp() throws IOException {
        Path file = directory.resolve("tile.umap");
        Files.writeString(file, "original");
        IOException failure =
                assertThrows(
                        IOException.class,
                        () ->
                                AtomicFiles.write(
                                        file,
                                        "tile-",
                                        ".umap.tmp",
                                        out -> {
                                            out.write(1);
                                            throw new IOException("disk full");
                                        }));
        assertEquals("disk full", failure.getMessage());
        assertEquals("original", Files.readString(file));
        assertEquals(List.of("tile.umap"), files());
    }

    @Test
    void temporaryFilesUseTheGivenNames() throws IOException {
        Path file = directory.resolve("dimensions.txt");
        AtomicFiles.write(
                file,
                "dims-",
                ".txt.tmp",
                out -> {
                    try (Stream<Path> list = Files.list(directory)) {
                        String temporary =
                                list.map(path -> path.getFileName().toString())
                                        .filter(name -> !name.equals("dimensions.txt"))
                                        .findFirst()
                                        .orElseThrow();
                        assertTrue(
                                temporary.startsWith("dims-") && temporary.endsWith(".txt.tmp"),
                                temporary);
                    }
                });
        assertEquals(List.of("dimensions.txt"), files());
    }

    @Test
    void contentMayCloseTheStreamItWritesTo() throws IOException {
        Path file = directory.resolve("scan.bin");
        AtomicFiles.write(
                file,
                "scan-",
                ".tmp",
                out -> {
                    try (var wrapped = new java.io.BufferedOutputStream(out)) {
                        wrapped.write("closed early".getBytes(StandardCharsets.UTF_8));
                    }
                });
        assertEquals("closed early", Files.readString(file));
        assertEquals(List.of("scan.bin"), files());
    }

    @Test
    void contentSyncedWritesReplaceInPlaceToo() throws IOException {
        Path file = directory.resolve("tile.umap");
        Files.writeString(file, "old");
        AtomicFiles.writeContentSynced(
                file,
                "tile-",
                ".umap.tmp",
                out -> out.write("new".getBytes(StandardCharsets.UTF_8)));
        assertEquals("new", Files.readString(file));
        assertEquals(List.of("tile.umap"), files());
    }

    @Test
    void unsyncedWritesReplaceInPlaceToo() throws IOException {
        Path file = directory.resolve("tile.umap");
        Files.writeString(file, "old");
        AtomicFiles.writeUnsynced(
                file,
                "tile-",
                ".umap.tmp",
                out -> out.write("new".getBytes(StandardCharsets.UTF_8)));
        assertEquals("new", Files.readString(file));
        assertEquals(List.of("tile.umap"), files());
    }

    @Test
    void replacingAFileKeepsItsPermissions() throws IOException {
        assumeTrue(posix(), "Needs POSIX permissions");
        Path file = directory.resolve("server.json");
        Files.writeString(file, "old");
        for (String mode : List.of("rw-rw-r--", "rw-------", "r--r--r--", "rw-r-----")) {
            Set<PosixFilePermission> permissions = PosixFilePermissions.fromString(mode);
            Files.setPosixFilePermissions(file, permissions);
            AtomicFiles.write(file, out -> out.write(mode.getBytes(StandardCharsets.UTF_8)));
            assertEquals(mode, Files.readString(file));
            assertEquals(permissions, Files.getPosixFilePermissions(file), mode);
        }
        assertEquals(List.of("server.json"), files());
    }

    @Test
    void aNewFileGetsTheUsualPermissions() throws IOException {
        assumeTrue(posix(), "Needs POSIX permissions");
        Path plain = Files.createFile(directory.resolve("plain.json"));
        Path file = directory.resolve("server.json");
        AtomicFiles.write(file, out -> out.write('{'));
        assertEquals(Files.getPosixFilePermissions(plain), Files.getPosixFilePermissions(file));
    }

    private boolean posix() {
        return directory.getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    @Test
    void deletesOnlyStaleTemporariesOfTheGivenNames() throws IOException {
        FileTime old = FileTime.from(Instant.now().minus(Duration.ofHours(1)));
        for (String name : List.of("scan-1.tmp", "other-2.tmp", "scan-3.dat", "scan-.tmp")) {
            Files.setLastModifiedTime(Files.createFile(directory.resolve(name)), old);
        }
        Files.createFile(directory.resolve("scan-4.tmp"));
        Files.setLastModifiedTime(Files.createDirectory(directory.resolve("scan-5.tmp")), old);
        AtomicFiles.deleteStaleTemporaries(directory, "scan-", ".tmp", Duration.ofMinutes(10));
        assertEquals(
                List.of("other-2.tmp", "scan-.tmp", "scan-3.dat", "scan-4.tmp", "scan-5.tmp"),
                files());
        assertDoesNotThrow(
                () ->
                        AtomicFiles.deleteStaleTemporaries(
                                directory.resolve("missing"), "scan-", ".tmp", Duration.ZERO));
    }
}
