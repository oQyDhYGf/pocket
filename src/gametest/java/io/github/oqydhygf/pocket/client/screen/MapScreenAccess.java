package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.waypoint.Waypoint;

/** Game-test access to map controls that need no mouse or keyboard input. */
public final class MapScreenAccess {
    private MapScreenAccess() {}

    public static void setHeatmap(MapScreen screen, boolean on) {
        screen.setHeatmapForTest(on);
    }

    /** Forces night (or day) on the 2D map at once. */
    public static void setNightMode(MapScreen screen, boolean on) {
        screen.setNightModeForTest(on);
    }

    /** Lets the 2D map follow the world's time again, at once. */
    public static void followWorldTime(MapScreen screen) {
        screen.followWorldTimeForTest();
    }

    /** The darkness the 2D map is drawn at now, 0 (day) to 1 (night). */
    public static float darkness(MapScreen screen) {
        return screen.darknessForTest();
    }

    /** Opens the right-click menu at a map position, as a click there would. */
    public static void openContextMenu(MapScreen screen, double mouseX, double mouseY) {
        screen.openContextMenuForTest(mouseX, mouseY);
    }

    public static void setMode3D(MapScreen screen, boolean enable) {
        screen.setMode3DForTest(enable);
    }

    public static void orbit(MapScreen screen, float dYaw, float dPitch) {
        screen.orbitForTest(dYaw, dPitch);
    }

    /** Pans the 3D view as a pan drag by (dx, dy) would; returns the focus (x, y, z). */
    public static double[] pan3D(MapScreen screen, double dx, double dy) {
        return screen.pan3DForTest(dx, dy);
    }

    /** Where a world column is on the 2D map, in GUI pixels. */
    public static double[] screenPos(MapScreen screen, double x, double z) {
        return screen.screenPosForTest(x, z);
    }

    /** Where a waypoint's spot is on screen, in GUI pixels, or null when off view. */
    public static double[] waypointPos(MapScreen screen, Waypoint waypoint) {
        return screen.waypointScreenPosForTest(waypoint);
    }

    /** Store key of the map drawn: the dimension's top or its caverns. */
    public static String surfaceKey(MapScreen screen) {
        return screen.surfaceKeyForTest();
    }

    /** Switches between the roof and the caverns, as the map's roof tool does. */
    public static void toggleCaverns(MapScreen screen) {
        screen.toggleCavernsForTest();
    }

    /** Holds a 2D/3D switch at {@code progress} (0 = flat map, 1 = 3D); NaN lets it run. */
    public static void holdTransition(MapScreen screen, double progress) {
        screen.holdTransitionForTest(progress);
    }
}
