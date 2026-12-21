package io.github.oqydhygf.pocket.client.screen;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import org.junit.jupiter.api.Test;

final class MinimapHudTest {
    @Test
    void projectsNorthUpRelativeToCenter() {
        MinimapHud.Rect frame = new MinimapHud.Rect(9, 9, 96);
        // Player at center maps to frame center.
        MinimapHud.Point center = MinimapHud.project(100, 200, 100, 200, 1.0, frame);
        assertEquals(57.0, center.x(), 1e-9);
        assertEquals(57.0, center.y(), 1e-9);
        assertFalse(center.clamped());

        // East (+X) moves right; north (-Z) moves up.
        MinimapHud.Point eastNorth = MinimapHud.project(120, 180, 100, 200, 2.0, frame);
        assertEquals(67.0, eastNorth.x(), 1e-9);
        assertEquals(47.0, eastNorth.y(), 1e-9);

        // Zoomed in (0.5 blocks/px = 2 px/block) doubles screen displacement.
        MinimapHud.Point zoomedIn = MinimapHud.project(110, 205, 100, 200, 0.5, frame);
        assertEquals(77.0, zoomedIn.x(), 1e-9);
        assertEquals(67.0, zoomedIn.y(), 1e-9);
    }

    @Test
    void clampsWaypointsRadiallyInsideInsetBorder() {
        MinimapHud.Rect frame = new MinimapHud.Rect(10, 20, 100);
        double inset = 6.0;
        double minX = frame.x() + inset;
        double maxX = frame.right() - inset;
        double minY = frame.y() + inset;
        double maxY = frame.bottom() - inset;

        // Inside the inset remains unclamped.
        MinimapHud.Point inside = MinimapHud.projectClamped(20, -15, 0, 0, 1.0, frame, inset);
        assertFalse(inside.clamped());
        assertEquals(frame.centerX() + 20, inside.x(), 1e-9);
        assertEquals(frame.centerY() - 15, inside.y(), 1e-9);

        // Cardinal directions hit the exact inset edge centers.
        MinimapHud.Point north = MinimapHud.projectClamped(0, -500, 0, 0, 1.0, frame, inset);
        assertTrue(north.clamped());
        assertEquals(frame.centerX(), north.x(), 1e-9);
        assertEquals(minY, north.y(), 1e-9);

        MinimapHud.Point east = MinimapHud.projectClamped(500, 0, 0, 0, 1.0, frame, inset);
        assertTrue(east.clamped());
        assertEquals(maxX, east.x(), 1e-9);
        assertEquals(frame.centerY(), east.y(), 1e-9);

        MinimapHud.Point south = MinimapHud.projectClamped(0, 500, 0, 0, 1.0, frame, inset);
        assertTrue(south.clamped());
        assertEquals(frame.centerX(), south.x(), 1e-9);
        assertEquals(maxY, south.y(), 1e-9);

        MinimapHud.Point west = MinimapHud.projectClamped(-500, 0, 0, 0, 1.0, frame, inset);
        assertTrue(west.clamped());
        assertEquals(minX, west.x(), 1e-9);
        assertEquals(frame.centerY(), west.y(), 1e-9);

        // Non-cardinal bearing stays proportional instead of snapping into the corner.
        MinimapHud.Point angled = MinimapHud.projectClamped(200, 100, 0, 0, 1.0, frame, inset);
        assertTrue(angled.clamped());
        assertEquals(maxX, angled.x(), 1e-9);
        assertEquals(frame.centerY() + (frame.size() * 0.5 - inset) * 0.5, angled.y(), 1e-9);
    }

