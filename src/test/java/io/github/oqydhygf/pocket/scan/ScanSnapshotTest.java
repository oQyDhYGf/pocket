package io.github.oqydhygf.pocket.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScanSnapshotTest {
    @TempDir Path directory;

    private static ScanSnapshot.Source emptySource() {
        return new ScanSnapshot.Source(Map.of(), Map.of(), Map.of());
    }

    @Test
    void scanMetadataAndOverlappingResultsKeepIndependentSnapshotGenerations() {
        BitSet first = new BitSet();
        first.set(0, 2);
        BitSet second = new BitSet();
        second.set(1, 3);
        var source = emptySource();
        source.section("first", 42, first, Map.of("minecraft:diamond_ore", first), new BitSet());
        source.section("second", 42, second, Map.of("minecraft:diamond_ore", second), new BitSet());
        var original =
                new ScanStore.ScanInfo(
                        "minecraft:overworld",
                        "#minecraft:diamond_ores",
                        1234,
                        -16,
                        -64,
                        -16,
                        31,
                        319,
                        31,
                        true);
        var metadata =
                new HashMap<>(Map.of("first", original, "second", original.withAreaVisible(false)));
        var snapshot =
                source.snapshot(
                        Map.of(
                                "first",
                                Set.of("minecraft:diamond_ore"),
                                "second",
                                Set.of("minecraft:diamond_ore")),
                        List.of(),
                        Map.of("first", Map.of("minecraft:diamond_ore", 0x8055FFFF)),
                        metadata);
        // Later changes do not reach the captured generation.
        metadata.remove("first");
        first.clear();
        source.section("first", 42, null, Map.of(), new BitSet());
        var state = snapshot.state();
        assertEquals(2, state.scans().size());
        assertEquals(original, state.scans().get("first"));
        assertEquals(2, state.marks().get("first").get(42L).cardinality());
        assertEquals(second, state.marks().get("second").get(42L));
        try (var store = new ScanStore(directory, message -> fail(message))) {
            store.save("world", snapshot);
            assertTrue(store.flush());
        }
        try (var store = new ScanStore(directory, message -> fail(message))) {
            assertEquals(state.detached(), store.loadState("world"));
        }
    }

    @Test
    void stateFiltersPersistWithTheirSectionsAndDeferredAreas() {
        BitSet marks = new BitSet();
        marks.set(3);
        var source = emptySource();
        source.section("world", 9, marks, Map.of("minecraft:piston", marks), marks);
        var snapshot =
                source.snapshot(
                        Map.of("world", Set.of("minecraft:piston")),
                        List.of(
                                new ScanStore.PendingArea(
                                        "world",
                                        List.of("minecraft:piston"),
                                        0,
                                        0,
                                        0,
                                        31,
                                        31,
                                        31,
                                        Set.of(0L),
                                        Set.of("minecraft:piston"))),
                        Map.of(),
                        Map.of());
        marks.clear();
        source.section("world", 9, marks, Map.of(), new BitSet());
        var state = snapshot.state();
        assertTrue(state.immovableMarks().get("world").get(9L).get(3));
        try (var store = new ScanStore(directory, message -> fail(message))) {
            store.save("filtered", snapshot);
            assertTrue(store.flush());
        }
        try (var store = new ScanStore(directory, message -> fail(message))) {
            var loaded = store.loadState("filtered");
            assertEquals(state.detached(), loaded);
            assertEquals(Set.of("minecraft:piston"), loaded.pending().getFirst().immovableOnly());
        }
    }

    @Test
    void typeSectionIndexTracksReplacementAndRemoval() {
        var source = emptySource();
        BitSet stone = new BitSet();
        stone.set(0);
        source.section("world", 7, stone, Map.of("stone", stone), new BitSet());
        assertEquals(Set.of(7L), source.sections("world", "stone"));
        source.section("world", 8, stone, Map.of("dirt", stone), new BitSet());
        source.section("world", 7, stone, Map.of("dirt", stone), new BitSet());
        assertTrue(source.sections("world", "stone").isEmpty());
        assertEquals(Set.of(7L, 8L), source.sections("world", "dirt"));
        source.section("world", 7, null, Map.of(), new BitSet());
        assertEquals(Set.of(8L), source.sections("world", "dirt"));
        source.section("world", 8, null, Map.of(), new BitSet());
        assertTrue(source.sections("world", "dirt").isEmpty());
    }

    @Test
    void anOlderCommitNeverAcknowledgesNewerMutations() {
        var index = emptySource();
        BitSet bits = new BitSet();
        bits.set(1);
        index.section("world", 0, bits, Map.of("stone", bits), new BitSet());
        var persistence = new ScanPersistence();
        persistence.changed();
        try (var store = new ScanStore(directory, message -> fail(message))) {
            persistence.save(
                    store, "world", index.snapshot(Map.of(), List.of(), Map.of(), Map.of()));
            BitSet later = new BitSet();
            later.set(2);
            index.section("world", 0, later, Map.of("stone", later), new BitSet());
            persistence.changed();
            assertTrue(store.flush());
            assertTrue(store.loadState("world").marks().get("world").get(0L).get(1));
            assertTrue(persistence.dirty(), "An older commit must not acknowledge newer mutations");

            persistence.save(
                    store, "world", index.snapshot(Map.of(), List.of(), Map.of(), Map.of()));
            assertTrue(store.flush());
            var saved = store.loadState("world");
            assertTrue(saved.marks().get("world").get(0L).get(2));
            assertEquals(
                    saved.marks().get("world").get(0L),
                    saved.types().get("world").get(0L).get("stone"));
            assertFalse(persistence.dirty());
        }
    }

    @Test
    void structuralChangesAndCheckedChunksCannotModifyAnExistingGeneration() {
        var index = emptySource();
        var chunks = new SnapshotChunks();
        for (long i = 0; i < 1000; i++) {
            BitSet bits = new BitSet();
            bits.set(1);
            bits.set(2);
            BitSet typed = new BitSet();
            typed.set(1);
            index.section("world", i, bits, Map.of("stone", typed), new BitSet());
            chunks.add(i);
        }
        var snapshot =
                index.snapshot(
                        Map.of("world", Set.of("stone", "missing")),
                        List.of(
                                new ScanStore.PendingArea(
                                        "world",
                                        List.of("stone"),
                                        0,
                                        0,
                                        0,
                                        2000,
                                        255,
                                        2000,
                                        chunks.snapshot(),
                                        Set.of())),
                        Map.of(),
                        Map.of());
        for (long i = 0; i < 1000; i++) index.section("world", i, null, Map.of(), new BitSet());
        chunks.clear();
        for (long i = 1000; i < 2000; i++) {
            BitSet bits = new BitSet();
            bits.set(7);
            index.section("world", i, bits, Map.of("new", bits), new BitSet());
            chunks.add(i);
        }
        var old = snapshot.state();
        assertEquals(1000, old.marks().get("world").size());
        assertTrue(old.marks().get("world").get(0L).get(2));
        var checked = old.pending().getFirst().checkedChunks();
        assertEquals(1000, checked.size());
        assertTrue(checked.contains(0L));
        assertThrows(UnsupportedOperationException.class, checked::clear);
        assertEquals(Map.of("new", 1000L), index.counts(Map.of()).get("world"));
        assertEquals(1000L, index.total("world"));
        index.section("world", 1000L, null, Map.of(), new BitSet());
        assertEquals(999L, index.total("world"));
        assertEquals(999L, index.counts(Map.of()).get("world").get("new"));
    }
}
