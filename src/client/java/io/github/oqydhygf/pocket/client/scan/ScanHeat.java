package io.github.oqydhygf.pocket.client.scan;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/**
 * Marked blocks per column cell for the map heatmap (see {@link BlockScanner#heatCells}). Each
 * section's share of the counts is kept, so while a scan runs or its blocks are mined only the
 * changed sections are counted again, not every mark of every scan.
 */
final class ScanHeat {
    final ScanWorld world;
    final String dimension;
    final String scanId;
    final int cellShift;
    final List<String> ids;
    private final int sectionShift;
    private final int side;
    private final Long2IntOpenHashMap cells = new Long2IntOpenHashMap();
    // Per section, its marks counted per cell it covers (side × side cells, x fastest).
    private final Long2ObjectOpenHashMap<short[]> sections = new Long2ObjectOpenHashMap<>();
    private final BitSet merged = new BitSet(4096);

    /** Counts for the scans {@code ids}, which the other arguments describe. */
    ScanHeat(ScanWorld world, String dimension, String scanId, int cellShift, List<String> ids) {
        this.world = world;
        this.dimension = dimension;
        this.scanId = scanId;
        this.cellShift = cellShift;
        this.ids = ids;
        sectionShift = Math.min(cellShift, 4);
        side = 16 >> sectionShift;
    }

    boolean follows(
            ScanWorld world, String dimension, String scanId, int cellShift, List<String> ids) {
        return this.world == world
                && Objects.equals(this.dimension, dimension)
                && Objects.equals(this.scanId, scanId)
                && this.cellShift == cellShift
                && this.ids.equals(ids);
    }

    /** Marked blocks per cell, keyed by {@link ChunkPos#pack} of the cell; never holds zeros. */
    Long2IntOpenHashMap cells() {
        return cells;
    }

    /** Counts every section of the scans from scratch. */
    void rebuild(Map<String, Map<Long, BitSet>> data) {
        cells.clear();
        sections.clear();
        // A block found by several scans counts once; sections are only copied where they overlap.
        Long2ObjectOpenHashMap<BitSet> union = new Long2ObjectOpenHashMap<>();
        LongOpenHashSet copied = new LongOpenHashSet();
        for (String id : ids) {
            for (Map.Entry<Long, BitSet> entry : data.getOrDefault(id, Map.of()).entrySet()) {
                long key = entry.getKey();
                BitSet existing = union.putIfAbsent(key, entry.getValue());
                if (existing == null) continue;
                if (copied.add(key)) {
                    existing = (BitSet) existing.clone();
                    union.put(key, existing);
                }
                existing.or(entry.getValue());
            }
        }
        for (var entry : union.long2ObjectEntrySet()) add(entry.getLongKey(), entry.getValue());
    }

    /** Counts the {@code changed} sections again; the others keep their counts. */
    void update(Map<String, Map<Long, BitSet>> data, LongOpenHashSet changed) {
        for (LongIterator it = changed.iterator(); it.hasNext(); ) {
            long key = it.nextLong();
            short[] old = sections.remove(key);
            if (old != null) apply(key, old, -1);
            BitSet marks = union(data, key);
            if (marks != null) add(key, marks);
        }
    }

    private BitSet union(Map<String, Map<Long, BitSet>> data, long key) {
        BitSet first = null;
        boolean copied = false;
        for (String id : ids) {
            BitSet bits = data.getOrDefault(id, Map.of()).get(key);
            if (bits == null) continue;
            if (first == null) {
                first = bits;
                continue;
            }
            if (!copied) {
                merged.clear();
                merged.or(first);
                first = merged;
                copied = true;
            }
            merged.or(bits);
        }
        return first;
    }

    private void add(long key, BitSet marks) {
        short[] counts = new short[side * side];
        for (int i = marks.nextSetBit(0); i >= 0; i = marks.nextSetBit(i + 1)) {
            counts[((i >> 4 & 15) >> sectionShift) * side + ((i & 15) >> sectionShift)]++;
        }
        sections.put(key, counts);
        apply(key, counts, 1);
    }

    private void apply(long key, short[] counts, int sign) {
        int cellX = (SectionPos.x(key) << 4) >> cellShift;
        int cellZ = (SectionPos.z(key) << 4) >> cellShift;
        for (int i = 0; i < counts.length; i++) {
            int delta = sign * counts[i];
            if (delta == 0) continue;
            long cell = ChunkPos.pack(cellX + i % side, cellZ + i / side);
            if (cells.addTo(cell, delta) + delta == 0) cells.remove(cell);
        }
    }
}