    @Test
    void placesBoundsInEachCornerAndBelowTopRightHud() {
        int margin = MinimapHud.MARGIN;
        int border = MinimapHud.BORDER;

        MinimapHud.Rect topLeft =
                MinimapHud.bounds(640, 360, 96, PocketSettings.MINIMAP_TOP_LEFT, 40);
        assertEquals(margin + border, topLeft.x());
        assertEquals(margin + border, topLeft.y(), "top-left ignores top-right HUD offset");
        assertEquals(96, topLeft.size());

        MinimapHud.Rect topRight =
                MinimapHud.bounds(640, 360, 96, PocketSettings.MINIMAP_TOP_RIGHT, 51);
        assertEquals(640 - margin - border - 96, topRight.x());
        assertEquals(51 + 6 + border, topRight.y());

        MinimapHud.Rect topRightClear =
                MinimapHud.bounds(640, 360, 96, PocketSettings.MINIMAP_TOP_RIGHT, 0);
        assertEquals(margin + border, topRightClear.y());

        MinimapHud.Rect bottomLeft =
                MinimapHud.bounds(640, 360, 96, PocketSettings.MINIMAP_BOTTOM_LEFT, 0);
        assertEquals(margin + border, bottomLeft.x());
        assertEquals(360 - margin - border - 96, bottomLeft.y());

        MinimapHud.Rect bottomRight =
                MinimapHud.bounds(640, 360, 96, PocketSettings.MINIMAP_BOTTOM_RIGHT, 0);
        assertEquals(640 - margin - border - 96, bottomRight.x());
        assertEquals(360 - margin - border - 96, bottomRight.y());

        // Tiny screens clamp size so the outer border stays inside margins.
        MinimapHud.Rect tiny = MinimapHud.bounds(100, 80, 200, PocketSettings.MINIMAP_TOP_LEFT, 0);
        assertEquals(80 - 2 * (margin + border), tiny.size());
    }

    @Test
    void selectsLodUsingRealScreenPixelsAndHysteresis() {
        // GUI scale 2: 2 blocks/GUI px is 1 block/screen px -> LOD 0.
        assertEquals(0, MinimapHud.selectLod(2.0, 2.0, 0));
        // GUI scale 2: 3 blocks/GUI px is 1.5 blocks/screen px -> LOD 1.
        assertEquals(1, MinimapHud.selectLod(3.0, 2.0, 0));
        // Resting near switch keeps LOD 1 until clearly closer (matches MapLevels).
        assertEquals(1, MinimapHud.selectLod(2.76, 2.0, 1));
        assertEquals(0, MinimapHud.selectLod(2.68, 2.0, 1));
        // GUI scale 1: 8 blocks/GUI px is 8 blocks/screen px -> LOD 3.
        assertEquals(3, MinimapHud.selectLod(8.0, 1.0, 0));
        // Invalid GUI scale falls back to 1.
        assertEquals(1, MinimapHud.blocksPerScreenPixel(1.0, 0.0), 1e-9);
    }

    @Test
    void computesTileRangesAndViewportAcrossNegativeBoundaries() {
        // Centered at 0 with 96 px at 1 block/px covers [-48, 48] -> tiles [-1, 0] on both axes.
        int[] aroundOrigin = MinimapHud.tileRange(0.0, 0.0, 1.0, 96, 0);
        assertArrayEquals(new int[] {-1, 0, -1, 0}, aroundOrigin);

        // LOD 1 tiles span 1024 blocks; centered at 512 with half-span 48 covers [464, 560].
        int[] lod1 = MinimapHud.tileRange(512.0, 512.0, 1.0, 96, 1);
        assertArrayEquals(new int[] {0, 0, 0, 0}, lod1);

        // Centered at 1024 with half-span 48 spans tiles [0, 1] at LOD 1.
        int[] lod1Cross = MinimapHud.tileRange(1024.0, -1024.0, 1.0, 96, 1);
        assertArrayEquals(new int[] {0, 1, -2, -1}, lod1Cross);

        MapTileStore.Viewport vp =
                MinimapHud.viewport("minecraft:the_nether#caves", 10.0, -20.0, 2.0, 96, 1);
        assertEquals("minecraft:the_nether#caves", vp.dimension());
        assertEquals(10.0, vp.centerX());
        assertEquals(-20.0, vp.centerZ());
        assertEquals(96.0, vp.halfWidth());
        assertEquals(96.0, vp.halfHeight());
        assertEquals(1, vp.minLevel());
        assertEquals(MapTile.TILE_PIXELS, 512);
    }
}
