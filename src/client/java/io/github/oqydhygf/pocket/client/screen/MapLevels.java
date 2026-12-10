package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.map.MapTileStore;

/**
 * Which level of the map's image pyramid the 2D map shows at a zoom.
 *
 * <p>Level {@code n} holds one pixel per {@code 2^n} blocks. The map moves to the next level once
 * the current one's pixels shrink below about 0.7 screen pixels (√2 times as many blocks per screen
 * pixel as its own pixels hold), rather than waiting for them to halve: halfway (in log scale)
 * between both levels, each is as far from one texel per pixel as the other, and the screen needs
 * half as many tiles as at the halving. It moves back only once the view is a little closer again
 * (below about 1.35 times), so a zoom resting near the switch does not flip between them.
 */
final class MapLevels {
    // Where the map moves up a level, past the halfway point between two (in log2 of blocks per
    // screen pixel), and how much closer it must come to move back down.
    private static final double SWITCH = 0.5;
    private static final double HYSTERESIS = 0.067;

    private MapLevels() {}

    /**
     * The level to show at {@code blocksPerScreenPixel} (blocks of the world per screen pixel),
     * with {@code current} shown so far.
     */
    static int level(double blocksPerScreenPixel, int current) {
        if (!(blocksPerScreenPixel > 0)) return 0;
        double log = Math.log(blocksPerScreenPixel) / Math.log(2.0);
        int up = clampLevel(Math.floor(log + SWITCH));
        int down = clampLevel(Math.floor(log + SWITCH + HYSTERESIS));
        if (up > current) return up;
        if (down < current) return down;
        return Math.clamp(current, 0, MapTileStore.MAX_LOD);
    }

    /** The level shown at {@code blocksPerScreenPixel} when the view settles there. */
    static int level(double blocksPerScreenPixel) {
        return level(blocksPerScreenPixel, 0);
    }

    private static int clampLevel(double level) {
        return (int) Math.clamp(level, 0, MapTileStore.MAX_LOD);
    }
}
