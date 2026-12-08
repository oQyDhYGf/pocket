package io.github.oqydhygf.pocket.scan;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class WorldLoadTest {
    @Test
    void leavingAndSwitchingWorldsDiscardsUnadoptedLoads() {
        var loads = new WorldLoad<String>();
        var first = new CompletableFuture<String>();
        assertSame(first, loads.get("first", key -> first));
        loads.retain("second");
        assertTrue(first.isCancelled());
        var second = CompletableFuture.completedFuture("second data");
        assertSame(second, loads.get("second", key -> second));
        loads.clear();
        var replacement = CompletableFuture.completedFuture("fresh data");
        assertSame(replacement, loads.get("second", key -> replacement));
    }
}
