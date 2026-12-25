package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.CRC32;
import java.util.zip.GZIPOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tile files (layout 9) read back exactly, and older layouts still read and migrate. */
final class TileColumnsTest {
    @TempDir Path tempDir;

    private static final List<Integer> STATES = new ArrayList<>();

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // TileReliefTest sets this up too.
        STATES.clear();
        for (Block block :
                new Block[] {
                    Blocks.GRASS_BLOCK,
                    Blocks.STONE,
                    Blocks.WATER,
                    Blocks.SAND,
                    Blocks.OAK_LEAVES,
                    Blocks.OAK_LOG,
                    Blocks.GLASS,
                    Blocks.SHORT_GRASS,
                    Blocks.KELP,
                    Blocks.TORCH,
                    Blocks.OAK_STAIRS,
                    Blocks.SNOW
                }) {
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                STATES.add(Block.getId(state));
                if (STATES.size() % 7 == 0) break;
            }
        }
    }

    private static final SurfaceNames.Biomes BIOMES =
            new SurfaceNames.Biomes() {
                @Override
                public int id(String name) {
                    return name.startsWith("test:biome")
                            ? Integer.parseInt(name.substring(10))
                            : -1;
                }

                @Override
                public String name(int id) {
                    return id < 40 ? "test:biome" + id : null;
                }
            };

    /**
     * A tile of random chunks: heights from hills to the void, known and unknown blocks (some
     * biomes unnamed), up to {@value SurfaceData#MAX_LAYERS} layers in any order, light, columns
     * not knowing what lies under them, colors mostly as sampled and some told otherwise.
     */
    static MapTile randomTile(int tx, int tz, long seed, double fill) {
        Random random = new Random(seed);
        MapTile tile = new MapTile(tx, tz);
        byte[] colors = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] columns = new int[SurfaceData.COLUMNS];
        for (int local = 0; local < MapTile.CHUNKS_PER_TILE; local++) {
            if (random.nextDouble() >= fill) continue;
            IntArrayList layers = new IntArrayList();
            int base = 40 + random.nextInt(60);
            for (int c = 0; c < SurfaceData.COLUMNS; c++) {
                boolean empty = random.nextInt(50) == 0;
                int h =
                        empty
                                ? SurfaceData.NO_HEIGHT
                                : random.nextInt(40) == 0
                                        ? random.nextInt(65536) - 32768
                                        : base + (c & 15) / 3 + random.nextInt(3);
                heights[c] = (short) h;
                int state = STATES.get(random.nextInt(STATES.size()));
                int biome = random.nextInt(45) - 2;
                blocks[c] =
                        empty || random.nextInt(30) == 0 ? 0 : SurfaceData.packBlock(state, biome);
                int count = empty ? 0 : random.nextInt(4) == 0 ? random.nextInt(9) : 0;
                int light = empty ? 0 : random.nextInt(6) == 0 ? random.nextInt(16) : 0;
                int column = SurfaceData.packColumn(count, light);
                if (count > 0 && random.nextInt(5) == 0)
                    column = SurfaceData.withUnknownBelow(column);
                columns[c] = column;
                int color = SurfaceNames.CURRENT.mapColor(SurfaceData.blockState(blocks[c]));
                int depth = 0;
                for (int k = 0; k < count; k++) {
                    depth =
                            random.nextInt(10) == 0
                                    ? 1 + random.nextInt(SurfaceData.MAX_DEPTH)
                                    : depth + 1 + random.nextInt(4);
                    depth = Math.min(depth, SurfaceData.MAX_DEPTH);
                    int layerState =
                            random.nextInt(20) == 0 ? 0 : STATES.get(random.nextInt(STATES.size()));
                    layers.add(SurfaceData.packLayer(depth, layerState));
                    if (color == 0) color = SurfaceNames.CURRENT.mapColor(layerState);
                }
                short north = c < 16 ? SurfaceData.NO_HEIGHT : heights[c - 16];
                colors[c] =
                        random.nextInt(25) == 0
                                ? (byte) random.nextInt(256)
                                : SurfaceData.packColor(color, (short) h, north);
            }
            long stamp =
                    switch (random.nextInt(4)) {
                        case 0 -> 0L;
                        case 1 -> Long.MIN_VALUE + random.nextInt(1000);
                        case 2 -> Long.MAX_VALUE - random.nextInt(1000);
                        default -> random.nextLong();
                    };
            tile.putChunk(
                    local,
                    colors,
                    0,
                    heights,
                    0,
                    blocks,
                    columns,
                    0,
                    layers.toIntArray(),
                    stamp,
                    true);
        }
        return tile;
    }

    /** Every chunk the same: status, stamp, every array and its hash. */
    static void assertSameTile(MapTile expected, MapTile actual) {
        assertEquals(expected.presentCount(), actual.presentCount());
        for (int i = 0; i < MapTile.CHUNKS_PER_TILE; i++) {
            assertEquals(expected.status(i), actual.status(i), "status of " + i);
            if (expected.status(i) != SurfaceData.STATUS_PRESENT) continue;
            assertEquals(expected.stamp(i), actual.stamp(i), "stamp of " + i);
            int a = expected.chunkDataOffset(i);
            int b = actual.chunkDataOffset(i);
            int n = SurfaceData.COLUMNS;
            assertArrayEquals(
                    Arrays.copyOfRange(expected.colorsArray(), a, a + n),
                    Arrays.copyOfRange(actual.colorsArray(), b, b + n),
                    "colors of " + i);
            assertArrayEquals(
                    Arrays.copyOfRange(expected.heightsArray(), a, a + n),
                    Arrays.copyOfRange(actual.heightsArray(), b, b + n),
                    "heights of " + i);
            assertArrayEquals(
                    Arrays.copyOfRange(expected.blockWordsCopy(), a, a + n),
                    Arrays.copyOfRange(actual.blockWordsCopy(), b, b + n),
                    "blocks of " + i);
            assertArrayEquals(
                    Arrays.copyOfRange(expected.columnWordsCopy(), a, a + n),
                    Arrays.copyOfRange(actual.columnWordsCopy(), b, b + n),
                    "columns of " + i);
            assertArrayEquals(expected.layersOf(i), actual.layersOf(i), "layers of " + i);
            long hash =
                    SurfaceData.hashCanonical(
                            actual.colorsArray(),
                            b,
                            actual.heightsArray(),
                            b,
                            actual.blockWordsCopy(),
                            actual.columnWordsCopy(),
                            b,
                            actual.layersOf(i));
            assertEquals(expected.hash(i), hash, "hash of " + i);
            assertEquals(expected.hash(i), actual.hash(i), "hash of " + i);
        }
    }

    /** What a tile holds once its block words and layers went through names and back. */
    private static MapTile named(MapTile tile) {
        MapTile.Snapshot snap = tile.snapshot();
        int[] blocks = snap.blocks().clone();
        for (int i = 0; i < blocks.length; i++) {
            int biome = SurfaceData.blockBiome(blocks[i]);
            if (BIOMES.name(biome) == null) {
                blocks[i] = SurfaceData.packBlock(SurfaceData.blockState(blocks[i]), -1);
            }
        }
        return MapTile.fromSnapshot(
                new MapTile.Snapshot(
                        snap.tileX(),
                        snap.tileZ(),
                        snap.presentIndices(),
                        snap.presentStamps(),
                        snap.colors(),
                        snap.heights(),
                        blocks,
                        snap.columns(),
                        snap.layers()));
    }

    private MapTile roundTrip(MapTile tile) throws IOException {
        Path file = tempDir.resolve("t." + tile.tileX + "." + tile.tileZ + ".umap");
        MapTile.writeFile(file, tile.snapshot(), SurfaceNames.CURRENT, BIOMES);
        return MapTile.readFile(file, tile.tileX, tile.tileZ, SurfaceNames.CURRENT, BIOMES);
    }

    @Test
    void fullSparseAndEmptyTilesReadBackExactly() throws IOException {
        for (double fill : new double[] {1.0, 0.3, 0.02, 0.0}) {
            MapTile tile = randomTile(-3, 7, Double.doubleToLongBits(fill), fill);
            assertSameTile(named(tile), roundTrip(tile));
        }
        MapTile full = randomTile(1, 1, 99, 1.0);
        assertEquals(MapTile.CHUNKS_PER_TILE, full.presentCount());
        assertSameTile(named(full), roundTrip(full));
    }

    /** Sets of {@link TerrainTiles} features: each kind alone, with each extra, and all mixed. */
    static int[] terrainMixes() {
        IntArrayList mixes = new IntArrayList();
        int[] kinds = {
            TerrainTiles.PLAINS,
            TerrainTiles.HILLS,
            TerrainTiles.OCEAN,
            TerrainTiles.OCEAN | TerrainTiles.KELP,
            TerrainTiles.MEADOW,
            TerrainTiles.FOREST,
            TerrainTiles.RIVER,
            TerrainTiles.BUILT
        };
        for (int kind : kinds) {
            mixes.add(kind);
            mixes.add(kind | TerrainTiles.BIOMES);
            mixes.add(kind | TerrainTiles.LIT);
            mixes.add(kind | TerrainTiles.HOLES | TerrainTiles.GAPS);
            mixes.add(kind | TerrainTiles.HILLS | TerrainTiles.BIOMES | TerrainTiles.GAPS);
        }
        mixes.add(TerrainTiles.PLAINS | TerrainTiles.OCEAN | TerrainTiles.KELP);
        mixes.add(TerrainTiles.MEADOW | TerrainTiles.FOREST | TerrainTiles.RIVER);
        mixes.add(TerrainTiles.EVERYTHING & ~TerrainTiles.HOLES);
        mixes.add(TerrainTiles.EVERYTHING & ~TerrainTiles.GAPS);
        mixes.add(TerrainTiles.EVERYTHING);
        return mixes.toIntArray();
    }

    @Test
    void terrainTilesReadBackExactly() throws IOException {
        long seed = 40;
        for (int mix : terrainMixes()) {
            MapTile tile = TerrainTiles.tile(3, -2, seed++, mix);
            assertTrue(tile.presentCount() > 500, "chunks of mix " + mix);
            assertSameTile(named(tile), roundTrip(tile));
        }
    }

    @Test
    void lonelyAndCheckeredChunksReadBackExactly() throws IOException {
        MapTile source = randomTile(0, 0, 5, 1.0);
        MapTile.Snapshot all = source.snapshot();
        for (int pattern = 0; pattern < 3; pattern++) {
            MapTile tile = new MapTile(4, -9);
            for (int i = 0; i < all.presentIndices().length; i++) {
                int local = all.presentIndices()[i];
                int cx = local & MapTile.TILE_MASK;
                int cz = local >>> MapTile.TILE_SHIFT;
                boolean keep =
                        switch (pattern) {
                            case 0 -> ((cx + cz) & 1) == 0; // checkered: no west or north
                            case 1 -> cx == 31 || cz == 0; // the tile's east and north edges
                            default -> local == 527; // one lonely chunk
                        };
                if (!keep) continue;
                int off = i * SurfaceData.COLUMNS;
                tile.putChunk(
                        local,
                        all.colors(),
                        off,
                        all.heights(),
                        off,
                        all.blocks(),
                        all.columns(),
                        off,
                        all.layers()[i],
                        all.presentStamps()[i],
                        true);
            }
            assertSameTile(named(tile), roundTrip(tile));
        }
    }

    @Test
    void colorsAreToldFromBlocksAndOnlyOddOnesAreStored() throws IOException {
        int grass = Block.getId(Blocks.GRASS_BLOCK.defaultBlockState());
        int glass = Block.getId(Blocks.GLASS.defaultBlockState());
        int torch = Block.getId(Blocks.TORCH.defaultBlockState());
        int stone = Block.getId(Blocks.STONE.defaultBlockState());
        byte[] colors = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] columns = new int[SurfaceData.COLUMNS];
        IntArrayList layers = new IntArrayList();
        for (int c = 0; c < SurfaceData.COLUMNS; c++) {
            heights[c] = (short) (64 + (c * 13 % 7));
            short north = c < 16 ? SurfaceData.NO_HEIGHT : heights[c - 16];
            if (c % 4 == 0) {
                // Glass over a torch over stone: colored as the stone, two layers down.
                blocks[c] = SurfaceData.packBlock(glass, -1);
                columns[c] = SurfaceData.packColumn(2, 0);
                layers.add(SurfaceData.packLayer(1, torch));
                layers.add(SurfaceData.packLayer(2, stone));
                colors[c] = SurfaceData.packColor(MapColor.STONE.id, heights[c], north);
            } else {
                blocks[c] = SurfaceData.packBlock(grass, -1);
                colors[c] = SurfaceData.packColor(MapColor.GRASS.id, heights[c], north);
            }
        }
        // Two odd ones: an unknown block keeping its color, and a color sampled otherwise.
        blocks[17] = 0;
        colors[200] = MapColor.FIRE.getPackedId(MapColor.Brightness.HIGH);
        MapTile tile = new MapTile(0, 0);
        tile.putChunk(3, colors, 0, heights, 0, blocks, columns, 0, layers.toIntArray(), 5L, true);
        Layout8Writer.Streams streams = new Layout8Writer.Streams(SurfaceData.COLUMNS);
        Layout8Writer.write(streams, tile.snapshot(), SurfaceNames.CURRENT, BIOMES);
        assertEquals(2, streams.colorValues.size(), "Only the odd colors are stored");
        assertSameTile(tile, roundTrip(tile));

        // Chunks sampled with no blocks at all keep every color, each stored as told otherwise.
        MapTile bare = new MapTile(0, 0);
        bare.putChunk(8, colors, 0, heights, 0, 9L, true);
        assertSameTile(bare, roundTrip(bare));
    }

    @Test
    void colorsDoNotDependOnTheGameReadingThem() throws IOException {
        // Saved where stone has the color of sand: read where it does not, colors stay as saved.
        int stone = Block.getId(Blocks.STONE.defaultBlockState());
        SurfaceNames.Blocks oddColors =
                new SurfaceNames.Blocks() {
                    @Override
                    public String name(int stateId) {
                        return SurfaceNames.stateName(stateId);
                    }

                    @Override
                    public int id(String name) {
                        return SurfaceNames.stateId(name);
                    }

                    @Override
                    public int mapColor(int stateId) {
                        return stateId == stone
                                ? MapColor.SAND.id
                                : SurfaceNames.CURRENT.mapColor(stateId);
                    }
                };
        byte[] colors = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(heights, (short) 70);
        Arrays.fill(blocks, SurfaceData.packBlock(stone, -1));
        Arrays.fill(colors, MapColor.SAND.getPackedId(MapColor.Brightness.NORMAL));
        MapTile tile = new MapTile(2, 2);
        tile.putChunk(0, colors, 0, heights, 0, blocks, null, 0, null, 1L, true);
        Path file = tempDir.resolve("t.2.2.umap");
        MapTile.writeFile(file, tile.snapshot(), oddColors, BIOMES);
        assertSameTile(tile, MapTile.readFile(file, 2, 2, SurfaceNames.CURRENT, BIOMES));
    }

    @Test
    void equalTilesWriteEqualBytes() throws IOException {
        MapTile tile = randomTile(6, 6, 21, 0.5);
        Path a = tempDir.resolve("a.umap");
        Path b = tempDir.resolve("b.umap");
        MapTile.writeFile(a, tile.snapshot(), SurfaceNames.CURRENT, BIOMES);
        MapTile.writeFile(
                b, MapTile.fromSnapshot(tile.snapshot()).snapshot(), SurfaceNames.CURRENT, BIOMES);
        assertArrayEquals(Files.readAllBytes(a), Files.readAllBytes(b));
    }

    @Test
    void tilesSampledInAnotherFormatLoseTheirStamps() throws IOException {
        MapTile tile = randomTile(0, 0, 77, 0.2);
        Path file = tempDir.resolve("t.0.0.umap");
        MapTile.writeFile(file, tile.snapshot(), SurfaceNames.CURRENT, BIOMES);
        byte[] raw = Files.readAllBytes(file);
        ByteBuffer.wrap(raw).putInt(8, SurfaceData.FORMAT - 1);
        CRC32 crc = new CRC32();
        crc.update(raw, 0, raw.length - 4);
        ByteBuffer.wrap(raw).putInt(raw.length - 4, (int) crc.getValue());
        Files.write(file, raw);
        MapTile loaded = MapTile.readFile(file, 0, 0, SurfaceNames.CURRENT, BIOMES);
        MapTile expected = named(tile);
        for (int i = 0; i < MapTile.CHUNKS_PER_TILE; i++) {
            if (expected.status(i) == SurfaceData.STATUS_PRESENT) {
                assertEquals(0L, loaded.stamp(i), "Checked again by hash, not stamp");
                assertEquals(expected.hash(i), loaded.hash(i));
            }
        }
    }

    @Test
    void layoutEightTilesStillReadAndMigrateExactly() throws IOException {
        for (double fill : new double[] {0.5, 0.05, 0.0}) {
            MapTile tile = randomTile(2, -3, 2000 + (long) (fill * 100), fill);
            Path file = tempDir.resolve("t.2.-3.umap");
            writeLayout8(file, tile.snapshot(), SurfaceNames.CURRENT, BIOMES);
            MapTile eight = MapTile.readFile(file, 2, -3, SurfaceNames.CURRENT, BIOMES);
            assertTrue(eight.savesToNewerLayout(), "layout 8 migrates to layout 9");
            assertSameTile(named(tile), eight);
            assertSameTile(eight, roundTrip(eight));
        }
        // A layout-8 tile with an unknown block name does not migrate, so that block is kept.
        MapTile one = randomTile(0, 0, 3001, 0.01);
        Path file = tempDir.resolve("unknown.umap");
        writeLayout8(file, one.snapshot(), SurfaceNames.CURRENT, BIOMES);
        SurfaceNames.Blocks missing =
                new SurfaceNames.Blocks() {
                    @Override
                    public String name(int stateId) {
                        return SurfaceNames.CURRENT.name(stateId);
                    }

                    @Override
                    public int id(String name) {
                        return 0;
                    }
                };
        MapTile loaded = MapTile.readFile(file, 0, 0, missing, BIOMES);
        assertFalse(loaded.savesToNewerLayout());
    }

    @Test
    void largePalettesPast255StatesAndBiomesRoundTripExactly() throws IOException {
        List<Integer> manyStates = new ArrayList<>();
        for (Block block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            for (BlockState st : block.getStateDefinition().getPossibleStates()) {
                int id = Block.getId(st);
                if (id > 0 && !SurfaceNames.CURRENT.name(id).isEmpty()) manyStates.add(id);
                if (manyStates.size() >= 300) break;
            }
            if (manyStates.size() >= 300) break;
        }
        assertTrue(manyStates.size() >= 300);
        SurfaceNames.Biomes manyBiomes =
                new SurfaceNames.Biomes() {
                    @Override
                    public int id(String name) {
                        return name.startsWith("test:b") ? Integer.parseInt(name.substring(6)) : -1;
                    }

                    @Override
                    public String name(int id) {
                        return id >= 0 && id < 300 ? "test:b" + id : null;
                    }
                };
        MapTile tile = new MapTile(5, -5);
        byte[] colors = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] columns = new int[SurfaceData.COLUMNS];
        for (int chunk = 0; chunk < 4; chunk++) {
            IntArrayList layers = new IntArrayList();
            for (int c = 0; c < SurfaceData.COLUMNS; c++) {
                int st = manyStates.get((chunk * 73 + c) % manyStates.size());
                int bi = (chunk * 71 + c) % 280;
                heights[c] = (short) (64 + (c % 5));
                blocks[c] = SurfaceData.packBlock(st, bi);
                columns[c] = SurfaceData.packColumn(2, c & 15);
                layers.add(SurfaceData.packLayer(1, manyStates.get((c + 150) % manyStates.size())));
                layers.add(SurfaceData.packLayer(3, manyStates.get((c + 260) % manyStates.size())));
                colors[c] =
                        SurfaceData.packColor(
                                SurfaceNames.CURRENT.mapColor(st),
                                heights[c],
                                SurfaceData.NO_HEIGHT);
            }
            tile.putChunk(
                    chunk,
                    colors,
                    0,
                    heights,
                    0,
                    blocks,
                    columns,
                    0,
                    layers.toIntArray(),
                    chunk + 1L,
                    true);
        }
        Path file = tempDir.resolve("t.5.-5.umap");
        MapTile.writeFile(file, tile.snapshot(), SurfaceNames.CURRENT, manyBiomes);
        MapTile loaded = MapTile.readFile(file, 5, -5, SurfaceNames.CURRENT, manyBiomes);
        assertSameTile(tile, loaded);
    }

    /** Writes a tile in layout 8 (column-wise inside GZIP), for backward-compatibility tests. */
    static void writeLayout8(
            Path path,
            MapTile.Snapshot snap,
            SurfaceNames.Blocks blocks,
            SurfaceNames.Biomes biomes)
            throws IOException {
        Layout8Writer.Streams streams =
                new Layout8Writer.Streams(snap.presentIndices().length * SurfaceData.COLUMNS);
        Layout8Writer.write(streams, snap, blocks, biomes);
        MapBytes.Sink header = new MapBytes.Sink(20);
        header.writeInt(0x554D4150);
        header.writeInt(TileColumns.LAYOUT);
        header.writeInt(SurfaceData.FORMAT);
        header.writeInt(snap.tileX());
        header.writeInt(snap.tileZ());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes, 1 << 16, true)) {
            gzip.write(header.array(), 0, header.size());
            gzip.write(streams.head.array(), 0, streams.head.size());
            gzip.flush();
            for (MapBytes.Sink stream : streams.body()) {
                if (stream.size() == 0) continue;
                gzip.write(stream.array(), 0, stream.size());
                gzip.flush();
            }
        }
        Files.write(path, bytes.toByteArray());
    }

    @Test
    void layoutSevenTilesStillReadAndSaveAgainExactly() throws IOException {
        for (double fill : new double[] {1.0, 0.1, 0.0}) {
            MapTile tile = randomTile(-1, -1, 1000 + (long) (fill * 10), fill);
            Path file = tempDir.resolve("t.-1.-1.umap");
            writeLayout7(file, tile.snapshot(), SurfaceNames.CURRENT, BIOMES);
            MapTile seven = MapTile.readFile(file, -1, -1, SurfaceNames.CURRENT, BIOMES);
            assertSameTile(named(tile), seven);
            assertSameTile(seven, roundTrip(seven));
        }
    }

    /**
     * How Pocket 1.2 to 1.3 saved tiles (layout 7): chunk by chunk, each with its colors and
     * heights, then its block and column words as small palettes, then its layers.
     */
    static void writeLayout7(
            Path path,
            MapTile.Snapshot snap,
            SurfaceNames.Blocks blocks,
            SurfaceNames.Biomes biomes)
            throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeInt(0x554D4150);
            out.writeInt(7);
            out.writeInt(SurfaceData.FORMAT);
            out.writeInt(snap.tileX());
            out.writeInt(snap.tileZ());
            Int2IntOpenHashMap fileIndex = new Int2IntOpenHashMap();
            IntArrayList paletteWords = new IntArrayList();
            for (int word : snap.blocks()) addToPalette(word, fileIndex, paletteWords);
            for (int[] chunkLayers : snap.layers()) {
                for (int layer : chunkLayers) {
                    int word = SurfaceData.packBlock(SurfaceData.layerState(layer), -1);
                    addToPalette(word, fileIndex, paletteWords);
                }
            }
            out.writeInt(paletteWords.size());
            for (int i = 0; i < paletteWords.size(); i++) {
                int word = paletteWords.getInt(i);
                out.writeUTF(blocks.name(SurfaceData.blockState(word)));
                int biome = SurfaceData.blockBiome(word);
                String biomeName = biome < 0 ? null : biomes.name(biome);
                out.writeUTF(biomeName == null ? "" : biomeName);
            }
            int[] fileWords = new int[SurfaceData.COLUMNS];
            out.writeInt(snap.presentIndices().length);
            for (int i = 0; i < snap.presentIndices().length; i++) {
                out.writeShort(snap.presentIndices()[i]);
                out.writeLong(snap.presentStamps()[i]);
                int off = i * SurfaceData.COLUMNS;
                SurfaceData.writeCompactChunk(out, snap.colors(), off, snap.heights(), off);
                for (int c = 0; c < SurfaceData.COLUMNS; c++) {
                    int word = snap.blocks()[off + c];
                    fileWords[c] = word == 0 ? 0 : fileIndex.get(word);
                }
                SurfaceData.writeBlockLayer(out, fileWords, 0);
                SurfaceData.writeBlockLayer(out, snap.columns(), off);
                int[] chunkLayers = snap.layers()[i];
                int count = SurfaceData.layerTotal(snap.columns(), off);
                SurfaceData.writeVarInt(out, count);
                for (int k = 0; k < count; k++) {
                    int layer = chunkLayers[k];
                    int word = SurfaceData.packBlock(SurfaceData.layerState(layer), -1);
                    SurfaceData.writeVarInt(out, word == 0 ? 0 : fileIndex.get(word));
                    SurfaceData.writeVarInt(out, SurfaceData.layerDepth(layer));
                }
            }
        }
        Files.write(path, bytes.toByteArray());
    }

    private static void addToPalette(int word, Int2IntOpenHashMap fileIndex, IntArrayList words) {
        if (word != 0 && !fileIndex.containsKey(word)) {
            words.add(word);
            fileIndex.put(word, words.size());
        }
    }
}
