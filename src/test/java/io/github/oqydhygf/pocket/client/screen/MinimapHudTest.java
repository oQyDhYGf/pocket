package io.github.oqydhygf.pocket.client.screen;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.map.MapTileStore;
import org.junit.jupiter.api.Test;

final class MinimapHudTest {
    @Test
    void projectsNorthUpRelativeToCenter() {
        MinimapHud.Rect frame = new MinimapHud.Rect(9, 9, 96);
        // Player at center maps to frame center.
        MinimapHud.Point center =
                MinimapHud.projectClamped(100, 200, 100, 200, 1.0, frame, 0.0, 0.0, false);
        assertEquals(57.0, center.x(), 1e-9);
        assertEquals(57.0, center.y(), 1e-9);
        assertFalse(center.clamped());

        // East (+X) moves right; north (-Z) moves up.
        MinimapHud.Point eastNorth =
                MinimapHud.projectClamped(120, 180, 100, 200, 2.0, frame, 0.0, 0.0, false);
        assertEquals(67.0, eastNorth.x(), 1e-9);
        assertEquals(47.0, eastNorth.y(), 1e-9);

        // Zoomed in (0.5 blocks/px = 2 px/block) doubles screen displacement.
        MinimapHud.Point zoomedIn =
                MinimapHud.projectClamped(110, 205, 100, 200, 0.5, frame, 0.0, 0.0, false);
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
        MinimapHud.Point inside =
                MinimapHud.projectClamped(20, -15, 0, 0, 1.0, frame, inset, 0.0, false);
        assertFalse(inside.clamped());
        assertEquals(frame.centerX() + 20, inside.x(), 1e-9);
        assertEquals(frame.centerY() - 15, inside.y(), 1e-9);

        // Cardinal directions hit the exact inset edge centers.
        MinimapHud.Point north =
                MinimapHud.projectClamped(0, -500, 0, 0, 1.0, frame, inset, 0.0, false);
        assertTrue(north.clamped());
        assertEquals(frame.centerX(), north.x(), 1e-9);
        assertEquals(minY, north.y(), 1e-9);

        MinimapHud.Point east =
                MinimapHud.projectClamped(500, 0, 0, 0, 1.0, frame, inset, 0.0, false);
        assertTrue(east.clamped());
        assertEquals(maxX, east.x(), 1e-9);
        assertEquals(frame.centerY(), east.y(), 1e-9);

        MinimapHud.Point south =
                MinimapHud.projectClamped(0, 500, 0, 0, 1.0, frame, inset, 0.0, false);
        assertTrue(south.clamped());
        assertEquals(frame.centerX(), south.x(), 1e-9);
        assertEquals(maxY, south.y(), 1e-9);

        MinimapHud.Point west =
                MinimapHud.projectClamped(-500, 0, 0, 0, 1.0, frame, inset, 0.0, false);
        assertTrue(west.clamped());
        assertEquals(minX, west.x(), 1e-9);
        assertEquals(frame.centerY(), west.y(), 1e-9);

        // Non-cardinal bearing stays proportional instead of snapping into the corner.
        MinimapHud.Point angled =
                MinimapHud.projectClamped(200, 100, 0, 0, 1.0, frame, inset, 0.0, false);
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
    void shrinksLargeTopRightMapBelowOtherHudElements() {
        var frame = MinimapHud.bounds(320, 180, 240, PocketSettings.MINIMAP_TOP_RIGHT, 51);
        assertEquals(58, frame.y());
        assertEquals(171, frame.bottom());
        assertEquals(311, frame.right());
    }

    @Test
    void keepsWideBadgeCornersInsideCircleAfterPixelSnapping() {
        var frame = new MinimapHud.Rect(9, 9, 96);
        double inset = MinimapHud.waypointInset(17, 1, true);
        var point = MinimapHud.projectClamped(900, 700, 0, 0, 1, frame, inset, 0, true);
        double dx = Math.round(point.x()) + 9 * MinimapHud.WAYPOINT_SCALE - frame.centerX();
        double dy = Math.round(point.y()) + 7 * MinimapHud.WAYPOINT_SCALE - frame.centerY();
        assertTrue(Math.hypot(dx, dy) <= frame.size() / 2.0);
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
        int[] aroundOrigin = MinimapHud.tileRange(0.0, 0.0, 1.0, 96, 0, false, false);
        assertArrayEquals(new int[] {-1, 0, -1, 0}, aroundOrigin);

        // LOD 1 tiles span 1024 blocks; centered at 512 with half-span 48 covers [464, 560].
        int[] lod1 = MinimapHud.tileRange(512.0, 512.0, 1.0, 96, 1, false, false);
        assertArrayEquals(new int[] {0, 0, 0, 0}, lod1);

        // Centered at 1024 with half-span 48 spans tiles [0, 1] at LOD 1.
        int[] lod1Cross = MinimapHud.tileRange(1024.0, -1024.0, 1.0, 96, 1, false, false);
        assertArrayEquals(new int[] {0, 1, -2, -1}, lod1Cross);

        MapTileStore.Viewport vp =
                MinimapHud.viewport(
                        "minecraft:the_nether#caves", 10.0, -20.0, 2.0, 96, 1, false, false);
        assertEquals("minecraft:the_nether#caves", vp.dimension());
        assertEquals(10.0, vp.centerX());
        assertEquals(-20.0, vp.centerZ());
        assertEquals(96.0, vp.halfWidth());
        assertEquals(96.0, vp.halfHeight());
        assertEquals(1, vp.minLevel());

        // Rotated square expands half-extent by sqrt(2); rotated circle stays at radius.
        assertEquals(48.0 * Math.sqrt(2.0), MinimapHud.halfExtent(96, true, false), 1e-9);
        assertEquals(48.0, MinimapHud.halfExtent(96, true, true), 1e-9);
        assertEquals(48.0, MinimapHud.halfExtent(96, false, false), 1e-9);

        MapTileStore.Viewport rotatedSquareVp =
                MinimapHud.viewport("minecraft:overworld", 0.0, 0.0, 1.0, 96, 0, true, false);
        assertEquals(48.0 * Math.sqrt(2.0), rotatedSquareVp.halfWidth(), 1e-9);
        MapTileStore.Viewport rotatedCircleVp =
                MinimapHud.viewport("minecraft:overworld", 0.0, 0.0, 1.0, 96, 0, true, true);
        assertEquals(48.0, rotatedCircleVp.halfWidth(), 1e-9);
    }

    @Test
    void rotatesPlayerUpCoordinatesAndNorthIndicator() {
        MinimapHud.Rect frame = new MinimapHud.Rect(10, 20, 100);
        // Facing north (yaw 180): no rotation.
        assertEquals(0.0, normalizeAngle(MinimapHud.mapAngleRadians(180.0F, true)), 1e-9);
        assertEquals(0.0, MinimapHud.mapAngleRadians(-90.0F, false), 1e-9);

        // Facing east (yaw -90): east (+10, 0) rotates straight up (0, -10); north (0, -10) left.
        double eastAngle = MinimapHud.mapAngleRadians(-90.0F, true);
        double[] east = MinimapHud.rotate(10.0, 0.0, eastAngle);
        assertEquals(0.0, east[0], 1e-9);
        assertEquals(-10.0, east[1], 1e-9);
        double[] northWhenEast = MinimapHud.rotate(0.0, -10.0, eastAngle);
        assertEquals(-10.0, northWhenEast[0], 1e-9);
        assertEquals(0.0, northWhenEast[1], 1e-9);

        // Facing south (yaw 0): south (0, +10) rotates straight up (0, -10).
        double southAngle = MinimapHud.mapAngleRadians(0.0F, true);
        double[] south = MinimapHud.rotate(0.0, 10.0, southAngle);
        assertEquals(0.0, south[0], 1e-9);
        assertEquals(-10.0, south[1], 1e-9);

        // North indicator sits on the left border when facing east, on top when facing north.
        double outerRadius = frame.size() * 0.5 + MinimapHud.BORDER * 0.5;
        MinimapHud.Point nCircleEast = MinimapHud.northIndicator(frame, eastAngle, true);
        assertEquals(frame.centerX() - outerRadius, nCircleEast.x(), 1e-9);
        assertEquals(frame.centerY(), nCircleEast.y(), 1e-9);

        MinimapHud.Point nSquareNorth = MinimapHud.northIndicator(frame, 0.0, false);
        assertEquals(frame.centerX(), nSquareNorth.x(), 1e-9);
        assertEquals(frame.centerY() - outerRadius, nSquareNorth.y(), 1e-9);
    }

    @Test
    void clampsWaypointsToCircularBoundaryWithRotation() {
        MinimapHud.Rect frame = new MinimapHud.Rect(10, 20, 100);
        double inset = 6.0;
        double radius = frame.size() * 0.5 - inset;

        // Diagonal inside the square corner but outside the circle gets clamped onto the circle.
        MinimapHud.Point diag =
                MinimapHud.projectClamped(40, 40, 0, 0, 1.0, frame, inset, 0.0, true);
        assertTrue(diag.clamped());
        assertEquals(
                radius, Math.hypot(diag.x() - frame.centerX(), diag.y() - frame.centerY()), 1e-9);
        assertEquals(diag.x() - frame.centerX(), diag.y() - frame.centerY(), 1e-9);

        // Facing east (yaw -90), an east waypoint sits at the top edge of the circle.
        double eastAngle = MinimapHud.mapAngleRadians(-90.0F, true);
        MinimapHud.Point eastFar =
                MinimapHud.projectClamped(500, 0, 0, 0, 1.0, frame, inset, eastAngle, true);
        assertTrue(eastFar.clamped());
        assertEquals(frame.centerX(), eastFar.x(), 1e-9);
        assertEquals(frame.centerY() - radius, eastFar.y(), 1e-9);
    }

    private static double normalizeAngle(double radians) {
        double wrapped = Math.IEEEremainder(radians, 2.0 * Math.PI);
        return Math.abs(wrapped) < 1e-12 ? 0.0 : wrapped;
    }
}
