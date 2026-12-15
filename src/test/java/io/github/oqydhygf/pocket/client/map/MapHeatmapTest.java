package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    private static final MapHeatmap.View SCREEN = new MapHeatmap.View(-640, -360, 640, 360);

    @Test
    void aViewOfAFewThousandBlocksKeepsTheCountedCells() {
        assertEquals(0, MapHeatmap.coarsening(SCREEN));
        assertEquals(0, MapHeatmap.coarsening(new MapHeatmap.View(-1300, -700, 1300, 700)));
        // Zoomed out, the cells merge until the view and its margin fit the image.
        MapHeatmap.View wide = new MapHeatmap.View(-40_000, -20_000, 40_000, 20_000);
        int k = MapHeatmap.coarsening(wide);
        assertTrue(k > 0);
        assertTrue(80_000 * 1.5 / (4 << k) + 12 <= MapHeatmap.MAX_SIZE);
        assertTrue(80_000 * 1.5 / (4 << (k - 1)) + 12 > MapHeatmap.MAX_SIZE);
    }

    @Test
    void aScanFarAwayLeavesTheImageOfTheViewAlone() {
        // One scan on screen and one 30 million blocks away: a single image of both took cells
        // thousands of blocks wide, and its glow drowned the map.
        Long2IntOpenHashMap cells = new Long2IntOpenHashMap();
        cells.put(ChunkPos.pack(-3, 10), 4);
        cells.put(ChunkPos.pack(40, 12), 1);
        Long2IntOpenHashMap withFar = new Long2IntOpenHashMap(cells);
        withFar.put(ChunkPos.pack(7_500_000, 7_499_000), 5);
        MapHeatmap.Window near = MapHeatmap.window(SCREEN, MapHeatmap.level(cells, 0));
        assertEquals(new MapHeatmap.Window(-3 - 5, 10 - 5, 44 + 10, 3 + 10), near);
        MapHeatmap.Level both = MapHeatmap.level(withFar, MapHeatmap.coarsening(SCREEN));
        assertEquals(0, both.coarsening());
        assertEquals(10, both.total());
        // Still one cell for every 4 blocks, from the same first cell to the view's margin.
        MapHeatmap.Window window = MapHeatmap.window(SCREEN, both);
        assertEquals(near.originX(), window.originX());
        assertEquals(near.originZ(), window.originZ());
        assertEquals(960 / 4 + 3 + 1 + 10, window.width());
        assertEquals(540 / 4 - 10 + 1 + 10, window.height());
    }

    @Test
    void theImageStopsAtTheViewsMargin() {
        // Cells all over a huge area: the image holds the view and a quarter of it on each side.
        Long2IntOpenHashMap cells = new Long2IntOpenHashMap();
        for (int x = -4000; x <= 4000; x += 50) {
            for (int z = -4000; z <= 4000; z += 50) cells.put(ChunkPos.pack(x, z), 1);
        }
        MapHeatmap.Window window = MapHeatmap.window(SCREEN, MapHeatmap.level(cells, 0));
        assertEquals(-960 / 4 - 5, window.originX());
        assertEquals(-540 / 4 - 5, window.originZ());
        assertEquals(1920 / 4 + 1 + 10, window.width());
        assertEquals(1080 / 4 + 1 + 10, window.height());
    }

    @Test
    void aViewWithoutBlocksHasNoImage() {
        Long2IntOpenHashMap cells = new Long2IntOpenHashMap();
        cells.put(ChunkPos.pack(7_500_000, 7_499_000), 5);
        assertNull(MapHeatmap.window(SCREEN, MapHeatmap.level(cells, 0)));
        assertNull(MapHeatmap.window(SCREEN, MapHeatmap.level(new Long2IntOpenHashMap(), 0)));
    }

    @Test
    void anyViewFitsTheImage() {
        Long2IntOpenHashMap cells = new Long2IntOpenHashMap();
        cells.put(ChunkPos.pack(Integer.MIN_VALUE, 0), 1);
        cells.put(ChunkPos.pack(Integer.MAX_VALUE, 5), 1);
        cells.put(ChunkPos.pack(-7_500_000, -7_500_000), 3);
        cells.put(ChunkPos.pack(7_500_000, 7_499_000), 5);
        MapHeatmap.View[] views = {
            SCREEN,
            new MapHeatmap.View(-3e7, -3e7, 3e7, 3e7),
            new MapHeatmap.View(-4e9, -1e9, 4e9, 1e9),
            new MapHeatmap.View(2.9e7, 2.9e7, 3e7, 3e7),
            new MapHeatmap.View(0, 0, 5, 3)
        };
        for (MapHeatmap.View view : views) {
            MapHeatmap.Level level = MapHeatmap.level(cells, MapHeatmap.coarsening(view));
            assertEquals(10, level.total());
            MapHeatmap.Window window = MapHeatmap.window(view, level);
            if (window == null) continue;
            assertTrue(window.width() <= MapHeatmap.MAX_SIZE, "width " + window.width());
            assertTrue(window.height() <= MapHeatmap.MAX_SIZE, "height " + window.height());
        }
    }

    @Test
    void thePeakIsTheHighestBlurredValue() {
        // Alone, a cell keeps 49/729 of its count.
        Long2IntOpenHashMap cells = new Long2IntOpenHashMap();
        cells.put(ChunkPos.pack(100, -40), 729);
        cells.put(ChunkPos.pack(-5000, 9), 3);
        assertEquals(49f, MapHeatmap.peak(cells), 1e-3f);
        // Many lesser cells side by side come to more than the fullest one alone.
        for (int x = 0; x < 9; x++) {
            for (int z = 0; z < 9; z++) cells.put(ChunkPos.pack(x, z), 100);
        }
        assertEquals(100f, MapHeatmap.peak(cells), 1e-2f);
        assertEquals(0f, MapHeatmap.peak(new Long2IntOpenHashMap()));
    }

    @Test
    void theChosenRampColorsTheImageAgain() {
        MapHeatmap heatmap = new MapHeatmap();
        Supplier<Long2IntMap> empty = () -> Long2IntMaps.EMPTY_MAP;
        assertEquals(0xFF6E1423, heatmap.rampColor(0));
        assertEquals(0xFFFFF1B3, heatmap.rampColor(1));
        assertTrue(heatmap.update(1, "overworld", null, 5 * SECOND, SCREEN, empty));
        heatmap.colors(false);
        assertFalse(heatmap.update(1, "overworld", null, 5 * SECOND + 1, SCREEN, empty));
        heatmap.colors(true);
        assertEquals(0xFF3B6FE0, heatmap.rampColor(0));
        assertEquals(0xFFD92B1E, heatmap.rampColor(1));
        assertTrue(heatmap.update(1, "overworld", null, 5 * SECOND + 2, SCREEN, empty));
        assertFalse(heatmap.update(1, "overworld", null, 5 * SECOND + 3, SCREEN, empty));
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
        assertTrue(heatmap.update(1, "overworld", null, now, SCREEN, empty));
        // Nothing changed: no recount on the following frames.
        assertFalse(heatmap.update(1, "overworld", null, now + 16_000_000L, SCREEN, empty));
        // Changed, but within the second.
        assertFalse(heatmap.update(2, "overworld", null, now + SECOND / 2, SCREEN, empty));
        assertEquals(1, counts.get());
        assertTrue(heatmap.update(2, "overworld", null, now + SECOND, SCREEN, empty));
        assertEquals(2, counts.get());
        assertEquals(null, heatmap.view());
        assertEquals(0, heatmap.total());
        // Another scan or dimension is drawn at once.
        assertTrue(heatmap.update(2, "overworld", "scan", now + SECOND + 1, SCREEN, empty));
        assertEquals(3, counts.get());
    }
}
