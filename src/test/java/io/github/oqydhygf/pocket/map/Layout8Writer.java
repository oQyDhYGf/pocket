package io.github.oqydhygf.pocket.map;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Writes tiles in the column-wise layout 8 ({@link TileColumns}), which the mod itself only reads
 * now: for the tests that older files still load and migrate.
 */
final class Layout8Writer {
    private static final int CHUNKS = MapTile.CHUNKS_PER_TILE;
    private static final int SIDE = MapTile.TILE_CHUNKS;
    private static final int COLUMNS = SurfaceData.COLUMNS;
    private static final int UNKNOWN_BELOW = TileColumns.UNKNOWN_BELOW;
    private static final int NONE = TileColumns.NONE;

    private Layout8Writer() {}

    /** The streams of one tile: its head, then the rest in the order they are written. */
    static final class Streams {
        final MapBytes.Sink head = new MapBytes.Sink(4096);
        final MapBytes.Sink heights;
        final MapBytes.Sink states;
        final MapBytes.Sink biomes = new MapBytes.Sink(1024);
        final MapBytes.Sink counts;
        final MapBytes.Sink light = new MapBytes.Sink(1024);
        final MapBytes.Sink layerStates = new MapBytes.Sink(4096);
        final MapBytes.Sink layerDepths = new MapBytes.Sink(4096);
        final MapBytes.Sink colorGaps = new MapBytes.Sink(256);
        final MapBytes.Sink colorValues = new MapBytes.Sink(256);
        final MapBytes.Sink stamps = new MapBytes.Sink(1024);

        Streams(int columns) {
            heights = new MapBytes.Sink(columns / 2 + 16);
            states = new MapBytes.Sink(columns + 16);
            counts = new MapBytes.Sink(columns + 16);
        }

        /** The streams after the head, in order. */
        MapBytes.Sink[] body() {
            return new MapBytes.Sink[] {
                heights,
                states,
                biomes,
                counts,
                light,
                layerStates,
                layerDepths,
                colorGaps,
                colorValues,
                stamps
            };
        }
    }

