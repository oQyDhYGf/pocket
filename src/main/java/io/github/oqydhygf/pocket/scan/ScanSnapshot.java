package io.github.oqydhygf.pocket.scan;

import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * One generation of a world's scans, captured in constant time while scans keep running: each
 * section is immutable once indexed, and updates replace it in a persistent tree, so the save
 * thread can turn the captured generation into a {@link ScanStore.State} later.
 */
public final class ScanSnapshot {
    /** Client-owned index of immutable section values. Only changed sections are cloned. */
    public static final class Source {
        private record Key(String dimension, long section) implements Comparable<Key> {
            @Override
            public int compareTo(Key other) {
                int order = dimension.compareTo(other.dimension);
                return order != 0 ? order : Long.compare(section, other.section);
            }
        }

        private record Section(BitSet marks, Map<String, BitSet> types, BitSet immovable) {}

        private SnapshotMap<Key, Section> sections = new SnapshotMap<>();
        private final Map<String, Map<String, Long>> counts = new HashMap<>();
        private long total;
        private long storedEntries, storedBytes;
        private final Map<String, Long> dimensionTotals = new HashMap<>();
        private final Map<String, Map<String, Set<Long>>> typeSections = new HashMap<>();

        public Set<Long> sections(String dimension, String block) {
            return Set.copyOf(
                    typeSections.getOrDefault(dimension, Map.of()).getOrDefault(block, Set.of()));
        }

        private void index(String dimension, String block, long key, int sign) {
            if (sign > 0) {
                typeSections
                        .computeIfAbsent(dimension, ignored -> new HashMap<>())
                        .computeIfAbsent(block, ignored -> new HashSet<>())
                        .add(key);
                return;
            }
            var values = typeSections.get(dimension);
            if (values == null) return;
            var sections = values.get(block);
            if (sections != null && sections.remove(key) && sections.isEmpty())
                values.remove(block);
            if (values.isEmpty()) typeSections.remove(dimension);
        }

        public long total(String dimension) {
            return dimensionTotals.getOrDefault(dimension, 0L);
        }

        public long total() {
            return total;
        }

        /** File-format entries used by every section, as counted by the scan file budget. */
        public long storedEntries() {
            return storedEntries;
        }

        /** Upper bound of the decoded bytes every section occupies in the scan file. */
        public long storedBytes() {
            return storedBytes;
        }

        public Map<String, Map<String, Long>> counts(Map<String, Set<String>> queried) {
            Map<String, Map<String, Long>> result = new TreeMap<>();
            counts.forEach((dim, values) -> result.put(dim, new TreeMap<>(values)));
            queried.forEach(
                    (dim, ids) -> {
                        var values = result.computeIfAbsent(dim, ignored -> new TreeMap<>());
                        ids.forEach(id -> values.putIfAbsent(id, 0L));
                    });
            return result;
        }

        private void count(String dimension, long key, Section section, int sign) {
            if (section == null) return;
            Map<String, Long> values =
                    counts.computeIfAbsent(dimension, ignored -> new HashMap<>());
            long marks = section.marks().cardinality();
            total += sign * marks;
            storedEntries += sign * (1L + section.types().size());
            long bytes = 8 + storedBits(section.marks()) + 4 + storedBits(section.immovable());
            for (var group : section.types().entrySet())
                bytes += storedText(group.getKey()) + storedBits(group.getValue());
            storedBytes += sign * bytes;
            adjust(dimensionTotals, dimension, sign * marks);
            for (var group : section.types().entrySet()) {
                long size = group.getValue().cardinality();
                adjust(values, group.getKey(), sign * size);
                if (size > 0) index(dimension, group.getKey(), key, sign);
            }
            if (values.isEmpty()) counts.remove(dimension);
        }

        private static long storedBits(BitSet bits) {
            return 1 + 8L * ((bits.length() + 63) / 64);
        }

        private static void adjust(Map<String, Long> values, String key, long delta) {
            values.compute(
                    key,
                    (ignored, previous) -> {
                        long next = (previous == null ? 0 : previous) + delta;
                        return next == 0 ? null : next;
                    });
        }

