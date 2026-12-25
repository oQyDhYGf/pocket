package io.github.oqydhygf.pocket.visualization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

class PortalLinkingTest {
    private static final PortalLinking.Range OPEN =
            new PortalLinking.Range(-29_999_984, 29_999_983);

    /** A standing player (0.6 wide, 1.8 tall) entering a portal that runs along X. */
    private static PortalLinking.Targets targets(BlockPos min, BlockPos max, double scale) {
        return PortalLinking.targets(
                new PortalLinking.Source(min, max, Direction.Axis.X, 0.6, 1.8), scale, OPEN, OPEN);
    }

    @Test
    void overworldPortalScalesItsWholeEntryAreaIntoTheNether() {
        var targets = targets(new BlockPos(100, 64, 200), new BlockPos(101, 66, 200), 1 / 8.0);
        // Centers span 100.3..101.7 between the frame's sides, and 199.7..201.3 across the
        // portal, before dividing by 8. Feet stand at 64 up to 65.2, under the 3-tall top.
        assertEquals(new PortalLinking.Range(12, 12), targets.x());
        assertEquals(new PortalLinking.Range(64, 65), targets.y());
        assertEquals(new PortalLinking.Range(24, 25), targets.z());
    }

    @Test
    void netherPortalCoversEightTimesItsEntryAreaInTheOverworld() {
        var targets = targets(new BlockPos(10, 70, -5), new BlockPos(11, 72, -5), 8);
        // 10.3..11.7 becomes 82.4..93.6; -5.3..-3.7 becomes -42.4..-29.6.
        assertEquals(new PortalLinking.Range(82, 93), targets.x());
        assertEquals(new PortalLinking.Range(-43, -30), targets.z());
        assertEquals(new PortalLinking.Range(82 - 128, 93 + 128), targets.searchX(128));
    }

    @Test
    void theFrameLimitsTheAxisThePortalRunsAlong() {
        var source =
                new PortalLinking.Source(
                        new BlockPos(0, 70, 10),
                        new BlockPos(0, 74, 12),
                        Direction.Axis.Z,
                        0.6,
                        1.8);
        var targets = PortalLinking.targets(source, 1, OPEN, OPEN);
        assertEquals(new PortalLinking.Range(-1, 1), targets.x(), "Across: either side reaches in");
        assertEquals(new PortalLinking.Range(10, 12), targets.z(), "Along: 10.3..12.7");
        assertEquals(new PortalLinking.Range(70, 73), targets.y());
    }

    @Test
    void openUpperEndNeverReachesTheNextBlock() {
        assertEquals(new PortalLinking.Range(0, 15), PortalLinking.across(0, 1, 0, 8));
        assertEquals(new PortalLinking.Range(-1, 0), PortalLinking.across(-8, 7, 0, 1 / 8.0));
        // Touching the frame is allowed, so the framed end is closed.
        assertEquals(new PortalLinking.Range(0, 16), PortalLinking.framed(0, 1, 0, 8));
    }

    @Test
    void targetsAreClampedIntoTheDestinationBorder() {
        var border = new PortalLinking.Range(-100, 99);
        var targets =
                PortalLinking.targets(
                        new PortalLinking.Source(
                                new BlockPos(500, 64, 0),
                                new BlockPos(501, 66, 0),
                                Direction.Axis.X,
                                0.6,
                                1.8),
                        8,
                        border,
                        border);
        assertEquals(new PortalLinking.Range(99, 99), targets.x());
    }

