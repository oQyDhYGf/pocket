package io.github.oqydhygf.pocket.scan;

import io.github.oqydhygf.pocket.AtomicFiles;
import io.github.oqydhygf.pocket.BrokenFileBackup;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.scan.ScanStore.PendingArea;
import io.github.oqydhygf.pocket.scan.ScanStore.State;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Versioned scan file encoding, recovery and atomic replacement. */
final class ScanFile {
    static final int MAX_ENTRIES = 250_000;
    static final long MAX_DECODED_BYTES = 64L * 1024 * 1024;

    private static final class Budget {
        private int remaining = MAX_ENTRIES;

        int entries(int count) throws IOException {
            if (count > remaining)
                throw new IOException(
                        "saved scans exceed the file's entry limit; delete large scans");
            remaining -= count;
            return count;
        }
    }

    private static final class DecodedInput extends FilterInputStream {
        private long remaining = MAX_DECODED_BYTES;

        DecodedInput(InputStream input) {
            super(input);
        }

        private void consumed(long count) throws IOException {
            remaining -= count;
            if (remaining < 0) throw new IOException("Scan exceeds the decoded byte limit");
        }

        @Override
        public int read() throws IOException {
            int value = in.read();
            if (value >= 0) consumed(1);
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            int count = in.read(bytes, offset, (int) Math.min(length, remaining + 1));
            if (count > 0) consumed(count);
            return count;
        }
    }

    private static final class DecodedOutput extends FilterOutputStream {
        private long remaining = MAX_DECODED_BYTES;

        DecodedOutput(OutputStream output) {
            super(output);
        }

        private void consumed(long count) throws IOException {
            remaining -= count;
            if (remaining < 0)
                throw new IOException(
                        "saved scans exceed the file's 64 MiB size limit; delete large scans");
        }

        @Override
        public void write(int value) throws IOException {
            consumed(1);
            out.write(value);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            consumed(length);
            out.write(bytes, offset, length);
        }
    }

    private static final int MAGIC = 0x5553434E;

    /**
     * The layouts read, each bumped only when its bytes change. 1 (Pocket 1.3.1 and before) has no
     * area color and map visibility after each scan's area visibility, so its areas are all shown
     * on the map. 3 adds whether each scan was stopped; it is written only when one was, so that
     * older Pocket versions can still read every other file.
     */
    private static final int VERSION_1 = 1, VERSION_2 = 2, VERSION_3 = 3;

    private static final String TEMPORARY_PREFIX = "scan-", TEMPORARY_SUFFIX = ".tmp";

    /** Long enough that no write still under way is this old. */
    private static final Duration STALE_TEMPORARY = Duration.ofMinutes(10);

    private final Path directory;
    private final Consumer<String> warning;
    private final InputOpener input;
    private final Set<String> protectedFiles = ConcurrentHashMap.newKeySet();

    ScanFile(Path directory, Consumer<String> warning) {
        this(directory, warning, Files::newInputStream);
    }

    @FunctionalInterface
    interface InputOpener {
        InputStream open(Path path) throws IOException;
    }

    ScanFile(Path directory, Consumer<String> warning, InputOpener input) {
        this.directory = directory;
        this.warning = warning;
        this.input = input;
    }

    /** Deletes the temporary files of writes that a crash interrupted. */
    void deleteStaleTemporaries() {
        AtomicFiles.deleteStaleTemporaries(
                directory, TEMPORARY_PREFIX, TEMPORARY_SUFFIX, STALE_TEMPORARY);
    }

    boolean writable(String world) {
        if (!protectedFiles.contains(world)) return true;
        Path original = path(world);
        try {
            // notExists distinguishes an absent original from inaccessible/unknown state.
            if (!Files.notExists(original)) BrokenFileBackup.copy(original);
            protectedFiles.remove(world);
            return true;
        } catch (IOException exception) {
            return false;
        }
    }

