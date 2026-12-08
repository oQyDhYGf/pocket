package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class MapStorageAccessTest {
    private static final long SECOND = 1_000_000_000L;

    @Test
    void evictionBudgetAllowsLimitPerSecond() {
        MapStorageAccess.EvictionBudget budget = new MapStorageAccess.EvictionBudget(2);
        // nanoTime may be negative; the first use opens a window wherever it is.
        long t0 = -5 * SECOND;
        assertTrue(budget.tryAcquire(t0));
        assertTrue(budget.tryAcquire(t0 + 1));
        assertFalse(budget.tryAcquire(t0 + 2));
        assertFalse(budget.tryAcquire(t0 + SECOND - 1));
        assertTrue(budget.tryAcquire(t0 + SECOND));
        assertTrue(budget.tryAcquire(t0 + SECOND + 1));
        assertFalse(budget.tryAcquire(t0 + SECOND + 2));
    }
}