    private static List<PortalLinking.Candidate> blocks(BlockPos... positions) {
        List<PortalLinking.Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < positions.length; i++)
            candidates.add(PortalLinking.Candidate.block(positions[i], i));
        return candidates;
    }

    @Test
    void searchIsASquareOverTheWholeHeight() {
        BlockPos center = new BlockPos(0, 64, 0);
        assertEquals(0, PortalLinking.closest(center, blocks(new BlockPos(16, -60, 16)), 16));
        assertEquals(-1, PortalLinking.closest(center, blocks(new BlockPos(17, 64, 0)), 16));
    }

    @Test
    void nearestBlockWinsAndTiesGoToTheLowest() {
        BlockPos center = new BlockPos(0, 64, 0);
        assertEquals(
                1,
                PortalLinking.closest(
                        center, blocks(new BlockPos(0, 70, 0), new BlockPos(0, 58, 0)), 16));
        assertEquals(
                1,
                PortalLinking.closest(
                        center, blocks(new BlockPos(0, 64, 10), new BlockPos(3, 64, 0)), 16));
    }

    @Test
    void aWholePortalBoxPicksLikeItsSingleBlocks() {
        // Two 2x3 portals; each box must win exactly where one of its blocks would.
        BlockPos aMin = new BlockPos(5, 65, 3), aMax = new BlockPos(6, 67, 3);
        BlockPos bMin = new BlockPos(-12, 63, 1), bMax = new BlockPos(-11, 65, 1);
        List<PortalLinking.Candidate> boxes =
                List.of(
                        new PortalLinking.Candidate(aMin, aMax, 0),
                        new PortalLinking.Candidate(bMin, bMax, 1));
        List<PortalLinking.Candidate> single = new ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(aMin, aMax))
            single.add(PortalLinking.Candidate.block(pos.immutable(), 0));
        for (BlockPos pos : BlockPos.betweenClosed(bMin, bMax))
            single.add(PortalLinking.Candidate.block(pos.immutable(), 1));
        for (int x = -30; x <= 30; x += 3)
            for (int y = 55; y <= 75; y += 4)
                for (int z = -20; z <= 20; z += 5) {
                    BlockPos center = new BlockPos(x, y, z);
                    assertEquals(
                            PortalLinking.closest(center, single, 16),
                            PortalLinking.closest(center, boxes, 16),
                            "At " + center);
                }
    }

    @Test
    void wideEntryAreaCanReachDifferentPortals() {
        var targets = targets(new BlockPos(0, 64, 0), new BlockPos(1, 66, 0), 8);
        var links =
                PortalLinking.links(
                        targets, blocks(new BlockPos(-20, 64, 4), new BlockPos(30, 64, 4)), 128);
        assertEquals(Set.of(0, 1), links.chosen());
        assertFalse(links.buildsNew());
    }

    @Test
    void reportsEntryPositionsThatWouldBuildANewPortal() {
        var targets = targets(new BlockPos(0, 64, 0), new BlockPos(1, 66, 0), 1 / 8.0);
        var links = PortalLinking.links(targets, blocks(new BlockPos(40, 64, 0)), 16);
        assertTrue(links.chosen().isEmpty());
        assertTrue(links.buildsNew());
    }

    @Test
    void largePortalsAreSampledWithinBudgetKeepingTheCorners() {
        var targets = targets(new BlockPos(0, 0, 0), new BlockPos(20, 20, 0), 8);
        var samples = PortalLinking.samples(targets);
        assertTrue(samples.size() <= PortalLinking.MAX_SAMPLES, "samples: " + samples.size());
        assertTrue(
                samples.contains(
                        new BlockPos(targets.x().min(), targets.y().min(), targets.z().min())));
        assertTrue(
                samples.contains(
                        new BlockPos(targets.x().max(), targets.y().max(), targets.z().max())));
    }

    @Test
    void thinAxesDoNotBreakTheSampleBudget() {
        var targets =
                new PortalLinking.Targets(
                        new PortalLinking.Range(0, 99_999),
                        new PortalLinking.Range(64, 65),
                        new PortalLinking.Range(0, 1));
        var samples = PortalLinking.samples(targets);
        assertTrue(samples.size() <= PortalLinking.MAX_SAMPLES, "samples: " + samples.size());
        assertTrue(
                samples.contains(
                        new BlockPos(targets.x().min(), targets.y().min(), targets.z().min())));
        assertTrue(
                samples.contains(
                        new BlockPos(targets.x().max(), targets.y().max(), targets.z().max())));
    }
}
