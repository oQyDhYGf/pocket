package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.waypoint.Waypoint;
import java.util.List;

/** Game-test access to map controls that need no mouse or keyboard input. */
public final class MapScreenAccess {
    private MapScreenAccess() {}

    public static void setHeatmap(MapScreen screen, boolean on) {
        screen.setHeatmapForTest(on);
    }

    /** Sets the 2D map's time (a {@code PocketSettings.MAP_TIME_*} choice) and shows it at once. */
    public static void setTime(MapScreen screen, String time) {
        screen.setTimeForTest(time);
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

    /**
     * The view's target center x and z, its target zoom, the zoom drawn now, and how far it is
     * tilted into 3D (0 flat).
     */
    public static double[] view(MapScreen screen) {
        return screen.viewForTest();
    }

    /** The x and z of the player's arrow in the dimension shown, or null without one. */
    public static double[] playerInView(MapScreen screen) {
        return screen.playerInViewForTest();
    }

    /** The open right-click menu's row labels, top first, or none without a menu. */
    public static List<String> contextMenuLabels(MapScreen screen) {
        return screen.contextMenuLabelsForTest();
    }

    /** The middle of the open menu's row labeled {@code label}, in GUI pixels, or null. */
    public static int[] contextMenuRow(MapScreen screen, String label) {
        return screen.contextMenuRowForTest(label);
    }

    /** The chunk outlined under the cursor (or at a selected area's far corner), or null. */
    public static int[] outlinedChunk(MapScreen screen) {
        return screen.outlinedChunkForTest();
    }

    /** The notice shown last, or null before any. */
    public static String notice(MapScreen screen) {
        return screen.noticeForTest();
    }

    /** The selection readout as shown, or an empty string without a selection. */
    public static String selectionReadout(MapScreen screen) {
        return screen.selectionReadoutForTest();
    }

    /** Where a world column is on the 2D map, in GUI pixels. */
    public static double[] screenPos(MapScreen screen, double x, double z) {
        return screen.screenPosForTest(x, z);
    }

    /** Where a world point is on screen, in GUI pixels, or null behind the 3D camera. */
    public static double[] screenPos(MapScreen screen, double x, double y, double z) {
        return screen.screenPosForTest(x, y, z);
    }

    /** Holds the 3D view's focus at height {@code y}, whatever the ground there. */
    public static void setFocusY(MapScreen screen, double y) {
        screen.setFocusYForTest(y);
    }

    /** Where a waypoint's spot is on screen, in GUI pixels, or null when off view. */
    public static double[] waypointPos(MapScreen screen, Waypoint waypoint) {
        return screen.waypointScreenPosForTest(waypoint);
    }

    /** Store key of the map drawn: the dimension's top or its caverns. */
    public static String surfaceKey(MapScreen screen) {
        return screen.surfaceKeyForTest();
    }

    /** Shows the caverns or the roof, as the setting does once the map is shown again. */
    public static void setCaverns(MapScreen screen, boolean on) {
        screen.setCavernsForTest(on);
    }

    /** Holds a 2D/3D switch at {@code progress} (0 = flat map, 1 = 3D); NaN lets it run. */
    public static void holdTransition(MapScreen screen, double progress) {
        screen.holdTransitionForTest(progress);
    }
}
