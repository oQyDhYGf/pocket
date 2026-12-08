package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntMaps;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

final class MapHeatmapTest {
    private static final long SECOND = 1_000_000_000L;

    @Test
    void nearbyScansKeepTheirCells() {
        Long2IntOpenHashMap cells = new Long2IntOpenHashMap();
        cells.put(ChunkPos.pack(-3, 10), 4);
        cells.put(ChunkPos.pack(40, 12), 1);
        MapHeatmap.Layout layout = MapHeatmap.layout(cells);
        assertEquals(0, layout.coarsening());
        assertEquals(44 + 10, layout.width());
        assertEquals(3 + 10, layout.height());
        assertEquals(-3 - 5, layout.originX());
        assertEquals(10 - 5, layout.originZ());
        assertEquals(cells, layout.cells());
    }

    @Test
    void scansFarApartOnBothAxesStillFitTheImage() {
        // About 30 million blocks apart: the old cap on merging left a ~14,600² image.
        Long2IntOpenHashMap cells = new Long2IntOpenHashMap();
        cells.put(ChunkPos.pack(-7_500_000, -7_500_000), 3);
        cells.put(ChunkPos.pack(7_500_000, 7_499_000), 5);
        cells.put(ChunkPos.pack(7_500_001, 7_499_001), 2);
        MapHeatmap.Layout layout = MapHeatmap.layout(cells);
        assertFits(layout);
        assertTrue(layout.coarsening() > 10, "merged past the old limit");
        assertEquals(10, total(layout.cells()));
        // Merging once less would not have fit.
        int k = layout.coarsening() - 1;
        assertTrue((7_500_001 >> k) - (-7_500_000 >> k) + 1 + 10 > MapHeatmap.MAX_SIZE);
    }

    @Test
    void extremeCoordinatesStillFit() {
        Long2IntOpenHashMap cells = new Long2IntOpenHashMap();
        cells.put(ChunkPos.pack(Integer.MIN_VALUE, 0), 1);
        cells.put(ChunkPos.pack(Integer.MAX_VALUE, 5), 1);
        assertFits(MapHeatmap.layout(cells));
    }

    @Test
    void emptyResultsAreThrottledLikeAnyOther() {
        MapHeatmap heatmap = new MapHeatmap();
        AtomicInteger counts = new AtomicInteger();
        Supplier<Long2IntMap> empty =
                () -> {
                    counts.incrementAndGet();
                    return Long2IntMaps.EMPTY_MAP;
                };
        long now = 5 * SECOND;
        assertTrue(heatmap.update(1, "overworld", null, now, empty));
        // Nothing changed: no recount on the following frames.
        assertFalse(heatmap.update(1, "overworld", null, now + 16_000_000L, empty));
        // Changed, but within the second.
        assertFalse(heatmap.update(2, "overworld", null, now + SECOND / 2, empty));
        assertEquals(1, counts.get());
        assertTrue(heatmap.update(2, "overworld", null, now + SECOND, empty));
        assertEquals(2, counts.get());
        assertEquals(null, heatmap.view());
        assertEquals(0, heatmap.total());
        // Another scan or dimension is drawn at once.
        assertTrue(heatmap.update(2, "overworld", "scan", now + SECOND + 1, empty));
        assertEquals(3, counts.get());
    }

    private static void assertFits(MapHeatmap.Layout layout) {
        assertTrue(layout.width() <= MapHeatmap.MAX_SIZE, "width " + layout.width());
        assertTrue(layout.height() <= MapHeatmap.MAX_SIZE, "height " + layout.height());
        for (long key : layout.cells().keySet()) {
            int x = ChunkPos.getX(key) - layout.originX();
            int z = ChunkPos.getZ(key) - layout.originZ();
            assertTrue(x >= 0 && x < layout.width() && z >= 0 && z < layout.height());
        }
    }

    private static long total(Long2IntMap cells) {
        long total = 0;
        for (int count : cells.values()) total += count;
        return total;
    }
}
