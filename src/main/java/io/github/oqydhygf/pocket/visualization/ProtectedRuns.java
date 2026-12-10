package io.github.oqydhygf.pocket.visualization;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The heights a column's wall blocks protect: each wall block at {@code y} protects the {@code
 * range} blocks below it, {@code y - range} to {@code y - 1}. Overlapping or touching ranges merge
 * into one run.
 */
public final class ProtectedRuns {
    /** Inclusive heights. */
    public record Run(int minY, int maxY) {}

    private ProtectedRuns() {}

    /** The protected runs of one column, clipped to {@code windowMin..windowMax}, lowest first. */
    public static List<Run> of(int[] walls, int range, int windowMin, int windowMax) {
        int[] sorted = walls.clone();
        Arrays.sort(sorted);
        List<Run> runs = new ArrayList<>();
        int runMin = 0;
        int runMax = 0;
        boolean open = false;
        for (int wall : sorted) {
            int low = wall - range;
            int high = wall - 1;
            if (open && low <= runMax + 1) {
                runMax = Math.max(runMax, high);
                continue;
            }
            if (open) clip(runs, runMin, runMax, windowMin, windowMax);
            runMin = low;
            runMax = high;
            open = true;
        }
        if (open) clip(runs, runMin, runMax, windowMin, windowMax);
        return runs;
    }

    private static void clip(List<Run> runs, int min, int max, int windowMin, int windowMax) {
        int low = Math.max(min, windowMin);
        int high = Math.min(max, windowMax);
        if (low <= high) runs.add(new Run(low, high));
    }
}
