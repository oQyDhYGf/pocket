package io.github.oqydhygf.pocket.client.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

final class ScanHeatTest {
    private static final List<String> IDS = List.of("a", "b", "c");

    @Test
    void rebuildCountsLikeAFullRecount() {
        for (int cellShift : new int[] {0, 2, 4, 6}) {
            Random random = new Random(cellShift);
            Map<String, Map<Long, BitSet>> data = randomData(random);
            ScanHeat heat = new ScanHeat(null, "overworld", null, cellShift, IDS);
            heat.rebuild(data);
            assertEquals(recount(data, IDS, cellShift), heat.cells(), "shift " + cellShift);

            ScanHeat one = new ScanHeat(null, "overworld", "b", cellShift, List.of("b"));
            one.rebuild(data);
            assertEquals(recount(data, List.of("b"), cellShift), one.cells());
        }
    }

    @Test
    void updatesOnlyChangedSectionsAndStaysEqualToAFullRecount() {
        for (int cellShift : new int[] {0, 2, 5}) {
            Random random = new Random(100 + cellShift);
            Map<String, Map<Long, BitSet>> data = randomData(random);
            ScanHeat heat = new ScanHeat(null, "overworld", null, cellShift, IDS);
            heat.rebuild(data);
            for (int round = 0; round < 40; round++) {
                LongOpenHashSet changed = new LongOpenHashSet();
                for (int edit = 0; edit < 1 + random.nextInt(12); edit++) {
                    changed.add(edit(data, random));
                }
                heat.update(data, changed);
                assertEquals(
                        recount(data, IDS, cellShift),
                        heat.cells(),
                        "shift " + cellShift + ", round " + round);
            }
        }
    }

    @Test
    void removingEveryMarkLeavesNoCells() {
        Map<String, Map<Long, BitSet>> data = randomData(new Random(7));
        ScanHeat heat = new ScanHeat(null, "overworld", null, 2, IDS);
        heat.rebuild(data);
        LongOpenHashSet changed = new LongOpenHashSet();
        for (Map<Long, BitSet> sections : data.values()) {
            for (long key : sections.keySet()) changed.add(key);
        }
        data.clear();
        heat.update(data, changed);
        assertEquals(new Long2IntOpenHashMap(), heat.cells());
    }

    @Test
    void followsOnlyTheSameSource() {
        ScanHeat heat = new ScanHeat(null, "overworld", null, 2, IDS);
        assertFalse(heat.follows(null, "the_nether", null, 2, IDS));
        assertFalse(heat.follows(null, "overworld", "a", 2, IDS));
        assertFalse(heat.follows(null, "overworld", null, 3, IDS));
        assertFalse(heat.follows(null, "overworld", null, 2, List.of("a", "b")));
        assertEquals(true, heat.follows(null, "overworld", null, 2, new ArrayList<>(IDS)));
    }

    /** The counting the heatmap did before it kept counts: union, then every set bit. */
    private static Long2IntOpenHashMap recount(
            Map<String, Map<Long, BitSet>> data, List<String> ids, int cellShift) {
        Map<Long, BitSet> union = new HashMap<>();
        for (String id : ids) {
            data.getOrDefault(id, Map.of())
                    .forEach((key, bits) -> union.computeIfAbsent(key, k -> new BitSet()).or(bits));
        }
        Long2IntOpenHashMap cells = new Long2IntOpenHashMap();
        for (Map.Entry<Long, BitSet> entry : union.entrySet()) {
            long key = entry.getKey();
            int baseX = SectionPos.x(key) << 4;
            int baseZ = SectionPos.z(key) << 4;
            BitSet bits = entry.getValue();
            for (int i = bits.nextSetBit(0); i >= 0; i = bits.nextSetBit(i + 1)) {
                int x = baseX + (i & 15);
                int z = baseZ + ((i >> 4) & 15);
                cells.addTo(ChunkPos.pack(x >> cellShift, z >> cellShift), 1);
            }
        }
        return cells;
    }

    /** Scans that overlap in places, around the origin (so negative coordinates too). */
    private static Map<String, Map<Long, BitSet>> randomData(Random random) {
        Map<String, Map<Long, BitSet>> data = new HashMap<>();
        for (String id : IDS) {
            Map<Long, BitSet> sections = new HashMap<>();
            for (int n = 0; n < 60; n++) sections.put(randomSection(random), randomBits(random));
            data.put(id, sections);
        }
        return data;
    }

    private static long randomSection(Random random) {
        return SectionPos.asLong(
                random.nextInt(9) - 4, random.nextInt(5) - 2, random.nextInt(9) - 4);
    }

    private static BitSet randomBits(Random random) {
        BitSet bits = new BitSet(4096);
        int count = 1 + random.nextInt(random.nextBoolean() ? 8 : 600);
        for (int i = 0; i < count; i++) bits.set(random.nextInt(4096));
        return bits;
    }

    /** Changes one scan's marks in one section the ways scans do; returns the section. */
    private static long edit(Map<String, Map<Long, BitSet>> data, Random random) {
        String id = IDS.get(random.nextInt(IDS.size()));
        Map<Long, BitSet> sections = data.computeIfAbsent(id, ignored -> new HashMap<>());
        long key = randomSection(random);
        BitSet bits = sections.get(key);
        switch (random.nextInt(4)) {
            case 0 -> sections.computeIfAbsent(key, k -> new BitSet(4096)).or(randomBits(random));
            case 1 -> {
                if (bits != null) {
                    bits.andNot(randomBits(random));
                    if (bits.isEmpty()) sections.remove(key);
                }
            }
            case 2 -> sections.remove(key);
            default -> {
                if (bits != null) bits.clear(bits.nextSetBit(0));
                if (bits != null && bits.isEmpty()) sections.remove(key);
            }
        }
        return key;
    }
}
