package io.github.oqydhygf.pocket.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

class EntityTrackerTest {
    @Test
    void intersectionCellsCoverEveryIntersectedSpaceAcrossNegativeCoordinates() {
        AABB box = new AABB(-0.3, 4.2, -1, 0.3, 5.8, 0.2);
        var cells = cells(box);
        assertEquals(8, cells.size());
        for (int x : new int[] {-1, 0})
            for (int y : new int[] {4, 5})
                for (int z : new int[] {-1, 0}) assertTrue(cells.contains(new BlockPos(x, y, z)));
    }

    @Test
    void touchingAFaceDoesNotIncludeTheNeighborAndTinyOverlapsStillCount() {
        assertEquals(Set.of(new BlockPos(-1, 4, 0)), cells(new AABB(-1, 4, 0, 0, 5, 1)));
        assertEquals(2, cells(new AABB(-1, 4, 0, 0.000000001, 5, 1)).size());
        assertEquals(2, cells(new AABB(-1.000000001, 4, 0, 0, 5, 1)).size());
    }

    @Test
    void emptyBoundsOccupyNoCells() {
        assertTrue(cells(new AABB(0, 0, 0, 0, 2, 1)).isEmpty());
        assertTrue(cells(new AABB(-0.2, 0.5, 0, 0.2, 0.5, 1)).isEmpty());
    }

    @Test
    void oversizedAndOverflowingGridsAreRejectedBeforeTraversal() {
        for (AABB box :
                new AABB[] {
                    new AABB(-33.02, 0, -33.02, 33.02, 66.04, 33.02),
                    new AABB(-528.32, 0, -528.32, 528.32, 1056.64, 528.32),
                    new AABB(
                            -2_000_000_000,
                            -2_000_000_000,
                            -2_000_000_000,
                            2_000_000_000,
                            2_000_000_000,
                            2_000_000_000),
                    new AABB(-Double.MAX_VALUE, 0, 0, Double.MAX_VALUE, 1, 1),
                    new AABB(0, 0, 0, EntityTracker.MAX_INTERSECTION_CELLS + 1, 1, 1)
                }) {
            assertFalse(EntityTracker.intersectedBlocks(box).iterator().hasNext());
        }
    }

    @Test
    void nonFiniteAndUnrepresentableCoordinatesAreRejected() {
        for (AABB box :
                new AABB[] {
                    new AABB(Double.NaN, 0, 0, 1, 1, 1),
                    new AABB(0, 0, 0, 1, Double.POSITIVE_INFINITY, 1),
                    new AABB(0, 0, Double.NEGATIVE_INFINITY, 1, 1, 1),
                    new AABB(1E100, 0, 0, 2E100, 1, 1),
                    new AABB(-2E100, 0, 0, -1E100, 1, 1)
                }) {
            assertFalse(EntityTracker.intersectedBlocks(box).iterator().hasNext());
        }
        assertEquals(
                Set.of(new BlockPos(Integer.MAX_VALUE, 0, 0)),
                cells(new AABB(Integer.MAX_VALUE, 0, 0, (double) Integer.MAX_VALUE + 1, 1, 1)));
        assertEquals(
                Set.of(new BlockPos(Integer.MIN_VALUE, 0, 0)),
                cells(new AABB(Integer.MIN_VALUE, 0, 0, (double) Integer.MIN_VALUE + 1, 1, 1)));
    }

    @Test
    void traversalAndGeometryShareOneBudgetAcrossEntitiesAndResetForEachFrame() {
        var first = new AABB(0, 0, 0, EntityTracker.MAX_INTERSECTION_CELLS, 1, 1);
        var next = first.move(EntityTracker.MAX_INTERSECTION_CELLS, 0, 0);
        var frame = new EntityTracker.IntersectionFrame();
        var drawn = new HashSet<BlockPos>();
        frame.emit(first, cell -> assertTrue(drawn.add(cell.immutable())));
        assertEquals(EntityTracker.MAX_INTERSECTION_CELLS, drawn.size());
        frame.emit(next, cell -> fail("The frame budget must apply across entities"));
        var followingFrame = new EntityTracker.IntersectionFrame();
        followingFrame.emit(next, cell -> assertTrue(drawn.add(cell.immutable())));
        assertEquals(EntityTracker.MAX_INTERSECTION_CELLS * 2, drawn.size());
    }

    @Test
    void duplicateCellsStillConsumeTheTraversalBudget() {
        var overlap = new AABB(0, 0, 0, EntityTracker.MAX_INTERSECTION_CELLS / 2, 1, 1);
        var frame = new EntityTracker.IntersectionFrame();
        var drawn = new HashSet<BlockPos>();
        frame.emit(overlap, cell -> assertTrue(drawn.add(cell.immutable())));
        frame.emit(overlap, cell -> fail("Overlapping cells must be drawn only once"));
        frame.emit(
                new AABB(-1, 0, 0, 0, 1, 1),
                cell -> fail("Duplicate visits must count against the frame budget"));
        assertEquals(EntityTracker.MAX_INTERSECTION_CELLS / 2, drawn.size());
    }

    @Test
    void gridsThatCannotFitAreOmittedWholeAndLeaveRoomForSmallerEntities() {
        var frame = new EntityTracker.IntersectionFrame();
        frame.emit(
                new AABB(-528.32, 0, -528.32, 528.32, 1056.64, 528.32),
                cell -> fail("A billion-cell grid must be rejected before enumeration"));
        var drawn = new HashSet<BlockPos>();
        frame.emit(new AABB(0, 0, 0, 1, 1, 1), cell -> drawn.add(cell.immutable()));
        frame.emit(
                new AABB(0, 0, 0, EntityTracker.MAX_INTERSECTION_CELLS, 1, 1),
                cell -> fail("A grid that cannot fit must not be partially drawn"));
        frame.emit(new AABB(-1, 0, 0, 0, 1, 1), cell -> drawn.add(cell.immutable()));
        assertEquals(Set.of(new BlockPos(0, 0, 0), new BlockPos(-1, 0, 0)), drawn);
    }

    private static Set<BlockPos> cells(AABB box) {
        var result = new HashSet<BlockPos>();
        EntityTracker.intersectedBlocks(box).forEach(cell -> result.add(cell.immutable()));
        return result;
    }
}
