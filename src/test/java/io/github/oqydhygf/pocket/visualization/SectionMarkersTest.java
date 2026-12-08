package io.github.oqydhygf.pocket.visualization;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

class SectionMarkersTest {
    @Test
    void extremeQueriesAreClippedCulledAndDeduplicatedAcrossTheFrame() {
        var markers = new SectionMarkers();
        var drawn = new ArrayList<AABB>();
        var clip = new AABB(-64, -64, -64, 64, 64, 64);
        markers.reset(clip, box -> box.minX >= 0);
        var extreme = new AABB(-2048, -2048, -2048, 2048, 2048, 2048);
        for (int i = 0; i < 100; i++) markers.emit(extreme, drawn::add);
        assertEquals(5 * 9 * 9, drawn.size());
        assertEquals(drawn.size(), new HashSet<>(drawn).size());
        assertTrue(drawn.stream().allMatch(box -> box.minX >= 0 && box.maxX <= 80));
        markers.reset(clip, box -> true);
        markers.emit(
                new AABB(5000, 5000, 5000, 6000, 6000, 6000),
                box -> fail("Disjoint queries must not be enumerated"));
    }

    @Test
    void sharedMarkerAndTraversalBudgetsApplyBeforeAllocation() {
        var markers = new SectionMarkers();
        var drawn = new ArrayList<AABB>();
        var extreme = new AABB(-2048, -2048, -2048, 2048, 2048, 2048);
        markers.reset(extreme, box -> true);
        markers.emit(extreme, drawn::add);
        markers.emit(extreme, drawn::add);
        assertEquals(SectionMarkers.MAX_MARKERS, drawn.size());
        var visits = new AtomicInteger();
        markers.reset(
                extreme,
                box -> {
                    visits.incrementAndGet();
                    return false;
                });
        markers.emit(extreme, box -> fail("Culled"));
        markers.emit(extreme, box -> fail("Culled"));
        assertEquals(SectionMarkers.MAX_VISITS, visits.get());
    }
}