    /** Fills {@code streams} with a tile snapshot, naming states and biomes through palettes. */
    static void write(
            Streams streams,
            MapTile.Snapshot snap,
            SurfaceNames.Blocks names,
            SurfaceNames.Biomes biomeNames) {
        int present = snap.presentIndices().length;
        int[] posOfLocal = new int[CHUNKS];
        Arrays.fill(posOfLocal, -1);
        for (int i = 0; i < present; i++) {
            int local = snap.presentIndices()[i] & 0xFFFF;
            if (local >= CHUNKS || posOfLocal[local] >= 0) {
                throw new IllegalArgumentException("Invalid or duplicate chunk index: " + local);
            }
            posOfLocal[local] = i;
        }
        int[] blocks = snap.blocks();
        int[] columns = snap.columns();
        int[][] layers = snap.layers();
        int columnCount = present * COLUMNS;

        // Palettes, most used first; index 0 is the unknown state and the unknown biome.
        Int2IntOpenHashMap stateUses = new Int2IntOpenHashMap();
        Int2IntOpenHashMap biomeUses = new Int2IntOpenHashMap();
        // Every column's layer count, and its layers in one array for the whole tile.
        int[] counts = new int[columnCount];
        int[] firstLayer = new int[columnCount];
        int totalLayers = 0;
        for (int i = 0; i < present; i++) {
            int off = i * COLUMNS;
            for (int c = 0; c < COLUMNS; c++) {
                int word = blocks[off + c];
                if (word != 0) {
                    stateUses.addTo(SurfaceData.blockState(word), 1);
                    int biome = SurfaceData.blockBiome(word);
                    if (biome >= 0) biomeUses.addTo(biome, 1);
                }
                counts[off + c] = SurfaceData.layerCount(columns[off + c]);
                firstLayer[off + c] = totalLayers;
                totalLayers += counts[off + c];
            }
        }
        int[] layerWords = new int[totalLayers];
        for (int i = 0; i < present; i++) {
            int first = firstLayer[i * COLUMNS];
            int total = SurfaceData.layerTotal(columns, i * COLUMNS);
            System.arraycopy(layers[i], 0, layerWords, first, total);
            for (int k = first; k < first + total; k++) {
                int state = SurfaceData.layerState(layerWords[k]);
                if (state != 0) stateUses.addTo(state, 1);
            }
        }
        Int2IntOpenHashMap stateIndex = new Int2IntOpenHashMap();
        int[] states = byUse(stateUses);
        int[] paletteColors = new int[states.length + 1];
        int named = 0;
        for (int state : states) {
            // A state with no name reads back as unknown, as it always has.
            if (names.name(state).isEmpty()) continue;
            stateIndex.put(state, ++named);
            paletteColors[named] = names.mapColor(state) & 0x3F;
        }
        Int2IntOpenHashMap biomeIndex = new Int2IntOpenHashMap();
        int[] biomes = byUse(biomeUses);
        int biomeCount = 0;
        for (int biome : biomes) {
            String name = biomeNames.name(biome);
            if (name != null && !name.isEmpty()) biomeIndex.put(biome, ++biomeCount);
        }

        TileColumns.Raster raster = new TileColumns.Raster(posOfLocal, present);
        short[] heights = snap.heights();
        byte[] colors = snap.colors();
        Runs biomeRuns = new Runs(streams.biomes);
        Runs lightRuns = new Runs(streams.light);
        int zeroRun = 0;
        int lastException = -1;
        int exceptions = 0;
        int at = 0;
        for (int cz = 0; cz < SIDE; cz++) {
            int from = raster.rowStart[cz];
            int to = raster.rowStart[cz + 1];
            for (int lz = 0; lz < SurfaceData.CHUNK_SIDE; lz++) {
                for (int r = from; r < to; r++) {
                    int off = raster.pos[r] * COLUMNS;
                    for (int lx = 0; lx < SurfaceData.CHUNK_SIDE; lx++, at++) {
                        int c = (lz << 4) | lx;
                        int idx = off + c;
                        int h = heights[idx];
                        int predicted = raster.predict(heights, r, c);
                        // With no neighbor to tell it from, a height is written as it is.
                        int residual = zigzag(predicted == NONE ? h : h - predicted);
                        if (residual == 0) {
                            zeroRun++;
                        } else {
                            zeroRun = flushZeros(streams.heights, zeroRun);
                            streams.heights.writeVarInt(residual);
                        }
                        int word = blocks[idx];
                        int surface = word == 0 ? 0 : stateIndex.get(SurfaceData.blockState(word));
                        streams.states.writeVarInt(surface);
                        int biome = SurfaceData.blockBiome(word);
                        biomeRuns.put(surface == 0 || biome < 0 ? 0 : biomeIndex.get(biome));
                        int column = columns[idx];
                        int count = counts[idx];
                        streams.counts.writeByte(
                                count | (SurfaceData.isUnknownBelow(column) ? UNKNOWN_BELOW : 0));
                        lightRuns.put(SurfaceData.columnLight(column));
                        int base = paletteColors[surface];
                        int previousDepth = 0;
                        for (int k = 0; k < count; k++) {
                            int layer = layerWords[firstLayer[idx] + k];
                            int state = stateIndex.get(SurfaceData.layerState(layer));
                            streams.layerStates.writeVarInt(state);
                            int depth = SurfaceData.layerDepth(layer);
                            streams.layerDepths.writeVarInt(zigzag(depth - previousDepth));
                            previousDepth = depth;
                            if (base == 0) base = paletteColors[state];
                        }
                        short northH = lz == 0 ? SurfaceData.NO_HEIGHT : heights[idx - 16];
                        byte told = SurfaceData.packColor(base, (short) h, northH);
                        if (colors[idx] != told) {
                            streams.colorGaps.writeVarInt(at - lastException - 1);
                            streams.colorValues.writeByte(colors[idx]);
                            lastException = at;
                            exceptions++;
                        }
                    }
                }
            }
        }
        flushZeros(streams.heights, zeroRun);
        biomeRuns.flush();
        lightRuns.flush();
        long previous = 0;
        for (int r = 0; r < present; r++) {
            long stamp = snap.presentStamps()[raster.pos[r]];
            streams.stamps.writeVarLong(zigzag(stamp - previous));
            previous = stamp;
        }

        MapBytes.Sink head = streams.head;
        head.writeVarInt(named);
        for (int state : states) {
            int index = stateIndex.get(state);
            if (index == 0) continue;
            writeName(head, names.name(state));
            head.writeByte(paletteColors[index]);
        }
        head.writeVarInt(biomeCount);
        for (int biome : biomes) {
            if (biomeIndex.get(biome) != 0) writeName(head, biomeNames.name(biome));
        }
        byte[] map = new byte[CHUNKS / 8];
        for (int local = 0; local < CHUNKS; local++) {
            if (posOfLocal[local] >= 0) map[local >>> 3] |= (byte) (1 << (local & 7));
        }
        head.writeBytes(map, 0, map.length);
        head.writeVarInt(exceptions);
        for (MapBytes.Sink stream : streams.body()) head.writeVarInt(stream.size());
    }

    /** Ends a run of exact height predictions: a 0, then how many there were less one. */
    private static int flushZeros(MapBytes.Sink out, int zeros) {
        if (zeros > 0) {
            out.writeVarInt(0);
            out.writeVarInt(zeros - 1);
        }
        return 0;
    }

    /** Writes values as runs: each value, then how many times in a row less one. */
    private static final class Runs {
        private final MapBytes.Sink out;
        private int value = -1;
        private int run;

        Runs(MapBytes.Sink out) {
            this.out = out;
        }

        void put(int v) {
            if (v == value) {
                run++;
                return;
            }
            flush();
            value = v;
            run = 1;
        }

        void flush() {
            if (run > 0) {
                out.writeVarInt(value);
                out.writeVarInt(run - 1);
            }
            run = 0;
            value = -1;
        }
    }

    /** Distinct keys, most used first (ties by key, so equal tiles write equal bytes). */
    private static int[] byUse(Int2IntOpenHashMap uses) {
        int[] keys = uses.keySet().toIntArray();
        long[] order = new long[keys.length];
        for (int i = 0; i < keys.length; i++) {
            // Uses descending, then key ascending; keys are non-negative.
            order[i] = (long) (Integer.MAX_VALUE - uses.get(keys[i])) << 32 | keys[i];
        }
        Arrays.sort(order);
        for (int i = 0; i < keys.length; i++) keys[i] = (int) order[i];
        return keys;
    }

    private static void writeName(MapBytes.Sink out, String name) {
        byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
        out.writeVarInt(bytes.length);
        out.writeBytes(bytes, 0, bytes.length);
    }

    private static int zigzag(int v) {
        return (v << 1) ^ (v >> 31);
    }

    private static long zigzag(long v) {
        return (v << 1) ^ (v >> 63);
    }
}
