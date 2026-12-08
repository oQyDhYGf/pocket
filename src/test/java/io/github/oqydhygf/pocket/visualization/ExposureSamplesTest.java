package io.github.oqydhygf.pocket.visualization;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class ExposureSamplesTest {
    @Test
    void unitCubeIncludesAllSixtyFourThirdIntervalPoints() {
        var points = ExposureSamples.points(new AABB(0, 0, 0, 1, 1, 1));
        assertEquals(64, points.size());
        assertEquals(Vec3.ZERO, points.getFirst());
        assertEquals(new Vec3(1, 1, 1), points.getLast());
        for (Vec3 point : points) {
            assertEquals(Math.rint(point.x * 3), point.x * 3, 1e-12);
            assertEquals(Math.rint(point.y * 3), point.y * 3, 1e-12);
            assertEquals(Math.rint(point.z * 3), point.z * 3, 1e-12);
        }
    }

    @Test
    void playerSizedBoxUsesFortyFiveSamplesAndWorldSpaceHorizontalOffsets() {
        var points = ExposureSamples.points(new AABB(0, 0, 0, 0.6, 1.8, 0.6));
        assertEquals(45, points.size());
        assertEquals(1.0 / 22, points.getFirst().x, 1e-12);
        assertEquals(0, points.getFirst().y);
        assertEquals(1.0 / 22, points.getFirst().z, 1e-12);
        assertEquals(13.0 / 22, points.getLast().x, 1e-12);
        assertEquals(36.0 / 23, points.getLast().y, 1e-12);
        assertEquals(13.0 / 22, points.getLast().z, 1e-12);
        assertEquals(12, ExposureSamples.points(new AABB(0, 0, 0, 0.3, 0.9, 0.3)).size());
        assertEquals(8, ExposureSamples.points(new AABB(0, 0, 0, 0.25, 0.25, 0.25)).size());
    }

    @Test
    void translatedBoundsKeepTheSameSamplingPatternAtNegativeCoordinates() {
        AABB box = new AABB(0, 0, 0, 0.6, 1.8, 0.6);
        Vec3 offset = new Vec3(-14.7, 5.25, -0.25);
        var original = ExposureSamples.points(box);
        var moved = ExposureSamples.points(box.move(offset));
        assertEquals(original.size(), moved.size());
        for (int i = 0; i < original.size(); i++)
            assertEquals(0, original.get(i).add(offset).distanceTo(moved.get(i)), 1e-12);
    }

    @Test
    void rangeUsesEntityOriginAndTwiceThePowerIncludingTheBoundary() {
        assertTrue(ExposureSamples.inRange(new Vec3(8, 0, 0), Vec3.ZERO, 4));
        assertFalse(ExposureSamples.inRange(new Vec3(8.000001, 0, 0), Vec3.ZERO, 4));
        assertTrue(ExposureSamples.inRange(new Vec3(0, -3, 4), Vec3.ZERO, 2.5F));
        assertFalse(ExposureSamples.inRange(Vec3.ZERO, Vec3.ZERO, 0));
        assertFalse(ExposureSamples.inRange(Vec3.ZERO, Vec3.ZERO, Float.NaN));
    }

    @Test
    void pointBudgetsAdmitWholeExactGridsIncludingNonIntegralStepCounts() {
        AABB box = new AABB(0, 0, 0, 0.6, 1.8, 0.6);
        var complete = ExposureSamples.points(box);
        assertTrue(ExposureSamples.points(box, 0).isEmpty());
        assertTrue(ExposureSamples.points(box, -1).isEmpty());
        assertTrue(ExposureSamples.points(box, complete.size() - 1).isEmpty());
        assertEquals(complete, ExposureSamples.points(box, complete.size()));
        assertEquals(complete, ExposureSamples.points(box, Integer.MAX_VALUE));
        AABB cube = new AABB(0, 0, 0, 1, 1, 1);
        assertTrue(ExposureSamples.points(cube, 63).isEmpty());
        assertEquals(64, ExposureSamples.points(cube, 64).size());
    }

    @Test
    void invalidOrExtremeBoxesCannotCreateUnboundedGrids() {
        assertTrue(
                ExposureSamples.points(new AABB(0, 0, 0, Double.POSITIVE_INFINITY, 1, 1))
                        .isEmpty());
        assertTrue(ExposureSamples.points(new AABB(0, 0, 0, 1000, 1000, 1000)).isEmpty());
        assertFalse(ExposureSamples.points(new AABB(0, 0, 0, 16, 8, 16)).isEmpty());
    }
}
