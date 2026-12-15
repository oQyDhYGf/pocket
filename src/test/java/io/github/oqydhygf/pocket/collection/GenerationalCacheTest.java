package io.github.oqydhygf.pocket.collection;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class GenerationalCacheTest {
    @Test
    void keepsWhatIsUsedEveryGeneration() {
        GenerationalCache<String, Integer> cache = new GenerationalCache<>(8);
        cache.put("hot", 1);
        for (int i = 0; i < 100; i++) {
            cache.put("cold " + i, i);
            if (i % 4 == 0) assertEquals(1, cache.get("hot"));
        }
        assertEquals(1, cache.get("hot"));
        assertEquals(99, cache.get("cold 99"));
        assertNull(cache.get("cold 0"), "Entries unused for a generation are dropped");
    }

    @Test
    void neverHoldsMoreThanTwoGenerations() {
        GenerationalCache<Integer, Integer> cache = new GenerationalCache<>(16);
        for (int i = 0; i < 1000; i++) cache.put(i, i);
        int held = 0;
        for (int i = 0; i < 1000; i++) if (cache.contains(i)) held++;
        assertTrue(held <= 32, "held " + held);
        assertTrue(held >= 16, "held " + held);
    }

    @Test
    void storesTheRetainedCopyOfKeys() {
        List<String> retained = new ArrayList<>();
        GenerationalCache<String, String> cache =
                new GenerationalCache<>(
                        4,
                        key -> {
                            retained.add(key);
                            return key;
                        });
        cache.put("a", "x");
        assertEquals(List.of("a"), retained);
        assertEquals("x", cache.get("a"));
        assertEquals(List.of("a"), retained, "A current hit stores nothing");
    }

    @Test
    void clearDropsEverything() {
        GenerationalCache<String, String> cache = new GenerationalCache<>(4);
        cache.put("a", "x");
        cache.clear();
        assertNull(cache.get("a"));
    }
}
