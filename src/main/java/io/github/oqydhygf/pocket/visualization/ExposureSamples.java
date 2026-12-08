package io.github.oqydhygf.pocket.visualization;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** The exact grid and world-space X/Z offsets used by ServerExplosion.getSeenPercent. */
public final class ExposureSamples {
    // Bound work for invalid or extreme modded hitboxes without drawing a misleading partial grid.
    public static final int MAX_POINTS = 65_536;

    private ExposureSamples() {}

    public static List<Vec3> points(AABB box) {
        return points(box, MAX_POINTS);
    }

    /** Omit the entire grid if it cannot fit; partial grids would distort exposure percentages. */
    public static List<Vec3> points(AABB box, int budget) {
        int limit = Math.clamp(budget, 0, MAX_POINTS);
        if (limit == 0) return List.of();
        if (!Double.isFinite(box.minX)
                || !Double.isFinite(box.minY)
                || !Double.isFinite(box.minZ)
                || !Double.isFinite(box.maxX)
                || !Double.isFinite(box.maxY)
                || !Double.isFinite(box.maxZ)) return List.of();
        double xs = 1.0 / (box.getXsize() * 2.0 + 1.0);
        double ys = 1.0 / (box.getYsize() * 2.0 + 1.0);
        double zs = 1.0 / (box.getZsize() * 2.0 + 1.0);
        if (xs <= 0 || ys <= 0 || zs <= 0) return List.of();
        // Count with vanilla's repeated addition, including its floating-point endpoints.
        int nx = steps(xs, limit);
        if (nx == 0) return List.of();
        int ny = steps(ys, limit / nx);
        if (ny == 0) return List.of();
        int nz = steps(zs, limit / nx / ny);
        if (nz == 0) return List.of();
        double xOffset = (1.0 - Math.floor(1.0 / xs) * xs) / 2.0;
        double zOffset = (1.0 - Math.floor(1.0 / zs) * zs) / 2.0;
        var points = new ArrayList<Vec3>(nx * ny * nz);
        for (double x = 0; x <= 1; x += xs)
            for (double y = 0; y <= 1; y += ys)
                for (double z = 0; z <= 1; z += zs)
                    points.add(
                            new Vec3(
                                    Mth.lerp(x, box.minX, box.maxX) + xOffset,
                                    Mth.lerp(y, box.minY, box.maxY),
                                    Mth.lerp(z, box.minZ, box.maxZ) + zOffset));
        return List.copyOf(points);
    }

    private static int steps(double step, int limit) {
        int count = 0;
        for (double fraction = 0; fraction <= 1; fraction += step) if (++count > limit) return 0;
        return count;
    }

    public static boolean inRange(Vec3 entityPosition, Vec3 center, float power) {
        double radius = (double) power * 2;
        return Float.isFinite(power)
                && power >= 1.0E-5F
                && entityPosition.distanceToSqr(center) <= radius * radius;
    }
}
