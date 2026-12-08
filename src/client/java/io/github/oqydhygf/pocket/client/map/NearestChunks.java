package io.github.oqydhygf.pocket.client.map;

import java.util.Arrays;

/** Collects up to {@code cap} packed chunks closest to a focus point. */
final class NearestChunks {
    private final long[] chunks;
    private final double[] dists;
    private final double centerX;
    private final double centerZ;
    private int count;
    private double worstDist = Double.POSITIVE_INFINITY;
    private int worstIdx;

    NearestChunks(int cap, double centerX, double centerZ) {
        this.chunks = new long[cap];
        this.dists = new double[cap];
        this.centerX = centerX;
        this.centerZ = centerZ;
    }

    /** Offers a chunk; returns the slot index where it was stored, or {@code -1} if rejected. */
    int offer(long packed, int cx, int cz) {
        double dx = cx + 0.5 - centerX;
        double dz = cz + 0.5 - centerZ;
        double d2 = dx * dx + dz * dz;
        int cap = chunks.length;
        if (count < cap) {
            int slot = count++;
            chunks[slot] = packed;
            dists[slot] = d2;
            if (slot == 0 || d2 > worstDist) {
                worstDist = d2;
                worstIdx = slot;
            }
            return slot;
        }
        if (d2 >= worstDist) return -1;
        int slot = worstIdx;
        chunks[slot] = packed;
        dists[slot] = d2;
        worstDist = dists[0];
        worstIdx = 0;
        for (int i = 1; i < cap; i++) {
            if (dists[i] > worstDist) {
                worstDist = dists[i];
                worstIdx = i;
            }
        }
        return slot;
    }

    int count() {
        return count;
    }

    /** Returns the collected chunks sorted closest-first. */
    long[] toSortedArray() {
        for (int i = 1; i < count; i++) {
            long c = chunks[i];
            double d = dists[i];
            int j = i - 1;
            while (j >= 0 && dists[j] > d) {
                chunks[j + 1] = chunks[j];
                dists[j + 1] = dists[j];
                j--;
            }
            chunks[j + 1] = c;
            dists[j + 1] = d;
        }
        return toArray();
    }

    long[] toArray() {
        return count == chunks.length ? chunks : Arrays.copyOf(chunks, count);
    }
}
