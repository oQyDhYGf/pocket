package io.github.oqydhygf.pocket.visualization;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.oqydhygf.pocket.visualization.ProtectedRuns.Run;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProtectedRunsTest {
    @Test
    void protectsTheRangeBelowEachWallBlock() {
        assertEquals(List.of(new Run(10, 19)), ProtectedRuns.of(new int[] {20}, 10, -64, 320));
    }

    @Test
    void mergesOverlappingAndTouchingRanges() {
        assertEquals(List.of(new Run(10, 24)), ProtectedRuns.of(new int[] {25, 20}, 10, -64, 320));
        assertEquals(List.of(new Run(10, 29)), ProtectedRuns.of(new int[] {20, 30}, 10, -64, 320));
    }

    @Test
    void keepsSeparateRangesApart() {
        assertEquals(
                List.of(new Run(10, 19), new Run(31, 40)),
                ProtectedRuns.of(new int[] {41, 20}, 10, -64, 320));
    }

    @Test
    void clipsToTheWindowAndDropsRunsOutsideIt() {
        assertEquals(List.of(new Run(15, 19)), ProtectedRuns.of(new int[] {20, 100}, 10, 15, 50));
        assertEquals(List.of(), ProtectedRuns.of(new int[] {}, 10, 15, 50));
    }
}
