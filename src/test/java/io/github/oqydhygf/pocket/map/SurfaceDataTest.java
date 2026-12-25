package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import com.google.common.hash.Hashing;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

final class SurfaceDataTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void canonicalHashMatchesRawCanonicalBytesAndDetectsSingleBitChange() {
        byte[] base = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        byte[] colors = new byte[SurfaceData.COLUMNS];
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int idx = (lz << 4) | lx;
                base[idx] = (byte) ((lx + lz) % 3 == 0 ? MapColor.GRASS.id : MapColor.STONE.id);
                heights[idx] = (short) (64 + (lz / 3) - (lx / 5));
            }
        }
        SurfaceData.applyShades(base, heights, 0, colors, 0);

        byte[] canonical = new byte[SurfaceData.MAX_CANONICAL_BYTES];
        int length =
                SurfaceData.writeCanonical(colors, 0, heights, 0, null, null, 0, null, canonical);
        long h1 = SurfaceData.hashCanonical(colors, 0, heights, 0, null, null, 0, null);
        long h2 = Hashing.farmHashFingerprint64().hashBytes(canonical, 0, length).asLong();
        assertEquals(h1, h2);

        heights[137] += 1;
        long h3 = SurfaceData.hashCanonical(colors, 0, heights, 0, null, null, 0, null);
        assertNotEquals(h1, h3);

        heights[137] -= 1;
        colors[200] ^= 1;
        long h4 = SurfaceData.hashCanonical(colors, 0, heights, 0, null, null, 0, null);
        assertNotEquals(h1, h4);
    }

    @Test
    void shadingRulesAreStrictlyIntraChunk() {
        byte[] base = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        byte[] packed = new byte[SurfaceData.COLUMNS];
        Arrays.fill(base, (byte) MapColor.GRASS.id);
        Arrays.fill(heights, (short) 64);
        // Column lx=3: row 0 = 64 (NORMAL), row 1 = 65 (HIGH), row 2 = 65 (NORMAL), row 3 = 63
        // (LOW)
        heights[0 * 16 + 3] = 64;
        heights[1 * 16 + 3] = 65;
        heights[2 * 16 + 3] = 65;
        heights[3 * 16 + 3] = 63;
        base[4 * 16 + 3] = 0;
        heights[4 * 16 + 3] = SurfaceData.NO_HEIGHT;
        heights[5 * 16 + 3] = 50;

        SurfaceData.applyShades(base, heights, 0, packed, 0);

        assertEquals(MapColor.GRASS.getPackedId(MapColor.Brightness.NORMAL), packed[0 * 16 + 3]);
        assertEquals(MapColor.GRASS.getPackedId(MapColor.Brightness.HIGH), packed[1 * 16 + 3]);
        assertEquals(MapColor.GRASS.getPackedId(MapColor.Brightness.NORMAL), packed[2 * 16 + 3]);
        assertEquals(MapColor.GRASS.getPackedId(MapColor.Brightness.LOW), packed[3 * 16 + 3]);
        assertEquals(0, packed[4 * 16 + 3]);
        assertEquals(MapColor.GRASS.getPackedId(MapColor.Brightness.NORMAL), packed[5 * 16 + 3]);
    }

    @Test
    void clearBlocksTakeTheColorOfWhatIsUnderThem() {
        int minY = -64;
        int height = 384;
        int bits = Mth.ceillog2(height + 1);
        SimpleBitStorage ws = new SimpleBitStorage(bits, 256);
        SimpleBitStorage mb = new SimpleBitStorage(bits, 256);
        SimpleBitStorage mbnl = new SimpleBitStorage(bits, 256);

        // Column (0,0): WORLD_SURFACE has grass -> picks y=70
        ws.set(0, 70 - minY + 1);
        mb.set(0, 69 - minY + 1);
        // Column (1,0): WORLD_SURFACE has a torch at y=71, MOTION_BLOCKING has stone at y=70
        ws.set(1, 71 - minY + 1);
        mb.set(1, 70 - minY + 1);
        // Column (2,0): empty void
        ws.set(2, 0);
        mb.set(2, 0);
        mbnl.set(2, 0);
        // Column (3,0): WS and MB are glass, MBNL has dirt at y=60
        ws.set(3, 75 - minY + 1);
        mb.set(3, 72 - minY + 1);
        mbnl.set(3, 60 - minY + 1);

        byte[] colors = new byte[256];
        short[] heights = new short[256];
        SurfaceData.sampleFromStorage(
                ws.getRaw(),
                mb.getRaw(),
                mbnl.getRaw(),
                minY,
                height,
                false,
                height,
                column(
                        Map.of(
                                new BlockPos(0, 70, 0), Blocks.GRASS_BLOCK,
                                new BlockPos(1, 71, 0), Blocks.TORCH,
                                new BlockPos(1, 70, 0), Blocks.STONE,
                                new BlockPos(3, 75, 0), Blocks.GLASS,
                                new BlockPos(3, 72, 0), Blocks.GLASS,
                                new BlockPos(3, 60, 0), Blocks.DIRT)),
                colors,
                0,
                heights,
                0,
                null,
                null,
                0);

        assertEquals(MapColor.GRASS.getPackedId(MapColor.Brightness.NORMAL), colors[0]);
        assertEquals(70, heights[0]);
        assertEquals(MapColor.STONE.getPackedId(MapColor.Brightness.NORMAL), colors[1]);
        assertEquals(71, heights[1]);
        assertEquals(0, colors[2]);
        assertEquals(SurfaceData.NO_HEIGHT, heights[2]);
        assertEquals(MapColor.DIRT.getPackedId(MapColor.Brightness.NORMAL), colors[3]);
        assertEquals(75, heights[3]);
    }

    @Test
    void compactEncodingRoundTripsAndHitsTargetSize() throws Exception {
        byte[] base = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        byte[] colors = new byte[SurfaceData.COLUMNS];

        // Realistic rolling hills terrain chunk
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int idx = (lz << 4) | lx;
                int h =
                        64
                                + (int)
                                        Math.round(
                                                3.0 * Math.sin(lx * 0.25)
                                                        + 2.0 * Math.cos(lz * 0.25));
                heights[idx] = (short) h;
                base[idx] = (byte) (h < 63 ? MapColor.WATER.id : MapColor.GRASS.id);
            }
        }
        SurfaceData.applyShades(base, heights, 0, colors, 0);

        byte[] encoded = encodeDeflated(colors, heights, null, null, null);
        assertTrue(
                encoded.length <= 250,
                "Expected ~0.2 KB per chunk on typical terrain, got " + encoded.length + " bytes");

        byte[] decColors = new byte[SurfaceData.COLUMNS];
        short[] decHeights = new short[SurfaceData.COLUMNS];
        decodeDeflated(encoded, decColors, decHeights, null, null);
        assertArrayEquals(colors, decColors);
        assertArrayEquals(heights, decHeights);

        // Also test adversarial random heights (including NO_HEIGHT and extreme jumps)
        Random rng = new Random(42);
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            colors[i] = (byte) rng.nextInt(248);
            heights[i] = (i % 7 == 0) ? SurfaceData.NO_HEIGHT : (short) (rng.nextInt(384) - 64);
        }
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(raw)) {
            SurfaceData.writeCompactChunk(out, colors, 0, heights, 0);
        }
        try (DataInputStream in =
                new DataInputStream(new ByteArrayInputStream(raw.toByteArray()))) {
            SurfaceData.readCompactChunk(in, decColors, 0, decHeights, 0);
        }
        assertArrayEquals(colors, decColors);
        assertArrayEquals(heights, decHeights);
    }

    @Test
    void downsampleAveragesOpaquePixelsAndIgnoresTransparent() {
        int[] src = new int[4 * 4];
        // Top-left 2x2: two opaque pixels (red and blue) and two transparent -> purple (127, 0,
        // 127)
        src[0] = 0xFFFF0000;
        src[1] = 0xFF0000FF;
        src[4] = 0;
        src[5] = 0;
        // Top-right 2x2: all transparent -> 0
        // Bottom-left 2x2: four identical green pixels -> green
        src[8] = 0xFF00C000;
        src[9] = 0xFF00C000;
        src[12] = 0xFF00C000;
        src[13] = 0xFF00C000;

        int[] dst = new int[4 * 4];
        SurfaceData.downsample2x2(src, 4, dst, 2, 2, 4);

        assertEquals(0xFF7F007F, dst[2 * 4 + 2]);
        assertEquals(0, dst[2 * 4 + 3]);
        assertEquals(0xFF00C000, dst[3 * 4 + 2]);
        assertEquals(0, dst[3 * 4 + 3]);
    }

    @Test
    void blockLayerRoundTripsThroughCompactEncoding() throws Exception {
        int[] blocks = new int[SurfaceData.COLUMNS];
        for (int i = 0; i < blocks.length; i++) {
            blocks[i] = i % 7 == 0 ? 0 : SurfaceData.packBlock(1 + (i % 5) * 1000, i % 3 - 1);
        }
        byte[] colors = new byte[SurfaceData.COLUMNS];
        Arrays.fill(colors, (byte) 5);
        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, (short) 70);
        int[] columns = new int[SurfaceData.COLUMNS];
        int total = 0;
        for (int i = 0; i < columns.length; i += 3) {
            columns[i] = SurfaceData.packColumn(i % 4, i % 16);
            total += i % 4;
        }
        int[] layers = new int[total];
        for (int k = 0; k < total; k++) layers[k] = SurfaceData.packLayer(1 + k % 300, 42 + k);
        byte[] encoded = encodeDeflated(colors, heights, blocks, columns, layers);
        int[] decoded = new int[SurfaceData.COLUMNS];
        int[] decodedColumns = new int[SurfaceData.COLUMNS];
        int[] decodedLayers =
                decodeDeflated(
                        encoded,
                        new byte[SurfaceData.COLUMNS],
                        new short[SurfaceData.COLUMNS],
                        decoded,
                        decodedColumns);
        assertArrayEquals(blocks, decoded);
        assertArrayEquals(columns, decodedColumns);
        assertArrayEquals(layers, decodedLayers);
        assertNotEquals(
                SurfaceData.hashCanonical(colors, 0, heights, 0, null, null, 0, null),
                SurfaceData.hashCanonical(colors, 0, heights, 0, blocks, null, 0, null),
                "Block words are part of the canonical hash");
        assertNotEquals(
                SurfaceData.hashCanonical(colors, 0, heights, 0, blocks, null, 0, null),
                SurfaceData.hashCanonical(colors, 0, heights, 0, blocks, columns, 0, layers),
                "Column words and layers are part of the canonical hash");
        int[] deeper = layers.clone();
        deeper[0] = SurfaceData.packLayer(SurfaceData.layerDepth(layers[0]) + 1, 42);
        assertNotEquals(
                SurfaceData.hashCanonical(colors, 0, heights, 0, blocks, columns, 0, layers),
                SurfaceData.hashCanonical(colors, 0, heights, 0, blocks, columns, 0, deeper),
                "A layer's depth is part of the canonical hash");
        assertEquals(
                SurfaceData.hashCanonical(colors, 0, heights, 0, null, null, 0, null),
                SurfaceData.hashCanonical(
                        colors,
                        0,
                        heights,
                        0,
                        new int[SurfaceData.COLUMNS],
                        new int[SurfaceData.COLUMNS],
                        0,
                        SurfaceData.NO_LAYERS),
                "No blocks hashes like all-unknown blocks");
    }

    @Test
    void layersMustMatchTheirColumns() throws Exception {
        int[] columns = new int[SurfaceData.COLUMNS];
        columns[3] = SurfaceData.packColumn(2, 0);
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(raw)) {
            SurfaceData.writeLayers(out, new int[] {SurfaceData.packLayer(1, 5)}, 1);
        }
        assertThrows(
                java.io.IOException.class,
                () ->
                        SurfaceData.readLayers(
                                new DataInputStream(new ByteArrayInputStream(raw.toByteArray())),
                                columns,
                                0));
        columns[3] = SurfaceData.packColumn(1, 0) | 0x1000;
        assertThrows(java.io.IOException.class, () -> SurfaceData.checkColumns(columns, 0));
    }

    @Test
    void columnsReadFromOlderVersionsKeepNotKnowingWhatLiesUnder() throws Exception {
        int column = SurfaceData.withUnknownBelow(SurfaceData.packColumn(1, 9));
        assertTrue(SurfaceData.isUnknownBelow(column));
        assertFalse(SurfaceData.isUnknownBelow(SurfaceData.packColumn(1, 9)));
        assertEquals(1, SurfaceData.layerCount(column));
        assertEquals(9, SurfaceData.columnLight(column));
        // Relit, it still does not know.
        column = SurfaceData.withLight(column, 3);
        assertTrue(SurfaceData.isUnknownBelow(column));
        assertEquals(3, SurfaceData.columnLight(column));
        int[] columns = new int[SurfaceData.COLUMNS];
        columns[5] = column;
        SurfaceData.checkColumns(columns, 0);
    }

    @Test
    void blockWordsPackStateAndBiome() {
        int word = SurfaceData.packBlock(12345, 42);
        assertEquals(12345, SurfaceData.blockState(word));
        assertEquals(42, SurfaceData.blockBiome(word));
        assertEquals(-1, SurfaceData.blockBiome(SurfaceData.packBlock(7, -1)));
        assertEquals(0, SurfaceData.packBlock(0, 3));
    }

    @Test
    void ceilingSamplingFindsNetherFloorAndOpenSkyScansPastGlassRoof() {
        // Ceiling dimension (Nether-like): bedrock roof at Y=125..127, air Y=40..124, netherrack
        // floor at Y=39, solid wall column at (1,0).
        byte[] colors = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        SurfaceData.sampleFromStorage(
                null,
                null,
                null,
                0,
                256,
                true,
                128,
                (lx, y, lz) -> {
                    if (lx == 0 && lz == 0) {
                        if (y >= 125 && y <= 127) return MapColor.STONE.id;
                        if (y <= 39) return MapColor.NETHER.id;
                        return 0;
                    }
                    if (lx == 1 && lz == 0) {
                        return MapColor.STONE.id; // solid all the way from roof to bottom
                    }
                    return 0;
                },
                colors,
                0,
                heights,
                0,
                null,
                null,
                0);
        assertEquals(MapColor.NETHER.id, (colors[0] & 0xFF) >> 2);
        assertEquals(39, heights[0]);
        assertEquals(MapColor.STONE.id, (colors[1] & 0xFF) >> 2);
        assertEquals(127, heights[1]);

        // Open-sky dimension with clear glass at Y=80 over grass at Y=64.
        int minY = -64;
        int height = 384;
        int bits = Mth.ceillog2(height + 1);
        SimpleBitStorage ws = new SimpleBitStorage(bits, 256);
        ws.set(0, 80 - minY + 1);
        SurfaceData.sampleFromStorage(
                ws.getRaw(),
                ws.getRaw(),
                ws.getRaw(),
                minY,
                height,
                false,
                height,
                column(
                        Map.of(
                                new BlockPos(0, 80, 0), Blocks.GLASS,
                                new BlockPos(0, 64, 0), Blocks.GRASS_BLOCK)),
                colors,
                0,
                heights,
                0,
                null,
                null,
                0);
        assertEquals(MapColor.GRASS.id, (colors[0] & 0xFF) >> 2);
        assertEquals(80, heights[0]);
    }

    /** These blocks, by their place in the chunk, and air everywhere else. */
    private static SurfaceData.BlockColorAt column(Map<BlockPos, Block> blocks) {
        return new SurfaceData.BlockColorAt() {
            private BlockState at(int lx, int y, int lz) {
                return blocks.getOrDefault(new BlockPos(lx, y, lz), Blocks.AIR).defaultBlockState();
            }

            @Override
            public int colorId(int lx, int y, int lz) {
                return at(lx, y, lz).getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).id;
            }

            @Override
            public int stateId(int lx, int y, int lz) {
                return Block.getId(at(lx, y, lz));
            }
        };
    }

    private static byte[] encodeDeflated(
            byte[] colors, short[] heights, int[] blocks, int[] columns, int[] layers)
            throws Exception {
        ByteArrayOutputStream raw = new ByteArrayOutputStream(256);
        try (DataOutputStream out = new DataOutputStream(raw)) {
            SurfaceData.writeCompactChunk(out, colors, 0, heights, 0);
            SurfaceData.writeBlockLayer(out, blocks, 0);
            SurfaceData.writeBlockLayer(out, columns, 0);
            SurfaceData.writeLayers(out, layers, layers == null ? 0 : layers.length);
        }
        return SurfaceData.deflate(raw.toByteArray(), raw.size());
    }

    private static int[] decodeDeflated(
            byte[] compressed, byte[] colors, short[] heights, int[] blocks, int[] columns)
            throws Exception {
        if (columns == null) columns = new int[SurfaceData.COLUMNS];
        byte[] raw = SurfaceData.inflate(compressed, SurfaceData.MAX_CANONICAL_BYTES * 2);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            SurfaceData.readCompactChunk(in, colors, 0, heights, 0);
            SurfaceData.readBlockLayer(in, blocks, 0);
            SurfaceData.readBlockLayer(in, columns, 0);
            SurfaceData.checkColumns(columns, 0);
            return SurfaceData.readLayers(in, columns, 0);
        }
    }

    @Test
    void colorsPackedByStepMatchThosePackedByHeights() {
        short[] heights = {-64, -1, 0, 1, 62, 63, 64, 319, Short.MAX_VALUE, Short.MIN_VALUE + 1};
        for (int color = 0; color < 64; color++) {
            for (short h : heights) {
                for (short north : heights) {
                    assertEquals(
                            SurfaceData.packColor(color, h, north),
                            SurfaceData.packColorByStep(color, h - north),
                            color + " at " + h + " south of " + north);
                }
                // Nothing known to the north: as level ground.
                assertEquals(
                        SurfaceData.packColor(color, h, SurfaceData.NO_HEIGHT),
                        SurfaceData.packColorByStep(color, 0));
            }
        }
    }

    @Test
    void columnWordsTakeLayersAndLightApart() {
        for (int light = 0; light <= SurfaceData.MAX_LIGHT; light++) {
            for (int layers = 0; layers <= SurfaceData.MAX_LAYERS; layers++) {
                int bare = SurfaceData.packColumn(0, light);
                assertEquals(
                        SurfaceData.packColumn(layers, light),
                        SurfaceData.withLayers(bare, layers));
            }
        }
    }
}
