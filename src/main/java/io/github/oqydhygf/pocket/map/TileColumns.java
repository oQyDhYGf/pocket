package io.github.oqydhygf.pocket.map;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * The column-wise layout of tile files (layout 8): a tile's columns laid out as one 512×512 image,
 * each of their fields in a stream of its own.
 *
 * <p>Every field is written for all of a tile's columns in turn, row by row of blocks across the
 * whole tile (present chunks only, west to east), rather than chunk by chunk with every field side
 * by side. Rows of the same field then follow each other within the compressor's window, so it
 * finds what repeats from one row (and one chunk) to the next, and each field's bytes stay out of
 * the others' codes: the writer ends a compressed block after each stream, so each gets codes of
 * its own.
 *
 * <p>The streams, each of byte-aligned varints: heights, as the step from the column to the west
 * (or north, on the west edge of what was explored), runs of level ground as one token; surface
 * block states and biomes, as indices into two palettes of names (most used first, so common ones
 * take one byte), biomes in runs; each column's layer count and block light, light in runs; each
 * layer's block state, and its depth below the layer above; the colors told otherwise (see below);
 * the chunks' stamps. A head before them holds the palettes, which chunks are present and each
 * stream's length, so the reader decodes them all in one pass over the columns. (Predicting from
 * more neighbors saved under 2% for a fifth more reading time.)
 *
 * <p>Colors are not stored: each is told again from what the column holds, the way it was sampled
 * (its surface block's map color, or under a clear surface the first colored layer's, shaded
 * against the column north of it). The writer keeps each state's map color in its palette entry, so
 * this never depends on the game reading the file, and stores the few colors told otherwise
 * (unknown blocks, more clear layers than are kept) as exceptions. Reading gives back exactly what
 * was written, so chunks hash as they did.
 */
final class TileColumns {
    static final int LAYOUT = 8;

    private static final int CHUNKS = MapTile.CHUNKS_PER_TILE;
    private static final int SIDE = MapTile.TILE_CHUNKS;
    private static final int COLUMNS = SurfaceData.COLUMNS;
    // Most palette entries a tile can use: every column's surface and layers different.
    private static final int MAX_PALETTE = CHUNKS * COLUMNS * (1 + SurfaceData.MAX_LAYERS);
    private static final int COUNT_MASK = 0x0F;
    private static final int UNKNOWN_BELOW = 0x10;
    // No neighbor to predict a height from.
    private static final int NONE = Integer.MIN_VALUE;

    // Per thread: the layers of a tile being read, in the order they are read.
    private static final int MAX_RETAINED_LAYERS = 1 << 20;
    private static final ThreadLocal<int[][]> LAYER_SCRATCH =
            ThreadLocal.withInitial(() -> new int[][] {new int[1 << 16]});

    private TileColumns() {}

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

    /**
     * A tile's present chunks in raster order: per row of chunks, those present from west to east,
     * with the snapshot position of each chunk and of its neighbors to the north and west ({@code
     * -1} where absent).
     */
    private static final class Raster {
        final int[] rowStart = new int[SIDE + 1];
        final int[] pos;
        final int[] north;
        final int[] west;

        Raster(int[] posOfLocal, int present) {
            pos = new int[present];
            north = new int[present];
            west = new int[present];
            int n = 0;
            for (int cz = 0; cz < SIDE; cz++) {
                rowStart[cz] = n;
                for (int cx = 0; cx < SIDE; cx++) {
                    int local = (cz << MapTile.TILE_SHIFT) | cx;
                    if (posOfLocal[local] < 0) continue;
                    pos[n] = posOfLocal[local];
                    north[n] = cz > 0 ? posOfLocal[local - SIDE] : -1;
                    west[n] = cx > 0 ? posOfLocal[local - 1] : -1;
                    n++;
                }
            }
            rowStart[SIDE] = n;
        }

        /** The column west of column {@code c} of raster chunk {@code r}, or -1. */
        int westOf(int r, int c) {
            if ((c & 15) != 0) return pos[r] * COLUMNS + c - 1;
            return west[r] < 0 ? -1 : west[r] * COLUMNS + c + 15;
        }

        /** The column north of column {@code c} of raster chunk {@code r}, or -1. */
        int northOf(int r, int c) {
            if (c >= 16) return pos[r] * COLUMNS + c - 16;
            return north[r] < 0 ? -1 : north[r] * COLUMNS + c + 240;
        }

