package io.github.oqydhygf.pocket.scan;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Previews of missing chunk coordinates; stop once enough distinct chunks have been found. */
public final class PendingChunks {
    public record Chunk(int x, int z) {
        public long key() {
            return pack(x, z);
        }
    }

    public record Area(int minX, int minZ, int maxX, int maxZ, Set<Long> checked) {}

    private PendingChunks() {}

    public static long pack(int x, int z) {
        return (x & 0xFFFFFFFFL) | ((long) z << 32);
    }

    public static List<Chunk> sample(List<Area> areas, Iterable<Long> queued, int limit) {
        if (limit <= 0) return List.of();
        List<Chunk> result = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (long key : queued) {
            if (seen.add(key)) result.add(new Chunk((int) key, (int) (key >> 32)));
            if (result.size() == limit) return List.copyOf(result);
        }
        for (Area area : areas) {
            for (long x = area.minX; x <= area.maxX; x++) {
                for (long z = area.minZ; z <= area.maxZ; z++) {
                    long key = pack((int) x, (int) z);
                    if (!area.checked.contains(key) && seen.add(key))
                        result.add(new Chunk((int) x, (int) z));
                    if (result.size() == limit) return List.copyOf(result);
                }
            }
        }
        return List.copyOf(result);
    }
}
