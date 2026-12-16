package io.github.oqydhygf.pocket.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScanStoreTest {
    @TempDir Path directory;

    @Test
    void failedScanBackupIsPreservedAndRetriedAfterDirectoryRecovery() throws Exception {
        Path scans = Files.createDirectory(directory.resolve("protected-scans"));
        var permissions = Files.getPosixFilePermissions(scans);
        try (var store = new ScanStore(scans, message -> {})) {
            save(store, "world", Map.of());
            assertTrue(store.flush());
            Path original;
            try (var files = Files.list(scans)) {
                original = files.findFirst().orElseThrow();
            }
            Files.writeString(original, "broken scan data");
            try {
                Files.setPosixFilePermissions(
                        scans,
                        Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE));
                org.junit.jupiter.api.Assumptions.assumeFalse(
                        Files.isWritable(scans),
                        "Requires directory permissions enforced for the test user");
                assertTrue(load(store, "world").isEmpty());
                BitSet marks = new BitSet();
                marks.set(7);
                save(store, "world", Map.of("overworld", Map.of(42L, marks)));
                assertFalse(store.flush());
                assertEquals("broken scan data", Files.readString(original));
            } finally {
                Files.setPosixFilePermissions(scans, permissions);
            }
            assertTrue(store.flush());
            assertTrue(load(store, "world").get("overworld").get(42L).get(7));
            try (var files = Files.list(scans)) {
                var backup =
                        files.filter(path -> path.getFileName().toString().contains(".broken-"))
                                .findFirst()
                                .orElseThrow();
                assertEquals("broken scan data", Files.readString(backup));
            }
        } finally {
            Files.setPosixFilePermissions(scans, permissions);
        }
    }

    @Test
    void failedWriteIsRetainedAcrossWorldChangesAndRetriedWithoutNewEdits() throws Exception {
        Path blocked = directory.resolve("scans");
        Files.writeString(blocked, "not a directory");
        BitSet marks = new BitSet();
        marks.set(7);
        try (ScanStore store = new ScanStore(blocked, message -> {})) {
            var save = save(store, "world", Map.of("overworld", Map.of(42L, marks)));
            assertFalse(store.flush());
            assertEquals(ScanStore.SaveStatus.FAILED, save.status());
            assertTrue(
                    store.loadStateAsync("world").get().marks().get("overworld").get(42L).get(7));
            save(store, "another world", Map.of());
            assertFalse(store.flush());
            Files.delete(blocked);
            assertTrue(store.flush());
            assertEquals(ScanStore.SaveStatus.COMMITTED, save.status());
        }
        try (ScanStore reloaded = new ScanStore(blocked, message -> fail(message))) {
            assertTrue(load(reloaded, "world").get("overworld").get(42L).get(7));
        }
    }

    @Test
    void failedClearOverridesTheOlderDiskSnapshotUntilItCanBeCommitted() throws Exception {
        Path scans = directory.resolve("scans"), old = directory.resolve("old-scans");
        BitSet marks = new BitSet();
        marks.set(7);
        try (ScanStore store = new ScanStore(scans, message -> {})) {
            save(store, "world", Map.of("overworld", Map.of(42L, marks)));
            assertTrue(store.flush());
            Files.move(scans, old);
            Files.writeString(scans, "blocked");
            var clear = save(store, "world", Map.of());
            assertFalse(store.flush());
            assertTrue(load(store, "world").isEmpty());
            Files.delete(scans);
            Files.move(old, scans);
            assertTrue(store.flush());
            assertEquals(ScanStore.SaveStatus.COMMITTED, clear.status());
            assertTrue(load(store, "world").isEmpty());
        }
    }

    @Test
    void coalescesQueuedSnapshotsAndDoesNotBlockReadsForAnotherWorld() throws Exception {
        var writer = Executors.newSingleThreadExecutor();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        writer.submit(
                () -> {
                    entered.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                    }
                });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        try (ScanStore store = new ScanStore(directory, message -> fail(message), writer)) {
            try {
                var first = save(store, "world", Map.of());
                for (int i = 0; i < 100; i++) save(store, "world", Map.of());
                var last = save(store, "world", Map.of());
                assertEquals(1, store.pendingWorlds());
                assertEquals(ScanStore.SaveStatus.SUPERSEDED, first.status());
                assertTrue(
                        store.loadStateAsync("other").get(5, TimeUnit.SECONDS).marks().isEmpty());
                release.countDown();
                assertTrue(store.flush());
                assertEquals(ScanStore.SaveStatus.COMMITTED, last.status());
            } finally {
                release.countDown();
            }
        } finally {
            release.countDown();
            writer.shutdownNow();
        }
    }

    @Test
    void anOlderCommittedSnapshotCannotAcknowledgeNewerMutations() {
        try (ScanStore store = new ScanStore(directory, message -> fail(message))) {
            ScanPersistence persistence = new ScanPersistence();
            assertEquals(ScanPersistence.Status.SAVED, persistence.status());
            persistence.changed();
            assertEquals(ScanPersistence.Status.UNSAVED, persistence.status());
            persistence.save(store, "world", emptySnapshot());
            persistence.changed();
            assertTrue(store.flush());
            assertTrue(persistence.dirty());
            assertTrue(persistence.needsSave());
            assertEquals(ScanPersistence.Status.UNSAVED, persistence.status());
            persistence.save(store, "world", emptySnapshot());
            assertTrue(store.flush());
            assertFalse(persistence.dirty());
            assertEquals(ScanPersistence.Status.SAVED, persistence.status());
        }
    }

    @Test
    void scanProgressWaitsForTheSlowerAutosave() {
        try (ScanStore store = new ScanStore(directory, message -> fail(message))) {
            ScanPersistence persistence = new ScanPersistence();
            persistence.progressed();
            assertFalse(persistence.wantsSave(true, false), "Progress skips the regular autosave");
            assertTrue(persistence.wantsSave(false, true));
            assertEquals(ScanPersistence.Status.UNSAVED, persistence.status());

            // Any other change makes the next regular autosave save, progress included.
            persistence.changed();
            persistence.progressed();
            assertTrue(persistence.wantsSave(true, false));
            assertFalse(persistence.wantsSave(false, false));
            persistence.save(store, "world", emptySnapshot());
            assertFalse(persistence.wantsSave(true, true));

            persistence.progressed();
            assertFalse(persistence.wantsSave(true, false));
            persistence.requestSave();
            assertTrue(persistence.wantsSave(false, false), "A requested save is not delayed");
        }
    }

    @Test
    void savesDetachedSnapshotsAndSeparatesWorldsAndDimensions() {
        BitSet sparse = new BitSet(4096);
        sparse.set(0);
        sparse.set(4095);
        BitSet dense = new BitSet(4096);
        dense.set(0, 4096);
        Map<String, Map<Long, BitSet>> marks = new HashMap<>();
        marks.put("minecraft:overworld", new HashMap<>(Map.of(-112L, sparse)));
        marks.put("minecraft:the_nether", new HashMap<>(Map.of(112L, dense)));
        try (ScanStore store = new ScanStore(directory, failMessage -> fail(failMessage))) {
            save(store, "server:example.org:25565", marks);
            sparse.clear();
            marks.clear();
            save(
                    store,
                    "singleplayer:/saves/Example",
                    Map.of("minecraft:overworld", Map.of(77L, dense)));
            store.flush();
        }
        try (ScanStore reloaded = new ScanStore(directory, failMessage -> fail(failMessage))) {
            var saved = load(reloaded, "server:example.org:25565");
            assertEquals(2, saved.get("minecraft:overworld").get(-112L).cardinality());
            assertEquals(4096, saved.get("minecraft:the_nether").get(112L).cardinality());
            assertTrue(load(reloaded, "server:other.org:25565").isEmpty());
            assertEquals(
                    Set.of(77L),
                    load(reloaded, "singleplayer:/saves/Example")
                            .get("minecraft:overworld")
                            .keySet());
            save(reloaded, "server:example.org:25565", Map.of());
            reloaded.flush();
            assertTrue(load(reloaded, "server:example.org:25565").isEmpty());
            assertFalse(load(reloaded, "singleplayer:/saves/Example").isEmpty());
        }
    }

    @Test
    void malformedFilesAreBackedUpBeforeReplacement() throws Exception {
        List<String> warnings = new ArrayList<>();
        try (ScanStore store = new ScanStore(directory, warnings::add)) {
            save(store, "world", Map.of());
            store.flush();
            Path file;
            try (var files = Files.list(directory)) {
                file = files.findFirst().orElseThrow();
            }
            Files.writeString(file, "broken data");
            assertTrue(load(store, "world").isEmpty());
            assertFalse(warnings.isEmpty());
            try (var files = Files.list(directory)) {
                Path backup =
                        files.filter(path -> path.toString().contains(".broken-"))
                                .findFirst()
                                .orElseThrow();
                assertEquals("broken data", Files.readString(backup));
            }
            save(store, "world", Map.of());
            store.flush();
            assertTrue(load(store, "world").isEmpty());
        }
    }

    @Test
    void persistsBlockTypesQueriesAndDeferredAreasAsDetachedSnapshots() {
        Map<String, Integer> colors =
                new HashMap<>(
                        Map.of(
                                "minecraft:diamond_ore", 0x80123ABC,
                                "minecraft:emerald_ore", 0x0055FF55));
        BitSet marks = new BitSet();
        marks.set(3);
        marks.set(4);
        BitSet diamond = new BitSet();
        diamond.set(3);
        BitSet emerald = new BitSet();
        emerald.set(4);
        Set<String> queried =
                new HashSet<>(
                        Set.of(
                                "minecraft:diamond_ore",
                                "minecraft:emerald_ore",
                                "minecraft:iron_ore"));
        var area =
                new ScanStore.PendingArea(
                        "minecraft:overworld",
                        List.of("minecraft:diamond_ore"),
                        0,
                        30,
                        0,
                        64,
                        30,
                        0,
                        Set.of(0L),
                        Set.of());
        try (ScanStore store = new ScanStore(directory, message -> fail(message))) {
            store.save(
                    "world",
                    new ScanStore.State(
                            Map.of("minecraft:overworld", Map.of(12L, marks)),
                            Map.of(
                                    "minecraft:overworld",
                                    Map.of(
                                            12L,
                                            Map.of(
                                                    "minecraft:diamond_ore",
                                                    diamond,
                                                    "minecraft:emerald_ore",
                                                    emerald))),
                            Map.of("minecraft:overworld", queried),
                            List.of(area),
                            Map.of("minecraft:overworld", colors),
                            Map.of(),
                            Map.of()));
            marks.clear();
            diamond.clear();
            emerald.clear();
            queried.clear();
            colors.clear();
            store.flush();
        }
        try (ScanStore store = new ScanStore(directory, message -> fail(message))) {
            var state = store.loadState("world");
            assertEquals(2, state.marks().get("minecraft:overworld").get(12L).cardinality());
            assertTrue(
                    state.types()
                            .get("minecraft:overworld")
                            .get(12L)
                            .get("minecraft:diamond_ore")
                            .get(3));
            assertTrue(
                    state.types()
                            .get("minecraft:overworld")
                            .get(12L)
                            .get("minecraft:emerald_ore")
                            .get(4));
            assertEquals(3, state.queried().get("minecraft:overworld").size());
            assertEquals(List.of(area), state.pending());
            assertEquals(
                    Map.of(
                            "minecraft:diamond_ore",
                            0x80123ABC,
                            "minecraft:emerald_ore",
                            0x0055FF55),
                    state.colors().get("minecraft:overworld"));
            state.colors().get("minecraft:overworld").clear();
            assertEquals(
                    0x80123ABC,
                    store.loadState("world")
                            .colors()
                            .get("minecraft:overworld")
                            .get("minecraft:diamond_ore"));
            save(store, "world", Map.of());
            store.flush();
            assertTrue(store.loadState("world").marks().isEmpty());
            assertTrue(store.loadState("world").pending().isEmpty());
            assertTrue(store.loadState("world").queried().isEmpty());
            assertTrue(store.loadState("world").colors().isEmpty());
        }
    }

    @Test
    void openingDeletesTheTemporariesOfInterruptedSaves() throws Exception {
        Path stale = Files.createFile(directory.resolve("scan-1.tmp"));
        Files.setLastModifiedTime(stale, FileTime.from(Instant.now().minus(Duration.ofHours(1))));
        Path recent = Files.createFile(directory.resolve("scan-2.tmp"));
        try (ScanStore store = new ScanStore(directory, message -> fail(message))) {
            save(store, "world", Map.of());
            assertTrue(store.flush());
        }
        assertFalse(Files.exists(stale), "A temporary left by a crash must be deleted");
        assertTrue(Files.exists(recent), "A temporary that may be written now must be kept");
    }

    private static ScanStore.SaveHandle save(
            ScanStore store, String world, Map<String, Map<Long, BitSet>> marks) {
        ScanStore.State state = ScanStore.State.empty();
        state.marks().putAll(marks);
        return store.save(world, state);
    }

    private static Map<String, Map<Long, BitSet>> load(ScanStore store, String world) {
        return store.loadState(world).marks();
    }

    private static ScanSnapshot emptySnapshot() {
        return new ScanSnapshot.Source(Map.of(), Map.of(), Map.of())
                .snapshot(Map.of(), List.of(), Map.of(), Map.of());
    }
}