    State read(String world) {
        Path path = path(world);
        if (Files.notExists(path)) return State.empty();
        Map<String, Map<Long, BitSet>> result = new HashMap<>();
        Map<String, Map<Long, Map<String, BitSet>>> types = new HashMap<>();
        Map<String, Set<String>> queried = new HashMap<>();
        Map<String, Map<String, Integer>> colors = new HashMap<>();
        Map<String, Map<Long, BitSet>> immovableMarks = new HashMap<>();
        Map<String, ScanStore.ScanInfo> scans = new HashMap<>();
        List<PendingArea> pending = new ArrayList<>();
        try (InputStream raw = this.input.open(path);
                DataInputStream input =
                        new DataInputStream(
                                new BufferedInputStream(
                                        new DecodedInput(
                                                new GZIPInputStream(
                                                        new BufferedInputStream(raw, 8192), 8192)),
                                        8192))) {
            int magic = input.readInt(), version = input.readInt();
            if (magic != MAGIC
                    || version < VERSION_1
                    || version > VERSION_3
                    || !input.readUTF().equals(world)) {
                throw new IOException("Unknown scan file format or world");
            }
            Budget budget = new Budget();
            int dimensions =
                    budget.entries(checkedCount(input.readInt(), ScanStore.MAX_SAVED_SCANS));
            for (int d = 0; d < dimensions; d++) {
                String dimension = input.readUTF();
                if (result.containsKey(dimension))
                    throw new IOException("Duplicate scan dimension");
                Map<Long, BitSet> sections = new HashMap<>();
                int count = budget.entries(checkedCount(input.readInt(), 10_000_000));
                Set<Long> seenSections = new HashSet<>();
                for (int s = 0; s < count; s++) {
                    long section = input.readLong();
                    if (!seenSections.add(section)) throw new IOException("Duplicate scan section");
                    BitSet blocks = readBits(input);
                    if (!blocks.isEmpty()) sections.put(section, blocks);
                    Map<String, BitSet> groups = new HashMap<>();
                    int groupsCount = budget.entries(checkedCount(input.readInt(), 4096));
                    Set<String> seenGroups = new HashSet<>();
                    BitSet assigned = new BitSet(4096);
                    for (int g = 0; g < groupsCount; g++) {
                        String block = input.readUTF();
                        BitSet group = readBits(input);
                        BitSet invalid = (BitSet) group.clone();
                        invalid.andNot(blocks);
                        if (!invalid.isEmpty()
                                || group.intersects(assigned)
                                || !seenGroups.add(block))
                            throw new IOException("Invalid scan block group");
                        assigned.or(group);
                        if (!group.isEmpty()) groups.put(block, group);
                    }
                    if (!groups.isEmpty())
                        types.computeIfAbsent(dimension, ignored -> new HashMap<>())
                                .put(section, groups);
                    BitSet filtered = readBits(input);
                    BitSet invalid = (BitSet) filtered.clone();
                    invalid.andNot(blocks);
                    if (!invalid.isEmpty()) throw new IOException("Invalid state-filtered marks");
                    if (!filtered.isEmpty())
                        immovableMarks
                                .computeIfAbsent(dimension, ignored -> new HashMap<>())
                                .put(section, filtered);
                }
                result.put(dimension, sections);
                int queries = budget.entries(checkedCount(input.readInt(), 1_000_000));
                Set<String> ids = new HashSet<>();
                for (int q = 0; q < queries; q++)
                    if (!ids.add(input.readUTF())) throw new IOException("Duplicate scan query");
                queried.put(dimension, ids);
            }
            int pendingCount = budget.entries(checkedCount(input.readInt(), 1_000_000));
            for (int p = 0; p < pendingCount; p++) {
                String dimension = input.readUTF();
                int ids = budget.entries(checkedCount(input.readInt(), 1_000_000));
                List<String> blocks = new ArrayList<>();
                Set<String> seenIds = new HashSet<>();
                for (int b = 0; b < ids; b++) {
                    String id = input.readUTF();
                    if (!seenIds.add(id)) throw new IOException("Duplicate pending block");
                    blocks.add(id);
                }
                int minX = input.readInt(), minY = input.readInt(), minZ = input.readInt();
                int maxX = input.readInt(), maxY = input.readInt(), maxZ = input.readInt();
                if (minX > maxX || minY > maxY || minZ > maxZ)
                    throw new IOException("Invalid pending bounds");
                int chunks = budget.entries(checkedCount(input.readInt(), 10_000_000));
                Set<Long> checked = new HashSet<>();
                for (int c = 0; c < chunks; c++) {
                    long chunk = input.readLong();
                    int x = (int) chunk, z = (int) (chunk >> 32);
                    if (x < (minX >> 4)
                            || x > (maxX >> 4)
                            || z < (minZ >> 4)
                            || z > (maxZ >> 4)
                            || !checked.add(chunk))
                        throw new IOException("Invalid pending chunk progress");
                }
                Set<String> immovableOnly = new HashSet<>();
                int filters = budget.entries(checkedCount(input.readInt(), ids));
                for (int f = 0; f < filters; f++) {
                    String id = input.readUTF();
                    if (!seenIds.contains(id) || !immovableOnly.add(id))
                        throw new IOException("Invalid pending state filter");
                }
                pending.add(
                        new PendingArea(
                                dimension,
                                blocks,
                                minX,
                                minY,
                                minZ,
                                maxX,
                                maxY,
                                maxZ,
                                checked,
                                immovableOnly));
            }
            int colorDimensions =
                    budget.entries(checkedCount(input.readInt(), ScanStore.MAX_SAVED_SCANS));
            for (int d = 0; d < colorDimensions; d++) {
                String dimension = input.readUTF();
                Map<String, Integer> values = new HashMap<>();
                int entries = budget.entries(checkedCount(input.readInt(), 1_000_000));
                for (int c = 0; c < entries; c++) {
                    String block = input.readUTF();
                    if (values.put(block, input.readInt()) != null)
                        throw new IOException("Duplicate scan color");
                }
                if (colors.put(dimension, values) != null)
                    throw new IOException("Duplicate scan color dimension");
            }
            int scanCount =
                    budget.entries(checkedCount(input.readInt(), ScanStore.MAX_SAVED_SCANS));
            for (int s = 0; s < scanCount; s++) {
                String id = input.readUTF();
                ScanStore.ScanInfo info =
                        new ScanStore.ScanInfo(
                                input.readUTF(),
                                input.readUTF(),
                                input.readLong(),
                                input.readInt(),
                                input.readInt(),
                                input.readInt(),
                                input.readInt(),
                                input.readInt(),
                                input.readInt(),
                                input.readBoolean(),
                                version == VERSION_1 ? null : readColor(input),
                                version == VERSION_1 || input.readBoolean(),
                                version == VERSION_3 && input.readBoolean());
                if (scans.put(id, info) != null) throw new IOException("Duplicate saved scan");
            }
            if (input.read() != -1) throw new IOException("Unexpected trailing scan data");
            return new State(result, types, queried, pending, colors, immovableMarks, scans);
        } catch (IOException | RuntimeException exception) {
            warning.accept(
                    "Could not read block scans from " + path + ": " + exception.getMessage());
            try {
                BrokenFileBackup.copy(path);
            } catch (IOException backupException) {
                protectedFiles.add(world);
                warning.accept(
                        "Could not back up block scans; saving is disabled to preserve the original.");
            }
            return State.empty();
        }
    }

