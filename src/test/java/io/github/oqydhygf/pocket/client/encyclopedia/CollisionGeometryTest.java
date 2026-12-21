package io.github.oqydhygf.pocket.client.encyclopedia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

class CollisionGeometryTest {
    @Test
    void internalSubdivisionsAreRetainedWithoutInventingExposedSurfaces() {
        var cells =
                new ArrayList<>(
                        List.of(new AABB(0, 0, 0, 0.25, 1, 1), new AABB(0.25, 0, 0, 1, 1, 1)));
        var geometry = new CollisionGeometry(List.of(new AABB(0, 0, 0, 1, 1, 1)), cells);
        cells.clear();
        assertEquals(2, geometry.internalBoxes().size());
        assertEquals(1, geometry.boxes().size());
        assertEquals(16, geometry.width());
        for (Direction direction : Direction.values())
            assertEquals(List.of(0.0), geometry.face(direction).pixels());
    }

    @Test
    void complexUnionKeepsExactCavitySurfaces() {
        var boxes = new ArrayList<AABB>();
        for (int i = 0; i < 100; i++) {
            double edge = i / 100.0;
            boxes.add(new AABB(edge, 0, edge, edge + 0.005, 0.25, edge + 0.005));
            boxes.add(new AABB(edge, 0.75, edge, edge + 0.005, 1, edge + 0.005));
        }
        var geometry = new CollisionGeometry(boxes);
        assertEquals(List.of(0.0, 12.0), geometry.face(Direction.UP).pixels());
        assertEquals(List.of(0.0, 12.0), geometry.face(Direction.DOWN).pixels());
        assertEquals(0.9975, geometry.face(Direction.UP).openFraction(), 1e-10);
    }

    @Test
    void negationAppliesToAllSideMeasurementsTogether() {
        var geometry = new CollisionGeometry(List.of(new AABB(0.125, 0, 0, 0.625, 1, 1)));
        var gaps = geometry.sideGaps();
        assertEquals(List.of(0.0, 2.0, 6.0), gaps.samples());
        var filter = new PropertyFilter(null, 2.0, 2.0);
        assertTrue(filter.matches(gaps));
        assertFalse(filter.withNegated(true).matches(gaps));
        assertTrue(new PropertyFilter(null, 3.0, 5.0).withNegated(true).matches(gaps));
    }

    @Test
    void honeyRetainsItsOnePixelSideAndTopInsets() {
        CollisionGeometry geometry =
                new CollisionGeometry(
                        List.of(new AABB(1.0 / 16, 0, 1.0 / 16, 15.0 / 16, 15.0 / 16, 15.0 / 16)));
        assertEquals(14, geometry.width());
        assertEquals(15, geometry.height());
        assertEquals(List.of(1.0), geometry.face(Direction.UP).pixels());
        assertEquals(List.of(0.0), geometry.face(Direction.DOWN).pixels());
        assertEquals(1, geometry.sideGaps().min());
        assertEquals(1, geometry.sideGaps().max());
    }

    @Test
    void aHollowShapeIncludesItsFloorInsteadOfJustTheOuterBoundingBox() {
        CollisionGeometry geometry =
                new CollisionGeometry(
                        List.of(
                                new AABB(0, 0, 0, 1, 0.25, 1),
                                new AABB(0, 0.25, 0, 0.125, 1, 1),
                                new AABB(0.875, 0.25, 0, 1, 1, 1),
                                new AABB(0.125, 0.25, 0, 0.875, 1, 0.125),
                                new AABB(0.125, 0.25, 0.875, 0.875, 1, 1)));
        assertEquals(List.of(0.0, 12.0), geometry.face(Direction.UP).pixels());
        assertEquals(List.of(0.0), geometry.face(Direction.DOWN).pixels());
        assertEquals(List.of(0.0, 14.0), geometry.face(Direction.WEST).pixels());
        assertEquals(0, geometry.face(Direction.UP).openFraction());
        assertTrue(
                new PropertyFilter(null, 12.0, 12.0).matches(geometry.face(Direction.UP).value()));
        assertFalse(
                new PropertyFilter(null, 6.0, 6.0).matches(geometry.face(Direction.UP).value()),
                "The range summary must not invent a surface inside a cavity");
    }

    @Test
    void overlappingAndTouchingBoxesDoNotInventInternalFaces() {
        CollisionGeometry geometry =
                new CollisionGeometry(
                        List.of(
                                new AABB(0, 0, 0, 1, 0.5, 1),
                                new AABB(0, 0.25, 0, 1, 0.75, 1),
                                new AABB(0, 0.75, 0, 1, 1, 1)));
        for (Direction face : Direction.values())
            assertEquals(List.of(0.0), geometry.face(face).pixels());
    }

    @Test
    void disconnectedInternalSurfacesAndSubpixelCoordinatesArePreserved() {
        CollisionGeometry geometry =
                new CollisionGeometry(
                        List.of(
                                new AABB(0.125, 0, 0.125, 0.875, 0.125, 0.875),
                                new AABB(0.125, 0.75, 0.125, 0.875, 0.96875, 0.875)));
        assertEquals(List.of(0.5, 14.0), geometry.face(Direction.UP).pixels());
        assertEquals(List.of(0.0, 12.0), geometry.face(Direction.DOWN).pixels());
        assertEquals(0.4375, geometry.face(Direction.UP).openFraction());
    }

    @Test
    void emptyShapesAreUnavailableAndOverhangsHaveNegativeGaps() {
        CollisionGeometry empty = new CollisionGeometry(List.of());
        assertEquals(0, empty.width());
        assertFalse(empty.face(Direction.UP).value().available());
        assertEquals(1, empty.face(Direction.UP).openFraction());
        CollisionGeometry tall = new CollisionGeometry(List.of(new AABB(0, 0, 0, 1, 1.5, 1)));
        assertEquals(24, tall.height());
        assertEquals(List.of(-8.0), tall.face(Direction.UP).pixels());
    }
}
