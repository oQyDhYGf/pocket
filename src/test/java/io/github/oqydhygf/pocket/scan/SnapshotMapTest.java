package io.github.oqydhygf.pocket.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class SnapshotMapTest {
    @Test
    void checkedChunkCopiesRemainIndependentDuringUndoAndOngoingScans() {
        var checked = new SnapshotChunks();
        checked.add(1L);
        var copy = checked.copy();
        checked.add(2L);
        copy.add(3L);
        assertEquals(Set.of(1L, 2L), checked);
        assertEquals(Set.of(1L, 3L), copy);
    }

    @Test
    void generationsRetainOrderedValuesDuringInsertionsAndRemovals() {
        var actual = new SnapshotMap<Integer, Integer>();
        var expected = new TreeMap<Integer, Integer>();
        var random = new Random(7);
        for (int i = 0; i < 10_000; i++) {
            var previous = actual;
            var previousValues =
                    expected.entrySet().stream()
                            .map(entry -> Map.entry(entry.getKey(), entry.getValue()))
                            .toList();
            int key = random.nextInt(1000);
            if (random.nextBoolean()) {
                actual = actual.put(key, i);
                expected.put(key, i);
            } else {
                actual = actual.remove(key);
                expected.remove(key);
            }
            assertEquals(previousValues, entries(previous));
            assertEquals(new ArrayList<>(expected.entrySet()), entries(actual));
            assertEquals(expected.size(), actual.size());
            assertEquals(expected.get(key), actual.get(key));
        }
    }

    private static <K extends Comparable<K>, V> List<Map.Entry<K, V>> entries(
            SnapshotMap<K, V> map) {
        var result = new ArrayList<Map.Entry<K, V>>();
        map.forEach(result::add);
        return result;
    }
}
