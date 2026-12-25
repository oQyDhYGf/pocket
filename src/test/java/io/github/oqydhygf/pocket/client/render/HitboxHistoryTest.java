package io.github.oqydhygf.pocket.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

class HitboxHistoryTest {
    @Test
    void currentHitboxIsAddedWithoutReplacingAnyPastTicks() {
        var history = new HitboxHistory();
        for (int tick = 10; tick <= 13; tick++) history.record(tick, box(tick), 3);
        var boxes = history.boxes(13, 3, box(13));
        assertEquals(List.of(box(10), box(11), box(12), box(13)), HitboxHistory.bounds(boxes));
        assertEquals(List.of(box(10), box(11), box(12)), positions(history, 13, 3));
        assertEquals(
                List.of(box(12), box(13)), HitboxHistory.bounds(history.boxes(13, 1, box(13))));
    }

    @Test
    void currentHitboxWorksBeforeAnyTicksAndUpdatesWhileFrozenWithoutRecordingHistory() {
        var history = new HitboxHistory();
        var first = history.boxes(0, 20, box(0));
        assertEquals(List.of(box(0)), HitboxHistory.bounds(first));
        org.junit.jupiter.api.Assertions.assertSame(
                first.getFirst(), history.boxes(0, 20, box(0)).getFirst());
        assertEquals(List.of(box(99)), HitboxHistory.bounds(history.boxes(0, 20, box(99))));
        assertEquals(List.of(box(0)), HitboxHistory.bounds(first));
        assertTrue(positions(history, 0, 20).isEmpty());
        history.record(1, box(1), 20);
        assertTrue(positions(history, 1, 20).isEmpty());
    }

    @Test
    void currentChangesDoNotRewriteHistoryAndIdenticalBoxesSharePreparedGeometry() {
        var history = new HitboxHistory();
        history.record(1, box(0), 3);
        history.record(2, box(0), 3);
        var stationary = history.boxes(2, 3, box(0));
        org.junit.jupiter.api.Assertions.assertSame(stationary.getFirst(), stationary.getLast());
        assertEquals(List.of(box(0), box(99)), HitboxHistory.bounds(history.boxes(2, 3, box(99))));
        history.record(3, box(3), 3);
        assertEquals(List.of(box(0), box(0)), positions(history, 3, 3));
    }

    @Test
    void preservesPastBoundsAndDimensionsWithoutIncludingTheCurrentTick() {
        var history = new HitboxHistory();
        AABB adult = new AABB(-0.4, 4, 2.6, 0.4, 5.8, 3.4);
        AABB baby = new AABB(2, 4, 3, 2.4, 4.9, 3.4);
        history.record(10, adult, 20);
        assertTrue(positions(history, 10, 20).isEmpty());
        history.record(11, baby, 20);
        assertEquals(List.of(adult), positions(history, 11, 20));
        history.record(12, baby.move(1, 0, 0), 20);
        assertEquals(List.of(adult, baby), positions(history, 12, 20));
    }

    @Test
    void rendersEveryPreviousTickInTheWindowAndShrinksToTheConfiguredCount() {
        var history = new HitboxHistory();
        for (int tick = 0; tick <= 10; tick++) history.record(tick, box(tick), 6);
        assertEquals(
                List.of(box(4), box(5), box(6), box(7), box(8), box(9)), positions(history, 10, 6));
        assertEquals(List.of(box(8), box(9)), positions(history, 10, 2));
        assertEquals(List.of(box(9)), positions(history, 10, 1));
        assertTrue(positions(history, 10, 0).isEmpty());
        assertEquals(List.of(box(10)), HitboxHistory.bounds(history.boxes(10, 0, box(10))));
        assertTrue(positions(history, 100, 20).isEmpty());
    }

    @Test
    void pausedUpdatesDoNotDuplicateSamplesAndALargerWindowCannotRestoreExpiredOnes() {
        var history = new HitboxHistory();
        history.record(1, box(1), 2);
        history.record(1, box(99), 2);
        history.record(2, box(2), 2);
        assertEquals(List.of(box(1)), positions(history, 2, 2));
        history.record(3, box(3), 2);
        history.record(4, box(4), 2);
        assertEquals(List.of(box(2), box(3)), positions(history, 4, 100));
    }

    private static AABB box(int tick) {
        return new AABB(tick, 0, 0, tick + 0.5, 1, 0.5);
    }

    @Test
    void preparedBoundsReuseStorageWithoutRemovingRepeatedTranslucentDraws() {
        var history = new HitboxHistory();
        for (int tick = 0; tick <= 1200; tick++) history.record(tick, box(0), 1200);
        var boxes = history.boxes(1200, 1200, null);
        assertEquals(1200, boxes.size());
        assertEquals(1200, HitboxHistory.bounds(boxes).size());
        for (var box : boxes) org.junit.jupiter.api.Assertions.assertSame(boxes.getFirst(), box);
        var before = positions(history, 1200, 1200);
        history.record(1201, box(1), 1);
        assertEquals(1200, before.size());
        assertEquals(List.of(box(0)), positions(history, 1201, 1));
    }

    private static List<AABB> positions(HitboxHistory history, long tick, int pastTicks) {
        return HitboxHistory.bounds(history.boxes(tick, pastTicks, null));
    }
}
