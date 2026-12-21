package io.github.oqydhygf.pocket.client.waypoint;

import io.github.oqydhygf.pocket.waypoint.SharedWaypoint;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A named position in a dimension. {@code visible} controls whether it is drawn in the world; it
 * always shows on the map.
 */
public record Waypoint(
        String id,
        String name,
        String dimension,
        int x,
        int y,
        int z,
        int color,
        boolean visible,
        long createdAt) {
    /** Eight distinct, readable marker colors handed out in turn to new waypoints. */
    public static final int[] PALETTE = SharedWaypoint.PALETTE;

    /** Largest X or Z accepted anywhere (the game's own coordinate limit). */
    public static final int MAX_HORIZONTAL = SharedWaypoint.MAX_HORIZONTAL;

    /** Largest Y accepted anywhere, far beyond any build height. */
    public static final int MAX_VERTICAL = SharedWaypoint.MAX_VERTICAL;

    /**
     * Names come from chat, links and files and are typed back into chat by Share, so characters
     * chat refuses (the section sign and control characters, which get a player disconnected) are
     * dropped, along with the formatting codes they start.
     */
    public Waypoint {
        name = SharedWaypoint.sanitizeName(name);
        color = SharedWaypoint.opaqueColor(color);
    }

    /** Whether a position is inside the coordinates the game allows. */
    public static boolean inWorld(int x, int y, int z) {
        return SharedWaypoint.inWorld(x, y, z);
    }

    /**
     * A dimension id in its full form ({@code foo} becomes {@code minecraft:foo}), or null when the
     * text is not one. Ids with empty, {@code .} or {@code ..} parts are refused too: no dimension
     * uses them, and dimension ids end up in commands and file names.
     */
    public static @Nullable String dimensionId(@Nullable String text) {
        return SharedWaypoint.dimensionId(text);
    }

    public static Waypoint create(String name, String dimension, int x, int y, int z, int color) {
        return new Waypoint(
                UUID.randomUUID().toString(),
                name,
                dimension,
                x,
                y,
                z,
                color,
                true,
                System.currentTimeMillis());
    }

    public Waypoint withName(String next) {
        return new Waypoint(id, next, dimension, x, y, z, color, visible, createdAt);
    }

    public Waypoint withPosition(String nextDimension, int nx, int ny, int nz) {
        return new Waypoint(id, name, nextDimension, nx, ny, nz, color, visible, createdAt);
    }

    public Waypoint withColor(int next) {
        return new Waypoint(id, name, dimension, x, y, z, next, visible, createdAt);
    }

    public Waypoint withVisible(boolean next) {
        return new Waypoint(id, name, dimension, x, y, z, color, next, createdAt);
    }

    /** The waypoint's {@linkplain #symbolOf symbol}, shown on its marker. */
    public String symbol() {
        return symbolOf(name);
    }

    /**
     * The character a waypoint's marker shows: the first letter or digit of its name, in capitals
     * ("Pond" is P, "2nd base" is 2), or ? when it has none.
     */
    public static String symbolOf(String name) {
        return SharedWaypoint.symbolOf(name);
    }

    /** Whether another waypoint marks the same spot with the same name. */
    public boolean sameSpot(Waypoint other) {
        return other.dimension.equals(dimension)
                && other.x == x
                && other.y == y
                && other.z == z
                && other.name.equals(name);
    }

    public double distanceSq(double px, double py, double pz) {
        double dx = x + 0.5 - px;
        double dy = y + 0.5 - py;
        double dz = z + 0.5 - pz;
        return dx * dx + dy * dy + dz * dz;
    }
}
