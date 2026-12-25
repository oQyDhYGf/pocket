package io.github.oqydhygf.pocket.client.scan;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * The chunks of a scan's area that it has yet to check, as runs along each chunk row, so the map
 * can stripe them without testing every chunk it shows each frame.
 */
public final class PendingRuns {
    /** More chunks than any area may span (see BlockScanner#MAX_AREA_CHUNKS), for older saves. */
    private static final long MAX_CHUNKS = 4 * BlockScanner.MAX_AREA_CHUNKS;

    private static final int[] NONE = {};

    private final int minCz;
    private final int[][] rows;

    private PendingRuns(int minCz, int[][] rows) {
        this.minCz = minCz;
        this.rows = rows;
    }

    /**
     * The chunks within {@code bounds} that {@code areas} have yet to check, or null when there are
     * none (or when they would span far more than any area can).
     */
    static @Nullable PendingRuns of(BlockScanner.Bounds bounds, List<ScanWorld.Area> areas) {
        int minCx = Integer.MAX_VALUE, minCz = Integer.MAX_VALUE;
        int maxCx = Integer.MIN_VALUE, maxCz = Integer.MIN_VALUE;
        for (ScanWorld.Area area : areas) {
            minCx = Math.min(minCx, area.bounds.minX() >> 4);
            minCz = Math.min(minCz, area.bounds.minZ() >> 4);
            maxCx = Math.max(maxCx, area.bounds.maxX() >> 4);
            maxCz = Math.max(maxCz, area.bounds.maxZ() >> 4);
        }
        minCx = Math.max(minCx, bounds.minX() >> 4);
        minCz = Math.max(minCz, bounds.minZ() >> 4);
        maxCx = Math.min(maxCx, bounds.maxX() >> 4);
        maxCz = Math.min(maxCz, bounds.maxZ() >> 4);
        if (minCx > maxCx || minCz > maxCz) return null;
        int width = maxCx - minCx + 1, height = maxCz - minCz + 1;
        if ((long) width * height > MAX_CHUNKS) return null;
        BitSet pending = new BitSet(width * height);
        for (ScanWorld.Area area : areas) {
            int x0 = Math.max(minCx, area.bounds.minX() >> 4);
            int x1 = Math.min(maxCx, area.bounds.maxX() >> 4);
            int z0 = Math.max(minCz, area.bounds.minZ() >> 4);
            int z1 = Math.min(maxCz, area.bounds.maxZ() >> 4);
            for (int cz = z0; cz <= z1; cz++) {
                for (int cx = x0; cx <= x1; cx++) {
                    if (!area.checked.contains(ChunkPos.pack(cx, cz)))
                        pending.set((cz - minCz) * width + cx - minCx);
                }
            }
        }
        if (pending.isEmpty()) return null;
        int[][] rows = new int[height][];
        IntArrayList runs = new IntArrayList();
        for (int row = 0; row < height; row++) {
            runs.clear();
            int base = row * width, end = base + width;
            for (int from = pending.nextSetBit(base);
                    from >= 0 && from < end;
                    from = pending.nextSetBit(from)) {
                int to = Math.min(end, pending.nextClearBit(from));
                runs.add(minCx + from - base);
                runs.add(minCx + to - 1 - base);
                from = to;
            }
            rows[row] = runs.isEmpty() ? NONE : runs.toIntArray();
        }
        return new PendingRuns(minCz, rows);
    }

    /** The first chunk row that may hold pending chunks. */
    public int minCz() {
        return minCz;
    }

    /** The last chunk row that may hold pending chunks. */
    public int maxCz() {
        return minCz + rows.length - 1;
    }

    /**
     * The runs of pending chunks along chunk row {@code cz}: pairs of the first and last chunk x of
     * each, from west to east.
     */
    public int[] row(int cz) {
        int i = cz - minCz;
        return i < 0 || i >= rows.length ? NONE : rows[i];
    }

    /**
     * The runs of chunks pending in any of the {@code count} chunk rows from {@code cz} on, as
     * {@link #row} gives them.
     */
    public int[] rows(int cz, int count) {
        if (count == 1) return row(cz);
        List<int[]> runs = new ArrayList<>();
        for (int z = cz; z < cz + count; z++) {
            int[] row = row(z);
            for (int i = 0; i < row.length; i += 2) runs.add(new int[] {row[i], row[i + 1]});
        }
        runs.sort(Comparator.comparingInt(run -> run[0]));
        IntArrayList joined = new IntArrayList();
        for (int[] run : runs) {
            int last = joined.size() - 1;
            if (last > 0 && run[0] <= joined.getInt(last) + 1) {
                joined.set(last, Math.max(joined.getInt(last), run[1]));
            } else {
                joined.add(run[0]);
                joined.add(run[1]);
            }
        }
        return joined.toIntArray();
    }

    /** Whether the scan has yet to check chunk {@code (cx, cz)}. */
    public boolean contains(int cx, int cz) {
        int[] row = row(cz);
        for (int i = 0; i < row.length; i += 2) if (cx >= row[i] && cx <= row[i + 1]) return true;
        return false;
    }
}
