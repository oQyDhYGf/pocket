package io.github.oqydhygf.pocket.sync;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class SentEntitiesTest {
    private static final UUID A = new UUID(0, 1);
    private static final UUID B = new UUID(0, 2);

    private static EntitySnapshot box(UUID id, double x) {
        return new EntitySnapshot(id, new AABB(x, 0, 0, x + 1, 1, 1), null);
    }

    private static EntitySnapshot detailed(UUID id, double x, int tickCount) {
        return new EntitySnapshot(
                id,
                new AABB(x, 0, 0, x + 1, 1, 1),
                new EntitySnapshot.Details(
                        new Vec3(x, 0, 0),
                        Vec3.ZERO,
                        0,
                        0,
                        true,
                        tickCount,
                        Float.NaN,
                        Float.NaN,
                        Double.NaN,
                        null));
    }

    @Test
    void firstReportIsFullThenOnlyChangesAreSent() {
        var sent = new SentEntities();
        var first = sent.report(10, List.of(box(A, 0), box(B, 0)));
        assertTrue(first.full());
        assertEquals(List.of(box(A, 0), box(B, 0)), first.changed());

        var second = sent.report(11, List.of(box(A, 0), box(B, 1)));
        assertFalse(second.full());
        assertEquals(List.of(box(B, 1)), second.changed());
        assertEquals(List.of(), second.removed());

        var unchanged = sent.report(12, List.of(box(A, 0), box(B, 1)));
        assertEquals(List.of(), unchanged.changed());
        assertEquals(12, unchanged.gameTime());
    }

    @Test
    void entitiesThatLeaveAreRemovedAndSentAgainWhenTheyReturn() {
        var sent = new SentEntities();
        sent.report(1, List.of(box(A, 0), box(B, 0)));
        var gone = sent.report(2, List.of(box(A, 0)));
        assertEquals(List.of(B), gone.removed());
        assertEquals(List.of(), gone.changed());
        var back = sent.report(3, List.of(box(A, 0), box(B, 0)));
        assertEquals(List.of(box(B, 0)), back.changed());
    }

    @Test
    void tickCountsThatFollowTheGameTimeAreNotChanges() {
        var sent = new SentEntities();
        sent.report(100, List.of(detailed(A, 0, 40)));
        assertEquals(List.of(), sent.report(101, List.of(detailed(A, 0, 41))).changed());
        assertEquals(List.of(), sent.report(105, List.of(detailed(A, 0, 45))).changed());
        // A tick count that fell behind (the entity did not tick) is reported.
        assertEquals(
                List.of(detailed(A, 0, 45)),
                sent.report(106, List.of(detailed(A, 0, 45))).changed());
        assertEquals(List.of(), sent.report(107, List.of(detailed(A, 0, 46))).changed());
    }

    @Test
    void becomingInspectedIsAChange() {
        var sent = new SentEntities();
        sent.report(1, List.of(box(A, 0)));
        assertEquals(1, sent.report(2, List.of(detailed(A, 0, 5))).changed().size());
    }

    @Test
    void advancingMovesOnlyTheTickCount() {
        assertEquals(detailed(A, 3, 12), detailed(A, 3, 7).advancedBy(5));
        assertEquals(box(A, 3), box(A, 3).advancedBy(5));
    }
}
