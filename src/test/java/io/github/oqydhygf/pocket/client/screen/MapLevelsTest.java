package io.github.oqydhygf.pocket.client.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.oqydhygf.pocket.map.MapTileStore;
import org.junit.jupiter.api.Test;

final class MapLevelsTest {
    @Test
    void levelsChangeAtAboutOnePointFourBlocksPerPixel() {
        assertEquals(0, MapLevels.level(0.25));
        assertEquals(0, MapLevels.level(1.0));
        assertEquals(0, MapLevels.level(1.40));
        assertEquals(1, MapLevels.level(1.42));
        assertEquals(1, MapLevels.level(2.0));
        assertEquals(1, MapLevels.level(2.8));
        assertEquals(2, MapLevels.level(2.84));
        assertEquals(4, MapLevels.level(16 * 1.40), "each level centered on its own scale");
        assertEquals(5, MapLevels.level(16 * 1.42));
        assertEquals(6, MapLevels.level(64 * 1.40));
        assertEquals(7, MapLevels.level(64 * 1.42));
        assertEquals(MapTileStore.MAX_LOD, MapLevels.level(1e6), "no level past the coarsest");
        assertEquals(0, MapLevels.level(0.0));
        assertEquals(0, MapLevels.level(Double.NaN));
    }

    @Test
    void aZoomRestingNearASwitchDoesNotFlipBetweenLevels() {
        int level = 0;
        // Zooming out past the switch moves up; hovering just under it stays up...
        level = MapLevels.level(1.42, level);
        assertEquals(1, level);
        for (double bpp : new double[] {1.40, 1.38, 1.36, 1.41, 1.37}) {
            level = MapLevels.level(bpp, level);
            assertEquals(1, level, "at " + bpp);
        }
        // ...until the view comes clearly closer.
        level = MapLevels.level(1.34, level);
        assertEquals(0, level);
        for (double bpp : new double[] {1.36, 1.40, 1.39}) {
            level = MapLevels.level(bpp, level);
            assertEquals(0, level, "at " + bpp);
        }
        // A fast zoom jumps straight to its level, either way.
        assertEquals(4, MapLevels.level(20.0, 0));
        assertEquals(0, MapLevels.level(0.5, 5));
        assertEquals(3, MapLevels.level(4 * 1.38, 3), "every level keeps its band");
        assertEquals(2, MapLevels.level(4 * 1.33, 3));
    }
}
