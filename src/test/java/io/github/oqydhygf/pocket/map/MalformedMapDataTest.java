package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Malformed map data from disk or a server must only ever fail with an {@link IOException}. */
final class MalformedMapDataTest {
    private static final int FUZZ_ROUNDS = 3000;

    @TempDir Path tempDir;

    @BeforeAll
    static void bootstrap() {
        // Tile files name their blocks, which needs the block registry.
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private interface Decode {
        void run() throws IOException;
    }

    private static void assertOnlyIOException(Decode decode, byte[] input) {
        try {
            decode.run();
        } catch (IOException expected) {
            // Rejected cleanly.
        } catch (RuntimeException exception) {
            fail("Decoding " + HexFormat.of().formatHex(input) + " threw " + exception, exception);
        }
    }

    private static byte[] mutate(byte[] data, Random random) {
        byte[] copy = data.clone();
        int edits = 1 + random.nextInt(3);
        for (int i = 0; i < edits; i++) {
            int at = random.nextInt(copy.length);
            copy[at] = random.nextBoolean() ? (byte) random.nextInt(256) : (byte) (copy[at] ^ 0x80);
        }
        return random.nextInt(8) == 0 ? Arrays.copyOf(copy, random.nextInt(copy.length)) : copy;
    }

    private static byte[] hillyColors() {
        byte[] colors = new byte[SurfaceData.COLUMNS];
        for (int i = 0; i < colors.length; i++) {
            colors[i] =
                    (i % 5 == 0 ? MapColor.WATER : MapColor.GRASS)
                            .getPackedId(MapColor.Brightness.NORMAL);
        }
        return colors;
    }

    private static short[] hillyHeights() {
        short[] heights = new short[SurfaceData.COLUMNS];
        for (int i = 0; i < heights.length; i++) heights[i] = (short) (60 + (i * 7) % 13);
        return heights;
    }

    private static int[] mixedBlocks() {
        int[] blocks = new int[SurfaceData.COLUMNS];
        int stone = Block.getId(Blocks.STONE.defaultBlockState());
        int grass = Block.getId(Blocks.GRASS_BLOCK.defaultBlockState());
        for (int i = 0; i < blocks.length; i++) {
            blocks[i] = i % 3 == 0 ? 0 : SurfaceData.packBlock(i % 2 == 0 ? stone : grass, -1);
        }
        return blocks;
    }

    /** Column words: some columns with one or two layers, under a little light. */
    private static int[] someColumns() {
        int[] columns = new int[SurfaceData.COLUMNS];
        for (int i = 0; i < columns.length; i++) {
            columns[i] = SurfaceData.packColumn(i % 4 == 0 ? 1 + i % 2 : 0, i % 5);
        }
        return columns;
    }

    /** The layers under {@link #someColumns}: glass and sand at depths from 1 to 9. */
    private static int[] someLayers() {
        int sand = Block.getId(Blocks.SAND.defaultBlockState());
        int glass = Block.getId(Blocks.GLASS.defaultBlockState());
        int[] columns = someColumns();
        int[] layers = new int[SurfaceData.layerTotal(columns, 0)];
        int at = 0;
        for (int i = 0; i < columns.length; i++) {
            for (int k = 0; k < SurfaceData.layerCount(columns[i]); k++) {
                layers[at++] = SurfaceData.packLayer(1 + i % 9 + k, k == 0 ? glass : sand);
            }
        }
        return layers;
    }

    private static byte[] compactChunk() throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(raw)) {
            SurfaceData.writeCompactChunk(out, hillyColors(), 0, hillyHeights(), 0);
            SurfaceData.writeBlockLayer(out, mixedBlocks(), 0);
            SurfaceData.writeBlockLayer(out, someColumns(), 0);
            int[] layers = someLayers();
            SurfaceData.writeLayers(out, layers, layers.length);
        }
        return raw.toByteArray();
    }

    private static void readCompactChunk(byte[] raw) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            SurfaceData.readCompactChunk(
                    in, new byte[SurfaceData.COLUMNS], 0, new short[SurfaceData.COLUMNS], 0);
            SurfaceData.readBlockLayer(in, new int[SurfaceData.COLUMNS], 0);
            int[] columns = new int[SurfaceData.COLUMNS];
            SurfaceData.readBlockLayer(in, columns, 0);
            SurfaceData.checkColumns(columns, 0);
            SurfaceData.readLayers(in, columns, 0);
        }
    }

    private static void readBlockLayer(byte[] raw) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            SurfaceData.readBlockLayer(in, new int[SurfaceData.COLUMNS], 0);
        }
    }

    @Test
    void blockLayerRejectsNegativeAndOversizedPaletteSizes() {
        // -1 as a five-byte varint, the same with bits beyond 32, and 257 (> 256 columns).
        for (String hex : new String[] {"ffffffff0f", "ffffffff7f", "8102", "ffffffff08"}) {
            byte[] raw = HexFormat.of().parseHex(hex);
            assertThrows(IOException.class, () -> readBlockLayer(raw), hex);
        }
    }

    @Test
    void compactChunksRejectTruncatedAndCorruptInput() throws IOException {
        byte[] raw = compactChunk();
        readCompactChunk(raw);
        for (int length = 0; length < raw.length; length++) {
            byte[] truncated = Arrays.copyOf(raw, length);
            assertThrows(IOException.class, () -> readCompactChunk(truncated));
        }
        Random random = new Random(1);
        for (int round = 0; round < FUZZ_ROUNDS; round++) {
            byte[] bad = mutate(raw, random);
            assertOnlyIOException(() -> readCompactChunk(bad), bad);
        }
    }

    private static void decodeDeflatedChunk(
            byte[] compressed, byte[] colors, short[] heights, int[] blocks, int[] columns)
            throws IOException {
        byte[] raw = SurfaceData.inflate(compressed, SurfaceData.MAX_CANONICAL_BYTES * 2);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            SurfaceData.readCompactChunk(in, colors, 0, heights, 0);
            SurfaceData.readBlockLayer(in, blocks, 0);
            SurfaceData.readBlockLayer(in, columns, 0);
            SurfaceData.checkColumns(columns, 0);
            SurfaceData.readLayers(in, columns, 0);
        }
    }

    @Test
    void deflatedChunksRejectCorruptInput() throws IOException {
        byte[] raw = compactChunk();
        byte[] encoded = SurfaceData.deflate(raw, raw.length);
        byte[] colors = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] columns = new int[SurfaceData.COLUMNS];
        decodeDeflatedChunk(encoded, colors, heights, blocks, columns);
        assertArrayEquals(mixedBlocks(), blocks);
        assertArrayEquals(someColumns(), columns);
        Random random = new Random(2);
        for (int round = 0; round < FUZZ_ROUNDS; round++) {
            byte[] badRaw = mutate(raw, random);
            byte[] reencoded = SurfaceData.deflate(badRaw, badRaw.length);
            assertOnlyIOException(
                    () -> decodeDeflatedChunk(reencoded, colors, heights, blocks, columns), badRaw);
            byte[] badCompressed = mutate(encoded, random);
            assertOnlyIOException(
                    () -> decodeDeflatedChunk(badCompressed, colors, heights, blocks, columns),
                    badCompressed);
        }
    }

    @Test
    void voxelChunksRejectNegativeSizesAndCorruptInput() throws IOException {
        int[] states = new int[VoxelChunkData.SECTION_BLOCKS];
        for (int i = 0; i < states.length; i++) states[i] = i % 7;
        short[] biomes = new short[VoxelChunkData.BIOME_CELLS];
        Arrays.fill(biomes, (short) 3);
        VoxelChunkData.Section[] sections = new VoxelChunkData.Section[4];
        sections[1] = VoxelChunkData.packSection(-3, states, biomes);
        sections[3] = VoxelChunkData.packSection(-1, new int[VoxelChunkData.SECTION_BLOCKS], null);
        byte[] encoded = new VoxelChunkData(-4, 4, sections).encodeDeflated();
        byte[] raw = SurfaceData.inflate(encoded, 4 * 1024 * 1024);
        assertEquals(5, VoxelChunkData.decodeDeflated(encoded).stateAt(5, -3 * 16, 0));

        // minSectionY, section count, one section at Y 0 whose palette size is -1.
        byte[] negativePalette = HexFormat.of().parseHex("0000000100010000ffffffff0f");
        assertThrows(
                IOException.class,
                () ->
                        VoxelChunkData.decodeDeflated(
                                SurfaceData.deflate(negativePalette, negativePalette.length)));

        Random random = new Random(3);
        for (int round = 0; round < FUZZ_ROUNDS; round++) {
            byte[] badRaw = mutate(raw, random);
            byte[] reencoded = SurfaceData.deflate(badRaw, badRaw.length);
            assertOnlyIOException(() -> VoxelChunkData.decodeDeflated(reencoded), badRaw);
            byte[] badCompressed = mutate(encoded, random);
            assertOnlyIOException(
                    () -> VoxelChunkData.decodeDeflated(badCompressed), badCompressed);
        }
    }

    private Path writeSampleTile() throws IOException {
        MapTile tile = new MapTile(-1, 2);
        tile.putChunk(
                MapTile.localIndex(-1, 64),
                hillyColors(),
                0,
                hillyHeights(),
                0,
                mixedBlocks(),
                someColumns(),
                0,
                someLayers(),
                7L,
                true);
        tile.putChunk(
                MapTile.localIndex(-2, 65),
                hillyColors(),
                0,
                hillyHeights(),
                0,
                null,
                null,
                0,
                null,
                0L,
                true);
        Path file = tempDir.resolve("t.-1.2.umap");
        MapTile.writeFile(file, tile.snapshot());
        return file;
    }

    private static void assertSameTile(MapTile expected, MapTile actual) {
        for (int i = 0; i < MapTile.CHUNKS_PER_TILE; i++) {
            assertEquals(expected.status(i), actual.status(i));
            assertEquals(expected.hash(i), actual.hash(i));
            assertEquals(expected.stamp(i), actual.stamp(i));
        }
    }

    @Test
    void tileFilesRejectTruncationAndAnyFlippedBit() throws IOException {
        Path file = writeSampleTile();
        byte[] bytes = Files.readAllBytes(file);
        MapTile original = MapTile.readFile(file, -1, 2);
        Path bad = tempDir.resolve("bad.umap");
        for (int length = 0; length < bytes.length; length++) {
            Files.write(bad, Arrays.copyOf(bytes, length));
            assertThrows(IOException.class, () -> MapTile.readFile(bad, -1, 2), "length " + length);
        }
        // The gzip checksum catches flips anywhere in the data; header-only flips change nothing.
        for (int bit = 0; bit < bytes.length * 8; bit++) {
            byte[] flipped = bytes.clone();
            flipped[bit >>> 3] ^= (byte) (1 << (bit & 7));
            Files.write(bad, flipped);
            try {
                assertSameTile(original, MapTile.readFile(bad, -1, 2));
            } catch (IOException expected) {
                // Rejected cleanly.
            }
        }
    }

    @Test
    void tileFilesWithCorruptContentOnlyThrowIOException() throws IOException {
        Path file = writeSampleTile();
        byte[] raw = Files.readAllBytes(file);
        byte[] payload = Arrays.copyOf(raw, raw.length - 4);
        Path bad = tempDir.resolve("bad.umap");
        Random random = new Random(4);
        for (int round = 0; round < FUZZ_ROUNDS; round++) {
            byte[] badPayload = mutate(payload, random);
            Files.write(bad, withCrc(badPayload));
            assertOnlyIOException(() -> MapTile.readFile(bad, -1, 2), badPayload);
        }
        // A tile saved by a newer version is refused rather than misread.
        byte[] newer = payload.clone();
        newer[7] = 99;
        Files.write(bad, withCrc(newer));
        assertThrows(IOException.class, () -> MapTile.readFile(bad, -1, 2));
        Files.write(bad, withCrc(Arrays.copyOf(payload, payload.length + 1)));
        assertThrows(IOException.class, () -> MapTile.readFile(bad, -1, 2));

        // Legacy GZIP layout-8 tiles with corrupt payloads only fail with IOException too.
        MapTile tile = MapTile.readFile(file, -1, 2);
        Path legacy = tempDir.resolve("legacy.umap");
        TileColumnsTest.writeLayout8(
                legacy, tile.snapshot(), SurfaceNames.CURRENT, SurfaceNames.NO_BIOMES);
        byte[] legacyRaw;
        try (GZIPInputStream in = new GZIPInputStream(Files.newInputStream(legacy))) {
            legacyRaw = in.readAllBytes();
        }
        for (int round = 0; round < FUZZ_ROUNDS / 2; round++) {
            byte[] badLegacy = mutate(legacyRaw, random);
            Files.write(bad, gzip(badLegacy));
            assertOnlyIOException(() -> MapTile.readFile(bad, -1, 2), badLegacy);
        }
    }

    @Test
    void metadataClaimingAHugeSizeIsRejectedWithoutAllocatingIt() throws IOException {
        // Reading a real tile first leaves this thread's scratch buffers allocated.
        MapTile.readFile(writeSampleTile(), -1, 2);
        byte[] zeros = new byte[1000];
        Deflater deflater = new Deflater();
        deflater.setInput(zeros);
        deflater.finish();
        byte[] deflated = new byte[200];
        int deflatedLen = deflater.deflate(deflated);
        deflater.end();
        int claimed = 120 << 20;
        MapBytes.Sink payload = new MapBytes.Sink(64);
        payload.writeInt(0x554D4150);
        payload.writeInt(TileFormat.LAYOUT);
        payload.writeInt(SurfaceData.FORMAT);
        payload.writeInt(-1);
        payload.writeInt(2);
        payload.writeByte(0);
        payload.writeByte(1);
        payload.writeVarInt(claimed);
        payload.writeVarInt(deflatedLen);
        payload.writeBytes(deflated, 0, deflatedLen);
        Path bad = tempDir.resolve("claim.umap");
        Files.write(bad, withCrc(Arrays.copyOf(payload.array(), payload.size())));

        com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long before = threads.getCurrentThreadAllocatedBytes();
        assertThrows(IOException.class, () -> MapTile.readFile(bad, -1, 2));
        long allocated = threads.getCurrentThreadAllocatedBytes() - before;
        assertTrue(allocated < claimed / 8, "allocated " + allocated + " bytes");
    }

    private static byte[] withCrc(byte[] payload) {
        byte[] out = Arrays.copyOf(payload, payload.length + 4);
        CRC32 crc = new CRC32();
        crc.update(payload);
        ByteBuffer.wrap(out).putInt(payload.length, (int) crc.getValue());
        return out;
    }

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(gz)) {
            out.write(raw);
        }
        return gz.toByteArray();
    }

    @Test
    void lodFilesRejectTruncationAndFlippedChecksums() throws IOException {
        int[] argb = new int[MapTile.TILE_PIXELS * MapTile.TILE_PIXELS];
        Arrays.fill(argb, 0xFF336699);
        Path file = tempDir.resolve("t.-3.-4.ulod");
        MapTile.writeLodFile(file, 2, -3, -4, argb);
        int[] back = MapTile.readLodFile(file, 2, -3, -4);
        for (int i = 0; i < argb.length; i += 101) {
            LodImagesTest.assertSameLook(argb[i], back[i], "pixel " + i);
        }
        byte[] bytes = Files.readAllBytes(file);
        Path bad = tempDir.resolve("bad.ulod");
        Files.write(bad, Arrays.copyOf(bytes, bytes.length - 4));
        assertThrows(IOException.class, () -> MapTile.readLodFile(bad, 2, -3, -4));
        byte[] flipped = bytes.clone();
        flipped[bytes.length - 6] ^= 1; // inside the JPEG, under the CRC-32 trailer
        Files.write(bad, flipped);
        assertThrows(IOException.class, () -> MapTile.readLodFile(bad, 2, -3, -4));
    }

    @Test
    void blockAndBiomeNamesRoundTripThroughTileFiles() throws IOException {
        int stairs = Block.getId(Blocks.OAK_STAIRS.defaultBlockState());
        int water = Block.getId(Blocks.WATER.defaultBlockState());
        int[] blocks = new int[SurfaceData.COLUMNS];
        for (int i = 0; i < blocks.length; i++) {
            blocks[i] = SurfaceData.packBlock(i % 2 == 0 ? stairs : water, i % 4 < 2 ? 7 : -1);
        }
        MapTile tile = new MapTile(0, 0);
        int idx = MapTile.localIndex(3, 4);
        tile.putChunk(
                idx,
                hillyColors(),
                0,
                hillyHeights(),
                0,
                blocks,
                someColumns(),
                0,
                someLayers(),
                1L,
                true);
        Path file = tempDir.resolve("t.0.0.umap");
        MapTile.writeFile(
                file, tile.snapshot(), SurfaceNames.CURRENT, biomes("minecraft:plains", 7));

        // The loading world numbers its biomes differently; names map them back.
        MapTile loaded =
                MapTile.readFile(
                        file, 0, 0, SurfaceNames.fixedBlocks(), biomes("minecraft:plains", 21));
        int off = loaded.chunkDataOffset(idx);
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            int word = loaded.blockWordsCopy()[off + i];
            assertEquals(i % 2 == 0 ? stairs : water, SurfaceData.blockState(word));
            assertEquals(i % 4 < 2 ? 21 : -1, SurfaceData.blockBiome(word));
        }
        int[] columns = someColumns();
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            assertEquals(columns[i], loaded.columnWordsCopy()[off + i], "Column " + i);
        }
        assertArrayEquals(someLayers(), loaded.layersOf(idx));
    }

    @Test
    void blocksAreNamedByTheNumberingTheyWereSampledUnder() throws IOException {
        int glass = Block.getId(Blocks.GLASS.defaultBlockState());
        int stone = Block.getId(Blocks.STONE.defaultBlockState());
        // A server's numbering, where the client's stone number is glass, kept after leaving it.
        SurfaceNames.Blocks server =
                new SurfaceNames.Blocks() {
                    @Override
                    public String name(int stateId) {
                        return SurfaceNames.stateName(stateId == stone ? glass : stateId);
                    }

                    @Override
                    public int id(String name) {
                        int id = SurfaceNames.stateId(name);
                        return id == glass ? stone : id;
                    }
                };
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(stone, -1));
        MapTile tile = new MapTile(0, 0);
        int idx = MapTile.localIndex(1, 2);
        tile.putChunk(idx, hillyColors(), 0, hillyHeights(), 0, blocks, null, 0, null, 1L, true);
        Path file = tempDir.resolve("t.0.0.umap");
        MapTile.writeFile(file, tile.snapshot(), server, SurfaceNames.NO_BIOMES);

        MapTile loaded = MapTile.readFile(file, 0, 0);
        int off = loaded.chunkDataOffset(idx);
        assertEquals(glass, SurfaceData.blockState(loaded.blockWordsCopy()[off]));
        MapTile again = MapTile.readFile(file, 0, 0, server, SurfaceNames.NO_BIOMES);
        assertEquals(stone, SurfaceData.blockState(again.blockWordsCopy()[off]));
    }

    @Test
    void fixedBlocksKeepTheNumberingInUse() {
        SurfaceNames.Blocks fixed = SurfaceNames.fixedBlocks();
        for (var state :
                new net.minecraft.world.level.block.state.BlockState[] {
                    Blocks.OAK_STAIRS.defaultBlockState(), Blocks.WATER.defaultBlockState()
                }) {
            int id = Block.getId(state);
            assertEquals(SurfaceNames.stateName(id), fixed.name(id));
            assertEquals(id, fixed.id(fixed.name(id)));
            // Worked out once: every tile load names the same states again.
            assertSame(fixed.name(id), fixed.name(id));
            assertEquals(id, fixed.id(fixed.name(id)));
        }
        assertEquals("", fixed.name(0));
        assertEquals("", fixed.name(Integer.MAX_VALUE));
        assertEquals(0, fixed.id("minecraft:no_such_block"));
        assertEquals(0, fixed.id("minecraft:no_such_block"), "Unknown names are remembered too");
    }

    static SurfaceNames.Biomes biomes(String name, int id) {
        return new SurfaceNames.Biomes() {
            @Override
            public int id(String biome) {
                return biome.equals(name) ? id : -1;
            }

            @Override
            public String name(int biome) {
                return biome == id ? name : null;
            }
        };
    }
}