    private static BitSet readBits(DataInputStream input) throws IOException {
        long[] words = new long[checkedCount(input.readUnsignedByte(), 64)];
        for (int w = 0; w < words.length; w++) words[w] = input.readLong();
        return BitSet.valueOf(words);
    }

    private static void writeBits(DataOutputStream output, BitSet bits) throws IOException {
        long[] words = bits.toLongArray();
        checkedCount(words.length, 64);
        output.writeByte(words.length);
        for (long word : words) output.writeLong(word);
    }

    private static int checkedCount(int count, int maximum) throws IOException {
        if (count < 0 || count > maximum) throw new IOException("Invalid scan count: " + count);
        return count;
    }

    void write(String world, State data) throws IOException {
        Budget budget = new Budget();
        Set<String> dimensions = new TreeSet<>(data.marks().keySet());
        dimensions.addAll(data.queried().keySet());
        budget.entries(checkedCount(dimensions.size(), ScanStore.MAX_SAVED_SCANS));
        for (String dimension : dimensions) {
            var sections = data.marks().getOrDefault(dimension, Map.of());
            budget.entries(sections.size());
            budget.entries(data.queried().getOrDefault(dimension, Set.of()).size());
            for (long key : sections.keySet())
                budget.entries(
                        data.types()
                                .getOrDefault(dimension, Map.of())
                                .getOrDefault(key, Map.of())
                                .size());
        }
        budget.entries(data.pending().size());
        for (PendingArea area : data.pending()) {
            budget.entries(area.blocks().size());
            budget.entries(area.checkedChunks().size());
            budget.entries(area.immovableOnly().size());
        }
        budget.entries(checkedCount(data.colors().size(), ScanStore.MAX_SAVED_SCANS));
        for (var values : data.colors().values()) budget.entries(values.size());
        budget.entries(checkedCount(data.scans().size(), ScanStore.MAX_SAVED_SCANS));
        AtomicFiles.write(
                path(world),
                TEMPORARY_PREFIX,
                TEMPORARY_SUFFIX,
                raw -> {
                    try (DataOutputStream output =
                            new DataOutputStream(
                                    new BufferedOutputStream(
                                            new DecodedOutput(
                                                    new GZIPOutputStream(
                                                            new BufferedOutputStream(raw, 8192),
                                                            8192)),
                                            8192))) {
                        output.writeInt(MAGIC);
                        boolean stops =
                                data.scans().values().stream()
                                        .anyMatch(ScanStore.ScanInfo::stopped);
                        output.writeInt(stops ? VERSION_3 : VERSION_2);
                        output.writeUTF(world);
                        output.writeInt(dimensions.size());
                        for (String dimension : dimensions) {
                            output.writeUTF(dimension);
                            Map<Long, BitSet> sections =
                                    data.marks().getOrDefault(dimension, Map.of());
                            output.writeInt(sections.size());
                            for (var section : sections.entrySet()) {
                                output.writeLong(section.getKey());
                                writeBits(output, section.getValue());
                                Map<String, BitSet> groups =
                                        data.types()
                                                .getOrDefault(dimension, Map.of())
                                                .getOrDefault(section.getKey(), Map.of());
                                output.writeInt(groups.size());
                                for (var group : groups.entrySet()) {
                                    output.writeUTF(group.getKey());
                                    writeBits(output, group.getValue());
                                }
                                BitSet filtered =
                                        data.immovableMarks()
                                                .getOrDefault(dimension, Map.of())
                                                .getOrDefault(section.getKey(), new BitSet());
                                BitSet invalid = (BitSet) filtered.clone();
                                invalid.andNot(section.getValue());
                                if (!invalid.isEmpty())
                                    throw new IOException("Invalid state-filtered marks");
                                writeBits(output, filtered);
                            }
                            Set<String> queries =
                                    new TreeSet<>(data.queried().getOrDefault(dimension, Set.of()));
                            output.writeInt(queries.size());
                            for (String query : queries) output.writeUTF(query);
                        }
                        output.writeInt(data.pending().size());
                        for (PendingArea area : data.pending()) {
                            output.writeUTF(area.scanId());
                            output.writeInt(area.blocks().size());
                            for (String block : area.blocks()) output.writeUTF(block);
                            output.writeInt(area.minX());
                            output.writeInt(area.minY());
                            output.writeInt(area.minZ());
                            output.writeInt(area.maxX());
                            output.writeInt(area.maxY());
                            output.writeInt(area.maxZ());
                            output.writeInt(area.checkedChunks().size());
                            for (long chunk : area.checkedChunks()) output.writeLong(chunk);
                            output.writeInt(area.immovableOnly().size());
                            for (String id : new TreeSet<>(area.immovableOnly()))
                                output.writeUTF(id);
                        }
                        output.writeInt(data.colors().size());
                        for (var dimension : new TreeMap<>(data.colors()).entrySet()) {
                            output.writeUTF(dimension.getKey());
                            output.writeInt(dimension.getValue().size());
                            for (var color : new TreeMap<>(dimension.getValue()).entrySet()) {
                                output.writeUTF(color.getKey());
                                output.writeInt(color.getValue());
                            }
                        }
                        output.writeInt(data.scans().size());
                        for (var entry : new TreeMap<>(data.scans()).entrySet()) {
                            output.writeUTF(entry.getKey());
                            ScanStore.ScanInfo info = entry.getValue();
                            output.writeUTF(info.dimension());
                            output.writeUTF(info.query());
                            output.writeLong(info.createdAt());
                            output.writeInt(info.minX());
                            output.writeInt(info.minY());
                            output.writeInt(info.minZ());
                            output.writeInt(info.maxX());
                            output.writeInt(info.maxY());
                            output.writeInt(info.maxZ());
                            output.writeBoolean(info.areaVisible());
                            output.writeBoolean(info.areaColor() != null);
                            if (info.areaColor() != null) output.writeInt(info.areaColor());
                            output.writeBoolean(info.mapVisible());
                            if (stops) output.writeBoolean(info.stopped());
                        }
                    }
                });
    }

    /** A color that may follow its setting: a flag, then the color when it has its own. */
    private static Integer readColor(DataInputStream input) throws IOException {
        return input.readBoolean() ? input.readInt() : null;
    }

    private Path path(String world) {
        return directory.resolve(Pocket.sha256Hex(world) + ".dat.gz");
    }
}
