package io.github.oqydhygf.pocket.scan;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScanFileTest {
    @TempDir Path directory;

    @Test
    void storageEstimateMatchesTheEncodedSections() throws Exception {
        var source = new ScanSnapshot.Source(Map.of(), Map.of(), Map.of());
        var marks = new HashMap<Long, BitSet>();
        var types = new HashMap<Long, Map<String, BitSet>>();
        var filtered = new HashMap<Long, BitSet>();
        var random = new Random(3);
        for (long key = 0; key < 200; key++) {
            var bits = new BitSet();
            for (int i = 0; i < 4096; i++)
                if (random.nextInt(key % 2 == 0 ? 3 : 400) == 0) bits.set(i);
            bits.set((int) (key * 7 % 4096));
            var stone = (BitSet) bits.clone();
            stone.clear(0, 2048);
            var ore = (BitSet) bits.clone();
            ore.andNot(stone);
            var groups = new HashMap<String, BitSet>();
            if (!stone.isEmpty()) groups.put("minecraft:stone", stone);
            if (!ore.isEmpty()) groups.put("minecraft:diamond_ore", ore);
            var immovable = key % 5 == 0 ? (BitSet) bits.clone() : new BitSet();
            source.section("scan", key, bits, groups, immovable);
            marks.put(key, bits);
            types.put(key, groups);
            if (!immovable.isEmpty()) filtered.put(key, immovable);
        }
        long groups = types.values().stream().mapToLong(Map::size).sum();
        assertEquals(200 + groups, source.storedEntries(), "One entry per section and type group");
        var state =
                new ScanStore.State(
                        Map.of("scan", marks),
                        Map.of("scan", types),
                        new HashMap<>(),
                        List.of(),
                        new HashMap<>(),
                        Map.of("scan", filtered),
                        Map.of());
        new ScanFile(directory, message -> fail(message)).write("world", state);
        Path file;
        try (var files = Files.list(directory)) {
            file =
                    files.filter(path -> path.toString().endsWith(".dat.gz"))
                            .findFirst()
                            .orElseThrow();
        }
        long decoded;
        try (var input = new GZIPInputStream(Files.newInputStream(file))) {
            decoded = input.readAllBytes().length;
        }
        long overhead = decoded - source.storedBytes();
        assertTrue(
                overhead >= 0 && overhead < 64,
                "Sections must account for all but the header and counts: " + overhead);
        for (long key = 0; key < 200; key++)
            source.section("scan", key, null, Map.of(), new BitSet());
        assertEquals(0, source.storedEntries());
        assertEquals(0, source.storedBytes());
    }

    @Test
    void theFullSavedScanLibraryRemainsWritableAndReadable() throws Exception {
        var files = new ScanFile(directory, message -> fail(message));
        var state = ScanStore.State.empty();
        var marked = BitSet.valueOf(new long[] {1});
        for (int i = 0; i < ScanStore.MAX_SAVED_SCANS; i++) {
            String id = "scan-" + i;
            state.scans()
                    .put(
                            id,
                            new ScanStore.ScanInfo(
                                    "minecraft:overworld",
                                    "minecraft:stone",
                                    i,
                                    0,
                                    0,
                                    0,
                                    0,
                                    0,
                                    0,
                                    false));
            state.marks().put(id, Map.of(0L, marked));
            state.types().put(id, Map.of(0L, Map.of("minecraft:stone", marked)));
            state.queried().put(id, Set.of("minecraft:stone"));
            state.colors().put(id, Map.of("minecraft:stone", 0xFF123456));
        }
        files.write("world", state);
        assertEquals(state, files.read("world"));
    }

    @Test
    void areaColorsAndMapVisibilityRoundTrip() throws Exception {
        var files = new ScanFile(directory, message -> fail(message));
        var state = ScanStore.State.empty();
        var own =
                new ScanStore.ScanInfo(
                        "minecraft:overworld", "minecraft:stone", 1, 0, 0, 0, 15, 15, 15, true);
        state.scans().put("own", own.withAreaColor(0x80123456).withMapVisible(false));
        state.scans().put("setting", own);
        files.write("world", state);
        var read = files.read("world").scans();
        assertEquals(state.scans(), read);
        assertEquals(0x80123456, read.get("own").areaColor());
        assertFalse(read.get("own").mapVisible());
        assertNull(read.get("setting").areaColor());
        assertTrue(read.get("setting").mapVisible());
    }

    @Test
    void aStoppedScanStaysStoppedAndOnlyItsFileChangesLayout() throws Exception {
        var files = new ScanFile(directory, message -> fail(message));
        var state = ScanStore.State.empty();
        var scan =
                new ScanStore.ScanInfo(
                        "minecraft:overworld", "minecraft:stone", 1, 0, 0, 0, 15, 15, 15, true);
        state.scans().put("running", scan);
        files.write("world", state);
        assertEquals(
                2, layout(), "Files without a stopped scan keep the layout older Pocket reads");

        state.scans().put("stopped", scan.withStopped().withMapVisible(false));
        files.write("world", state);
        assertEquals(3, layout());
        var read = files.read("world").scans();
        assertEquals(state.scans(), read);
        assertTrue(read.get("stopped").stopped());
        assertFalse(read.get("stopped").withAreaColor(0x80123456).mapVisible());
        assertTrue(read.get("stopped").withAreaVisible(false).stopped());
        assertFalse(read.get("running").stopped());
    }

    private int layout() throws IOException {
        Path file;
        try (var paths = Files.list(directory)) {
            file =
                    paths.filter(path -> !path.toString().endsWith(".tmp"))
                            .findFirst()
                            .orElseThrow();
        }
        try (var input =
                new java.io.DataInputStream(new GZIPInputStream(Files.newInputStream(file)))) {
            input.readInt();
            return input.readInt();
        }
    }

    @Test
    void readsLayoutOneWithAreasFollowingTheSettingOnTheMap() throws Exception {
        var files = new ScanFile(directory, message -> fail(message));
        files.write("world", ScanStore.State.empty());
        Path file;
        try (var paths = Files.list(directory)) {
            file = paths.findFirst().orElseThrow();
        }
        try (var output = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(file)))) {
            output.writeInt(0x5553434E);
            output.writeInt(1);
            output.writeUTF("world");
            output.writeInt(0); // Sections, pending areas and color overrides.
            output.writeInt(0);
            output.writeInt(0);
            output.writeInt(1);
            scanInfo(output, "scan", 0, 15);
        }
        var info = files.read("world").scans().get("scan");
        assertTrue(info.areaVisible());
        assertNull(info.areaColor());
        assertTrue(info.mapVisible());
    }

    @Test
    void rejectsDuplicateScanIdentities() throws Exception {
        rejects(
                output -> {
                    output.writeInt(0); // Sections, pending areas and color overrides.
                    output.writeInt(0);
                    output.writeInt(0);
                    output.writeInt(2);
                    scanInfo(output, "same-scan", 0, 15);
                    scanInfo(output, "same-scan", 0, 15);
                },
                "Duplicate saved scan");
    }

    @Test
    void rejectsReversedSavedScanBounds() throws Exception {
        rejects(
                output -> {
                    output.writeInt(0);
                    output.writeInt(0);
                    output.writeInt(0);
                    output.writeInt(1);
                    scanInfo(output, "scan", 15, 0);
                },
                "Reversed scan bounds");
    }

    private static void scanInfo(DataOutputStream output, String id, int minX, int maxX)
            throws Exception {
        output.writeUTF(id);
        output.writeUTF("minecraft:overworld");
        output.writeUTF("#minecraft:diamond_ores");
        output.writeLong(1234);
        output.writeInt(minX);
        output.writeInt(-64);
        output.writeInt(-16);
        output.writeInt(maxX);
        output.writeInt(319);
        output.writeInt(31);
        output.writeBoolean(true);
    }

    @Test
    void rejectsStateFiltersOutsideMarkedPositions() throws Exception {
        rejects(
                output -> {
                    output.writeInt(1);
                    output.writeUTF("world");
                    output.writeInt(1);
                    output.writeLong(0);
                    output.writeByte(1);
                    output.writeLong(1);
                    output.writeInt(0);
                    output.writeByte(1);
                    output.writeLong(2);
                },
                "Invalid state-filtered marks");
    }

    @Test
    void closesRawStreamWhenTheGzipHeaderIsInvalid() throws Exception {
        var files = new ScanFile(directory, message -> {});
        files.write("world", ScanStore.State.empty());
        class TrackedInput extends ByteArrayInputStream {
            boolean closed;

            TrackedInput() {
                super(new byte[] {0, 0, 0, 0});
            }

            @Override
            public void close() throws IOException {
                closed = true;
                super.close();
            }
        }
        var input = new TrackedInput();
        var broken = new ScanFile(directory, message -> {}, path -> input);
        assertTrue(broken.read("world").marks().isEmpty());
        assertTrue(input.closed, "A failed gzip constructor must close the raw stream");
    }

    private interface Payload {
        void write(DataOutputStream output) throws Exception;
    }

    private void rejects(Payload payload, String reason) throws Exception {
        var warnings = new ArrayList<String>();
        var files = new ScanFile(directory, warnings::add);
        files.write("world", ScanStore.State.empty());
        Path file;
        try (var paths = Files.list(directory)) {
            file = paths.findFirst().orElseThrow();
        }
        try (var output = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(file)))) {
            output.writeInt(0x5553434E);
            output.writeInt(1);
            output.writeUTF("world");
            payload.write(output);
        }
        assertTrue(files.read("world").marks().isEmpty());
        assertTrue(
                warnings.stream().anyMatch(message -> message.contains(reason)),
                warnings.toString());
        try (var paths = Files.list(directory)) {
            assertTrue(paths.anyMatch(path -> path.getFileName().toString().contains(".broken-")));
        }
    }

    @Test
    void rejectsAggregateCountsAcrossDimensions() throws Exception {
        rejects(
                output -> {
                    output.writeInt(2);
                    output.writeUTF("first");
                    output.writeInt(128_000);
                    for (long i = 0; i < 128_000; i++) {
                        output.writeLong(i);
                        output.writeByte(0);
                        output.writeInt(0);
                        output.writeByte(0);
                    }
                    output.writeInt(0);
                    output.writeUTF("second");
                    output.writeInt(128_000);
                },
                "entry limit");
    }

    @Test
    void rejectsDuplicateEmptySections() throws Exception {
        rejects(
                output -> {
                    output.writeInt(1);
                    output.writeUTF("dimension");
                    output.writeInt(2);
                    for (int i = 0; i < 2; i++) {
                        output.writeLong(7);
                        output.writeByte(0);
                        output.writeInt(0);
                        output.writeByte(0);
                    }
                },
                "Duplicate scan section");
    }

    @Test
    void rejectsDuplicateDimensions() throws Exception {
        rejects(
                output -> {
                    output.writeInt(2);
                    output.writeUTF("dimension");
                    output.writeInt(0);
                    output.writeInt(0);
                    output.writeUTF("dimension");
                    output.writeInt(0);
                },
                "Duplicate scan dimension");
    }

    @Test
    void rejectsCheckedChunksOutsideThePendingArea() throws Exception {
        rejects(
                output -> {
                    output.writeInt(0);
                    output.writeInt(1);
                    output.writeUTF("dimension");
                    output.writeInt(1);
                    output.writeUTF("stone");
                    for (int i = 0; i < 6; i++) output.writeInt(0);
                    output.writeInt(1);
                    output.writeLong(1); // Chunk x=1 is outside block x=0.
                },
                "Invalid pending chunk progress");
    }

    @Test
    void decodedByteLimitPreservesThePreviousCommit() throws Exception {
        var files = new ScanFile(directory, message -> fail(message));
        files.write("world", ScanStore.State.empty());
        var state = ScanStore.State.empty();
        var colors = new HashMap<String, Integer>();
        String prefix = "x".repeat(64_000);
        for (int i = 0; i < 1050; i++) colors.put(prefix + i, i);
        state.colors().put("dimension", colors);
        var exception = assertThrows(IOException.class, () -> files.write("world", state));
        assertTrue(exception.getMessage().contains("size limit"));
        assertTrue(files.read("world").colors().isEmpty());
    }

    @Test
    void oversizedWritesPreserveThePreviousCommit() throws Exception {
        var files = new ScanFile(directory, message -> fail(message));
        files.write("world", ScanStore.State.empty());
        var state = ScanStore.State.empty();
        var queries = new HashSet<String>();
        for (int i = 0; i < ScanFile.MAX_ENTRIES; i++) queries.add("block-" + i);
        state.queried().put("dimension", queries);
        assertThrows(IOException.class, () -> files.write("world", state));
        assertTrue(files.read("world").queried().isEmpty());
    }
}