        public Source(
                Map<String, Map<Long, BitSet>> marks,
                Map<String, Map<Long, Map<String, BitSet>>> types,
                Map<String, Map<Long, BitSet>> immovableMarks) {
            marks.forEach(
                    (dimension, entries) ->
                            entries.forEach(
                                    (key, bits) ->
                                            section(
                                                    dimension,
                                                    key,
                                                    bits,
                                                    types.getOrDefault(dimension, Map.of())
                                                            .getOrDefault(key, Map.of()),
                                                    immovableMarks
                                                            .getOrDefault(dimension, Map.of())
                                                            .getOrDefault(key, new BitSet()))));
        }

        public void section(
                String dimension,
                long key,
                BitSet marks,
                Map<String, BitSet> types,
                BitSet immovable) {
            Key location = new Key(dimension, key);
            count(dimension, key, sections.get(location), -1);
            if (marks == null || marks.isEmpty()) {
                sections = sections.remove(location);
                return;
            }
            Map<String, BitSet> detached = new HashMap<>();
            types.forEach((id, bits) -> detached.put(id, (BitSet) bits.clone()));
            Section section =
                    new Section(
                            (BitSet) marks.clone(),
                            Map.copyOf(detached),
                            (BitSet) immovable.clone());
            sections = sections.put(location, section);
            count(dimension, key, section, 1);
        }

        public ScanSnapshot snapshot(
                Map<String, Set<String>> queries,
                List<ScanStore.PendingArea> areas,
                Map<String, Map<String, Integer>> colors,
                Map<String, ScanStore.ScanInfo> scans) {
            return new ScanSnapshot(sections, queries, areas, colors, scans);
        }
    }

    private final SnapshotMap<Source.Key, Source.Section> sections;
    private final Map<String, Set<String>> queries = new HashMap<>();
    private final List<ScanStore.PendingArea> areas;
    private final Map<String, Map<String, Integer>> colors = new HashMap<>();
    private final Map<String, ScanStore.ScanInfo> scans;

    private ScanSnapshot(
            SnapshotMap<Source.Key, Source.Section> sections,
            Map<String, Set<String>> queries,
            List<ScanStore.PendingArea> areas,
            Map<String, Map<String, Integer>> colors,
            Map<String, ScanStore.ScanInfo> scans) {
        this.sections = sections;
        queries.forEach((dim, ids) -> this.queries.put(dim, Set.copyOf(ids)));
        colors.forEach((dim, values) -> this.colors.put(dim, Map.copyOf(values)));
        this.areas = List.copyOf(areas);
        this.scans = Map.copyOf(scans);
    }

    /**
     * The captured generation in the form the scan file is written from. Its bit sets are shared
     * with the index and must not be modified.
     */
    public ScanStore.State state() {
        Map<String, Map<Long, BitSet>> marks = new HashMap<>();
        Map<String, Map<Long, Map<String, BitSet>>> types = new HashMap<>();
        Map<String, Map<Long, BitSet>> immovable = new HashMap<>();
        for (var entry : sections) {
            String dimension = entry.getKey().dimension();
            long key = entry.getKey().section();
            Source.Section section = entry.getValue();
            marks.computeIfAbsent(dimension, ignored -> new HashMap<>()).put(key, section.marks());
            if (!section.types().isEmpty())
                types.computeIfAbsent(dimension, ignored -> new HashMap<>())
                        .put(key, section.types());
            if (!section.immovable().isEmpty())
                immovable
                        .computeIfAbsent(dimension, ignored -> new HashMap<>())
                        .put(key, section.immovable());
        }
        return new ScanStore.State(marks, types, queries, areas, colors, immovable, scans);
    }

    /** Modified UTF-8 size of a string written with DataOutput.writeUTF. */
    public static long storedText(String value) {
        long bytes = 2;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            bytes += c != 0 && c < 0x80 ? 1 : c < 0x800 ? 2 : 3;
        }
        return bytes;
    }
}