        /**
         * The height a column is predicted to have: its west neighbor's, else (on the west edge of
         * what was explored) its north neighbor's, else {@link #NONE}.
         */
        int predict(short[] heights, int r, int c) {
            int w = westOf(r, c);
            if (w >= 0) return heights[w];
            int n = northOf(r, c);
            return n >= 0 ? heights[n] : NONE;
        }
    }

    /** How many layers the 16 columns of a chunk's row from {@code off} have. */
    private static int rowLayerCount(int[] columns, int off) {
        int n = 0;
        for (int i = off; i < off + SurfaceData.CHUNK_SIDE; i++) {
            n += SurfaceData.layerCount(columns[i]);
        }
        return n;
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

        Raster raster = new Raster(posOfLocal, present);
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

    /** Reads values written by {@link Runs}, checking no run reaches past the last column. */
    private static final class RunReader {
        private final MapBytes in;
        private final int max;
        private int value;
        private int left;
        private int remaining;

        RunReader(MapBytes in, int max, int columns) {
            this.in = in;
            this.max = max;
            this.remaining = columns;
        }

        int next() throws IOException {
            if (left == 0) {
                value = in.readVarInt();
                if (value < 0 || value > max) throw new IOException("Invalid run value: " + value);
                int run = in.readVarInt();
                if (run < 0 || run >= remaining) throw new IOException("Invalid run length");
                left = run + 1;
            }
            left--;
            remaining--;
            return value;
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

    private static String readName(MapBytes in) throws IOException {
        int length = in.readVarInt();
        if (length < 0 || length > in.remaining()) throw new IOException("Invalid name length");
        byte[] bytes = new byte[length];
        in.readFully(bytes, 0, length);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static int zigzag(int v) {
        return (v << 1) ^ (v >> 31);
    }

    private static int unzigzag(int v) {
        return (v >>> 1) ^ -(v & 1);
    }

    private static long zigzag(long v) {
        return (v << 1) ^ (v >> 63);
    }

    private static long unzigzag(long v) {
        return (v >>> 1) ^ -(v & 1);
    }

    /**
     * A decoded layout-8 snapshot and whether every block and biome name it referenced was known.
     */
    record Decoded(MapTile.Snapshot snapshot, boolean allKnown) {}

    /**
     * Reads the rest of a layout-8 tile after its header and coordinates: present chunks become
     * snapshot positions in ascending local index order.
     */
    static Decoded read(
            MapBytes in,
            int tx,
            int tz,
            SurfaceNames.Blocks names,
            SurfaceNames.Biomes biomeNames,
            boolean resample)
            throws IOException {
        int stateCount = in.readVarInt();
        if (stateCount < 0 || stateCount > MAX_PALETTE || stateCount > in.remaining() / 2) {
            throw new IOException("Invalid block palette size: " + stateCount);
        }
        int[] stateIds = new int[stateCount + 1];
        int[] paletteColors = new int[stateCount + 1];
        boolean allKnown = true;
        for (int i = 1; i <= stateCount; i++) {
            String stateName = readName(in);
            int state = names.id(stateName);
            if (state == 0 && !stateName.isEmpty()) allKnown = false;
            stateIds[i] = state;
            int color = in.readUnsignedByte();
            if (color >= 64) throw new IOException("Invalid map color: " + color);
            paletteColors[i] = color;
        }
        int biomeCount = in.readVarInt();
        if (biomeCount < 0 || biomeCount > MAX_PALETTE || biomeCount > in.remaining()) {
            throw new IOException("Invalid biome palette size: " + biomeCount);
        }
        int[] biomeIds = new int[biomeCount + 1];
        biomeIds[0] = -1;
        for (int i = 1; i <= biomeCount; i++) {
            String biomeName = readName(in);
            int biome = biomeNames.id(biomeName);
            if (biome < 0 && !biomeName.isEmpty()) allKnown = false;
            biomeIds[i] = biome;
        }
        byte[] map = new byte[CHUNKS / 8];
        in.readFully(map, 0, map.length);
        int[] posOfLocal = new int[CHUNKS];
        int present = 0;
        for (int local = 0; local < CHUNKS; local++) {
            posOfLocal[local] = (map[local >>> 3] >>> (local & 7) & 1) != 0 ? present++ : -1;
        }
        int columnCount = present * COLUMNS;
        int exceptions = in.readVarInt();
        if (exceptions < 0 || exceptions > columnCount) {
            throw new IOException("Invalid color exception count: " + exceptions);
        }
        // The head gives each stream's length: each gets a cursor, so all are read in one pass.
        int[] lengths = new int[10];
        for (int i = 0; i < lengths.length; i++) lengths[i] = in.readVarInt();
        MapBytes heightIn = in.slice(lengths[0]);
        MapBytes stateIn = in.slice(lengths[1]);
        MapBytes biomeIn = in.slice(lengths[2]);
        MapBytes countIn = in.slice(lengths[3]);
        MapBytes lightIn = in.slice(lengths[4]);
        MapBytes layerStateIn = in.slice(lengths[5]);
        MapBytes layerDepthIn = in.slice(lengths[6]);
        MapBytes gapIn = in.slice(lengths[7]);
        MapBytes valueIn = in.slice(lengths[8]);
        MapBytes stampIn = in.slice(lengths[9]);

        short[] presentIndices = new short[present];
        for (int local = 0; local < CHUNKS; local++) {
            if (posOfLocal[local] >= 0) presentIndices[posOfLocal[local]] = (short) local;
        }
        short[] heights = new short[columnCount];
        int[] blocks = new int[columnCount];
        int[] columns = new int[columnCount];
        byte[] colors = new byte[columnCount];
        // Where each chunk's row of columns' layers start among those read: a chunk's rows are read
        // in turn, each row's columns in order, so its layers are read in column order, row by row.
        int[] rowLayers = new int[present * SurfaceData.CHUNK_SIDE];
        int[][] scratch = LAYER_SCRATCH.get();
        int[] layerWords = scratch[0];
        int layerAt = 0;
        int[] chunkLayers = new int[present];
        Raster raster = new Raster(posOfLocal, present);
        RunReader biomeRuns = new RunReader(biomeIn, biomeCount, columnCount);
        RunReader lightRuns = new RunReader(lightIn, SurfaceData.MAX_LIGHT, columnCount);
        int zerosLeft = 0;
        int read = 0;
        int lastSurface = -1;
        int lastBiome = -1;
        int lastWord = 0;
        for (int cz = 0; cz < SIDE; cz++) {
            int from = raster.rowStart[cz];
            int to = raster.rowStart[cz + 1];
            for (int lz = 0; lz < SurfaceData.CHUNK_SIDE; lz++) {
                for (int r = from; r < to; r++) {
                    int p = raster.pos[r];
                    int rowOff = p * COLUMNS + (lz << 4);
                    rowLayers[p * SurfaceData.CHUNK_SIDE + lz] = layerAt;
                    for (int lx = 0; lx < SurfaceData.CHUNK_SIDE; lx++) {
                        int idx = rowOff + lx;
                        read++;
                        int residual = 0;
                        if (zerosLeft > 0) {
                            zerosLeft--;
                        } else {
                            int token = heightIn.readVarInt();
                            if (token == 0) {
                                int run = heightIn.readVarInt();
                                if (run < 0 || run > columnCount - read) {
                                    throw new IOException("Invalid height run");
                                }
                                zerosLeft = run;
                            } else {
                                residual = unzigzag(token);
                            }
                        }
                        int h;
                        if (lx > 0) {
                            h = heights[idx - 1] + residual;
                        } else {
                            int predicted = raster.predict(heights, r, (lz << 4) | lx);
                            h = predicted == NONE ? residual : predicted + residual;
                        }
                        if (h < Short.MIN_VALUE || h > Short.MAX_VALUE) {
                            throw new IOException("Invalid height: " + h);
                        }
                        heights[idx] = (short) h;

                        int surface = stateIn.readVarInt();
                        int biome = biomeRuns.next();
                        if (surface != lastSurface || biome != lastBiome) {
                            if (surface < 0 || surface > stateCount) {
                                throw new IOException("Invalid block palette index: " + surface);
                            }
                            lastSurface = surface;
                            lastBiome = biome;
                            lastWord = SurfaceData.packBlock(stateIds[surface], biomeIds[biome]);
                        }
                        blocks[idx] = lastWord;
                        int b = countIn.readUnsignedByte();
                        int count = b & COUNT_MASK;
                        if ((b & ~(COUNT_MASK | UNKNOWN_BELOW)) != 0
                                || count > SurfaceData.MAX_LAYERS) {
                            throw new IOException("Invalid layer count: " + b);
                        }
                        // The same bits as SurfaceData.packColumn, both parts checked already.
                        int column = count | lightRuns.next() << 4;
                        columns[idx] =
                                (b & UNKNOWN_BELOW) != 0
                                        ? SurfaceData.withUnknownBelow(column)
                                        : column;

                        int base = paletteColors[surface];
                        if (count > 0) {
                            chunkLayers[p] += count;
                            if (layerWords.length - layerAt < SurfaceData.MAX_LAYERS) {
                                layerWords = Arrays.copyOf(layerWords, layerWords.length * 2);
                                if (layerWords.length <= MAX_RETAINED_LAYERS) {
                                    scratch[0] = layerWords;
                                }
                            }
                            int depth = 0;
                            for (int k = 0; k < count; k++) {
                                int index = layerStateIn.readVarInt();
                                if (index < 0 || index > stateCount) {
                                    throw new IOException("Invalid block palette index: " + index);
                                }
                                depth += unzigzag(layerDepthIn.readVarInt());
                                if (depth < 1 || depth > SurfaceData.MAX_DEPTH) {
                                    throw new IOException("Invalid layer depth: " + depth);
                                }
                                layerWords[layerAt++] =
                                        SurfaceData.packLayer(depth, stateIds[index]);
                                if (base == 0) base = paletteColors[index];
                            }
                        }
                        short northH = lz == 0 ? SurfaceData.NO_HEIGHT : heights[idx - 16];
                        colors[idx] = SurfaceData.packColor(base, (short) h, northH);
                    }
                }
            }
        }
        if (zerosLeft != 0) throw new IOException("Invalid height run");
        // Each chunk's layers in column order: its rows' layers, row by row.
        int[][] layers = new int[present][];
        for (int p = 0; p < present; p++) {
            if (chunkLayers[p] == 0) {
                layers[p] = SurfaceData.NO_LAYERS;
                continue;
            }
            int[] chunk = new int[chunkLayers[p]];
            int at = 0;
            for (int lz = 0; lz < SurfaceData.CHUNK_SIDE; lz++) {
                int row = p * SurfaceData.CHUNK_SIDE + lz;
                int first = rowLayers[row];
                int n = rowLayerCount(columns, p * COLUMNS + (lz << 4));
                System.arraycopy(layerWords, first, chunk, at, n);
                at += n;
            }
            layers[p] = chunk;
        }
        // The colors told otherwise, by their place in raster order.
        if (exceptions > 0) {
            int[] order = new int[columnCount];
            int a = 0;
            for (int cz = 0; cz < SIDE; cz++) {
                for (int lz = 0; lz < SurfaceData.CHUNK_SIDE; lz++) {
                    for (int r = raster.rowStart[cz]; r < raster.rowStart[cz + 1]; r++) {
                        int rowOff = raster.pos[r] * COLUMNS + (lz << 4);
                        for (int lx = 0; lx < SurfaceData.CHUNK_SIDE; lx++)
                            order[a++] = rowOff + lx;
                    }
                }
            }
            int at = -1;
            for (int e = 0; e < exceptions; e++) {
                int gap = gapIn.readVarInt();
                if (gap < 0 || gap >= columnCount - at - 1) {
                    throw new IOException("Invalid color exception");
                }
                at += gap + 1;
                colors[order[at]] = valueIn.readByte();
            }
        }
        long[] stamps = new long[present];
        long previous = 0;
        for (int r = 0; r < present; r++) {
            previous += unzigzag(stampIn.readVarLong());
            stamps[raster.pos[r]] = resample ? 0L : previous;
        }
        for (MapBytes stream :
                new MapBytes[] {
                    heightIn,
                    stateIn,
                    biomeIn,
                    countIn,
                    lightIn,
                    layerStateIn,
                    layerDepthIn,
                    gapIn,
                    valueIn,
                    stampIn
                }) {
            stream.requireEnd();
        }
        return new Decoded(
                new MapTile.Snapshot(
                        tx, tz, presentIndices, stamps, colors, heights, blocks, columns, layers),
                allKnown);
    }
}
