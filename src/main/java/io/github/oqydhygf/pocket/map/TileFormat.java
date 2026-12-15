package io.github.oqydhygf.pocket.map;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import org.jspecify.annotations.Nullable;

/**
 * Layout 9 tile file codec: encodes a tile's 32×32 chunks into nine independent column streams
 * compressed with {@link TileRans} and protected by a trailing CRC-32 checksum (no outer GZIP).
 *
 * <p>Each block state carries its observed mode and fixed-property flags (constant layer count,
 * depth-1 cover, flat top such as water, fixed floor state, mode block light), so common terrain
 * states omit redundant per-column tokens. Heights are coded as the unified solid floor {@code h -
 * lastDepth} with branchless MED prediction across chunk rows, eliminating height jumps from short
 * grass, flowers, snow layers, and tree canopies. Biomes use a 4×4 quart grid on chunks that cross
 * a biome boundary. On read, chunks decode directly into {@link MapTile}'s compact arrays and
 * {@link TileBlockPalette} without allocating an intermediate {@link MapTile.Snapshot}.
 */
final class TileFormat {
    static final int LAYOUT = 9;

    private static final int CHUNKS = MapTile.CHUNKS_PER_TILE;
    private static final int COLUMNS = SurfaceData.COLUMNS;
    private static final int SIDE = MapTile.TILE_CHUNKS;
    private static final int NUM_STREAMS = 10;
    private static final int MAX_PALETTE = CHUNKS * COLUMNS * (1 + SurfaceData.MAX_LAYERS);
    private static final int MAX_NAME_BYTES = 1 << 16;
    private static final int MAX_RETAINED_STREAM = 512 << 10;
    private static final int META_INITIAL_BYTES = 64 << 10;

    // Stream indices:
    // 0: states, 1: floor, 2: waterH, 3: counts, 4: botLayerSt,
    // 5: midLayerSt, 6: lastDepth, 7: midDepth, 8: biomes, 9: light
    private static final int STR_STATES = 0;
    private static final int STR_FLOOR = 1;
    private static final int STR_WATER_H = 2;
    private static final int STR_COUNTS = 3;
    private static final int STR_BOT_ST = 4;
    private static final int STR_MID_ST = 5;
    private static final int STR_LAST_D = 6;
    private static final int STR_MID_D = 7;
    private static final int STR_BIOMES = 8;
    private static final int STR_LIGHT = 9;

    private static final int CHUNK_HAS_LAYERS = 1;
    private static final int CHUNK_CUSTOM_LIGHT = 2;
    private static final int CHUNK_UNIF_BIOME = 4;
    private static final int CHUNK_UNIF_STATE = 8;
    private static final int CHUNK_UNIF_H = 16;

    private static final int STATE_FIXED_COUNT = 1;
    private static final int STATE_FIXED_DEPTH_ONE = 2;
    private static final int STATE_FLAT_TOP = 4;
    private static final int STATE_FIXED_BOT = 8;

    /** What both directions keep per thread: one chunk's rows and the rows around it. */
    private static class Rows {
        final int[] cFloor = new int[COLUMNS + 16];
        final int[] cBot = new int[COLUMNS + 16];
        final int[] cLight = new int[COLUMNS];
        final int[] cQBiome = new int[16];
        final int[] southState = new int[MapTile.TILE_PIXELS];
        final int[] nextSouthState = new int[MapTile.TILE_PIXELS];
        final int[] southFloor = new int[MapTile.TILE_PIXELS];
        final int[] nextSouthFloor = new int[MapTile.TILE_PIXELS];
        final int[] southBot = new int[MapTile.TILE_PIXELS];
        final int[] nextSouthBot = new int[MapTile.TILE_PIXELS];
        final boolean[] prevRowPres = new boolean[SIDE];
        final boolean[] curRowPres = new boolean[SIDE];
        final int[] posOfLocal = new int[CHUNKS];
    }

    /**
     * A writing thread's buffers. Kept apart from {@link DecodeScratch}, so that a thread that only
     * reads tiles (or only writes them) holds the megabytes of one direction, not of both.
     */
    private static final class EncodeScratch extends Rows {
        final byte[][] enc = new byte[NUM_STREAMS][];
        final int[] encLen = new int[NUM_STREAMS];
        final int[] colState = new int[CHUNKS * COLUMNS];
        final int[] colBiome = new int[CHUNKS * COLUMNS];
        final Deflater metaDeflater = new Deflater(3);
        final byte[] metaTmp = new byte[16384];
        final int[] stCacheKey = new int[256];
        final int[] stCacheVal = new int[256];
        final int[] wCacheKey = new int[256];
        final int[] wCacheS = new int[256];
        final int[] wCacheB = new int[256];

        EncodeScratch() {
            for (int i = 0; i < NUM_STREAMS; i++) enc[i] = new byte[CHUNKS * COLUMNS];
        }

        byte[] ensureEnc(int stream, int extra) {
            int need = encLen[stream] + extra;
            byte[] buf = enc[stream];
            if (buf.length < need) {
                buf = Arrays.copyOf(buf, Math.max(buf.length * 2, need));
                enc[stream] = buf;
            }
            return buf;
        }

        void trimOversized() {
            for (int i = 0; i < NUM_STREAMS; i++) {
                if (enc[i].length > MAX_RETAINED_STREAM) enc[i] = new byte[CHUNKS * COLUMNS];
            }
        }
    }

    /** A reading thread's buffers (see {@link EncodeScratch}). */
    private static final class DecodeScratch extends Rows {
        final byte[][] dec = new byte[NUM_STREAMS][];
        final int[] cState = new int[COLUMNS + 16];
        final int[] cBiome = new int[COLUMNS];
        final int[] cBase = new int[COLUMNS];
        final int[] cLayers = new int[SurfaceData.MAX_CHUNK_LAYERS];
        final Inflater metaInflater = new Inflater();
        final int[] ptrs = new int[NUM_STREAMS];
        final int[] decLen = new int[NUM_STREAMS];
        final int[] regs = new int[6]; // wS, wF, wH, wBot, wD, wMid

        DecodeScratch() {
            for (int i = 0; i < NUM_STREAMS; i++) dec[i] = new byte[CHUNKS * COLUMNS];
        }

        void trimOversized() {
            for (int i = 0; i < NUM_STREAMS; i++) {
                if (dec[i].length > MAX_RETAINED_STREAM) dec[i] = new byte[CHUNKS * COLUMNS];
            }
        }
    }

    private static final ThreadLocal<EncodeScratch> ENCODE_SCRATCH =
            ThreadLocal.withInitial(EncodeScratch::new);
    private static final ThreadLocal<DecodeScratch> DECODE_SCRATCH =
            ThreadLocal.withInitial(DecodeScratch::new);

    private TileFormat() {}

    /** Encodes a full layout-9 tile file (header, compressed payload, and trailing CRC-32). */
    static MapBytes.Sink encode(
            int fileMagic,
            MapTile.Snapshot snap,
            SurfaceNames.Blocks names,
            SurfaceNames.Biomes biomeNames) {
        EncodeScratch sc = ENCODE_SCRATCH.get();
        Arrays.fill(sc.encLen, 0);
        int present = snap.presentIndices().length;
        int[] posOfLocal = sc.posOfLocal;
        Arrays.fill(posOfLocal, -1);
        for (int i = 0; i < present; i++) posOfLocal[snap.presentIndices()[i] & 0xFFFF] = i;

        int[] blocks = snap.blocks();
        int[] columns = snap.columns();
        short[] heights = snap.heights();
        byte[] colors = snap.colors();
        int[][] layers = snap.layers();
        int columnCount = present * COLUMNS;

        // Count block-word and layer-state uses (run-length folded to cut hash traffic).
        Int2IntOpenHashMap wordUses = new Int2IntOpenHashMap();
        if (columnCount > 0) {
            int runW = blocks[0];
            int runN = 1;
            for (int i = 1; i < columnCount; i++) {
                int w = blocks[i];
                if (w == runW) {
                    runN++;
                } else {
                    if (runW != 0) wordUses.addTo(runW, runN);
                    runW = w;
                    runN = 1;
                }
            }
            if (runW != 0) wordUses.addTo(runW, runN);
        }
        Int2IntOpenHashMap stateUses = new Int2IntOpenHashMap();
        Int2IntOpenHashMap biomeUses = new Int2IntOpenHashMap();
        for (var e : wordUses.int2IntEntrySet()) {
            int w = e.getIntKey();
            int n = e.getIntValue();
            stateUses.addTo(SurfaceData.blockState(w), n);
            int b = SurfaceData.blockBiome(w);
            if (b >= 0) biomeUses.addTo(b, n);
        }
        for (int i = 0; i < present; i++) {
            int[] chL = layers[i];
            if (chL.length == 0) continue;
            int runS = SurfaceData.layerState(chL[0]);
            int runN = 1;
            for (int k = 1; k < chL.length; k++) {
                int st = SurfaceData.layerState(chL[k]);
                if (st == runS) {
                    runN++;
                } else {
                    if (runS != 0) stateUses.addTo(runS, runN);
                    runS = st;
                    runN = 1;
                }
            }
            if (runS != 0) stateUses.addTo(runS, runN);
        }

        int[] stateKeys = byUse(stateUses);
        Int2IntOpenHashMap stateIndex = new Int2IntOpenHashMap();
        int[] paletteColors = new int[stateKeys.length + 1];
        String[] stateNamesArr = new String[stateKeys.length + 1];
        int named = 0;
        for (int st : stateKeys) {
            String nm = names.name(st);
            if (nm.isEmpty()) continue;
            stateIndex.put(st, ++named);
            paletteColors[named] = names.mapColor(st) & 0x3F;
            stateNamesArr[named] = nm;
        }
        int[] biomeKeys = byUse(biomeUses);
        Int2IntOpenHashMap biomeIndex = new Int2IntOpenHashMap();
        String[] biomeNamesArr = new String[biomeKeys.length + 1];
        int biomeCount = 0;
        for (int b : biomeKeys) {
            String nm = biomeNames.name(b);
            if (nm != null && !nm.isEmpty()) {
                biomeIndex.put(b, ++biomeCount);
                biomeNamesArr[biomeCount] = nm;
            }
        }

        int[] stCacheKey = sc.stCacheKey;
        int[] stCacheVal = sc.stCacheVal;
        Arrays.fill(stCacheKey, -1);
        int[] wCacheKey = sc.wCacheKey;
        int[] wCacheS = sc.wCacheS;
        int[] wCacheB = sc.wCacheB;
        Arrays.fill(wCacheKey, -1);

        // Pass 1: map block words to palette indices and gather per-state & per-chunk stats.
        int[] colState = sc.colState;
        int[] colBiome = sc.colBiome;
        int stride = named + 1;
        int[][] countHist = new int[stride][32];
        int[][] lightHist = new int[stride][16];
        int[] stateTotal = new int[stride];
        int[] flatTopMatches = new int[stride];
        int[] depthOneMatches = new int[stride];
        boolean useFlatBot = stride <= 256;
        int[] botHistFlat = useFlatBot ? new int[stride * stride] : null;
        Int2IntOpenHashMap[] botHistMap = useFlatBot ? null : new Int2IntOpenHashMap[stride];
        byte[] chunkFlags = new byte[present];
        int[] chunkUniformBiomeVal = new int[present];
        int[] chunkUniformStateVal = new int[present];
        boolean[] chunkHasNonZeroLight = new boolean[present];
        boolean hasNoHeight = false;

        int prevW = -1;
        int prevSi = 0;
        int prevBi = 0;
        int prevLst = -1;
        int prevBs = 0;
        for (int i = 0; i < present; i++) {
            int off = i * COLUMNS;
            int[] chLayers = layers[i];
            int lAt = 0;
            boolean hasL = chLayers.length > 0;
            boolean unifB = true;
            boolean unifS = true;
            boolean unifH = true;
            boolean nonZeroLight = false;
            int firstB = 0;
            int firstS = 0;
            short firstH = heights[off];
            for (int c = 0; c < COLUMNS; c++) {
                int idx = off + c;
                int w = blocks[idx];
                int si;
                int bi;
                if (w == prevW) {
                    si = prevSi;
                    bi = prevBi;
                } else if (w == 0) {
                    si = 0;
                    bi = 0;
                    prevW = 0;
                    prevSi = 0;
                    prevBi = 0;
                } else {
                    int slot = (w * 0x9E3779B9) >>> 24;
                    if (wCacheKey[slot] == w) {
                        si = wCacheS[slot];
                        bi = wCacheB[slot];
                    } else {
                        si = stateIndex.get(SurfaceData.blockState(w));
                        int b = SurfaceData.blockBiome(w);
                        bi = (si == 0 || b < 0) ? 0 : biomeIndex.get(b);
                        wCacheKey[slot] = w;
                        wCacheS[slot] = si;
                        wCacheB[slot] = bi;
                    }
                    prevW = w;
                    prevSi = si;
                    prevBi = bi;
                }
                colState[idx] = si;
                colBiome[idx] = bi;
                short h = heights[idx];
                if (h == SurfaceData.NO_HEIGHT) hasNoHeight = true;
                if (c == 0) {
                    firstS = si;
                    firstB = bi;
                } else {
                    if (si != firstS) unifS = false;
                    if (bi != firstB) unifB = false;
                    if (h != firstH) unifH = false;
                }
                int col = columns[idx];
                int cnt = SurfaceData.layerCount(col);
                int code = cnt | (SurfaceData.isUnknownBelow(col) ? 16 : 0);
                if ((code & 16) != 0) hasL = true;
                int lt = SurfaceData.columnLight(col);
                if (lt != 0) nonZeroLight = true;
                countHist[si][code]++;
                lightHist[si][lt]++;
                stateTotal[si]++;
                if (cnt > 0) {
                    int lastLw = chLayers[lAt + cnt - 1];
                    int ld = SurfaceData.layerDepth(lastLw);
                    int lst = SurfaceData.layerState(lastLw);
                    int bs;
                    if (lst == prevLst) {
                        bs = prevBs;
                    } else if (lst == 0) {
                        bs = 0;
                        prevLst = 0;
                        prevBs = 0;
                    } else {
                        int slot = (lst * 0x9E3779B9) >>> 24;
                        if (stCacheKey[slot] == lst) {
                            bs = stCacheVal[slot];
                        } else {
                            bs = stateIndex.get(lst);
                            stCacheKey[slot] = lst;
                            stCacheVal[slot] = bs;
                        }
                        prevLst = lst;
                        prevBs = bs;
                    }
                    if (ld == 1) depthOneMatches[si]++;
                    if (useFlatBot) {
                        botHistFlat[si * stride + bs]++;
                    } else {
                        if (botHistMap[si] == null) botHistMap[si] = new Int2IntOpenHashMap();
                        botHistMap[si].addTo(bs, 1);
                    }
                    lAt += cnt;
                }
                if ((c & 15) > 0 && colState[idx - 1] == si && heights[idx - 1] == h) {
                    flatTopMatches[si]++;
                }
            }
            chunkFlags[i] =
                    (byte)
                            ((hasL ? CHUNK_HAS_LAYERS : 0)
                                    | (unifB ? CHUNK_UNIF_BIOME : 0)
                                    | (unifS ? CHUNK_UNIF_STATE : 0)
                                    | (unifH ? CHUNK_UNIF_H : 0));
            chunkUniformBiomeVal[i] = firstB;
            chunkUniformStateVal[i] = firstS;
            chunkHasNonZeroLight[i] = nonZeroLight;
        }

        int[] modeCount = new int[stride];
        int[] modeLight = new int[stride];
        int[] modeBot = new int[stride];
        boolean[] fixedCount = new boolean[stride];
        boolean[] fixedDepthOne = new boolean[stride];
        boolean[] flatTop = new boolean[stride];
        boolean[] fixedBot = new boolean[stride];
        boolean[] hasBot = new boolean[stride];
        int allModeLightOr = 0;
        for (int s = 0; s <= named; s++) {
            int tot = stateTotal[s];
            if (tot == 0) continue;
            int bestC = 0;
            int bestCN = -1;
            for (int c = 0; c < 32; c++) {
                if (countHist[s][c] > bestCN) {
                    bestCN = countHist[s][c];
                    bestC = c;
                }
            }
            modeCount[s] = bestC;
            fixedCount[s] = bestCN == tot;
            int bestL = 0;
            int bestLN = -1;
            for (int l = 0; l < 16; l++) {
                if (lightHist[s][l] > bestLN) {
                    bestLN = lightHist[s][l];
                    bestL = l;
                }
            }
            modeLight[s] = bestL;
            allModeLightOr |= bestL;
            int layeredTot = tot - countHist[s][0] - countHist[s][16];
            if (layeredTot > 0) {
                fixedDepthOne[s] = depthOneMatches[s] == layeredTot;
                flatTop[s] = !fixedDepthOne[s] && (long) flatTopMatches[s] * 10 > (long) tot * 7;
                int bBest = 0;
                int bBestN = 0;
                if (useFlatBot) {
                    int base = s * stride;
                    for (int b = 0; b <= named; b++) {
                        int n = botHistFlat[base + b];
                        if (n > bBestN) {
                            bBestN = n;
                            bBest = b;
                        }
                    }
                } else if (botHistMap[s] != null) {
                    for (var e : botHistMap[s].int2IntEntrySet()) {
                        if (e.getIntValue() > bBestN) {
                            bBestN = e.getIntValue();
                            bBest = e.getIntKey();
                        }
                    }
                }
                if (bBestN > 0) {
                    hasBot[s] = true;
                    modeBot[s] = bBest;
                    fixedBot[s] = bBestN == layeredTot;
                }
            }
        }
        if (allModeLightOr == 0) {
            for (int i = 0; i < present; i++) {
                if (chunkHasNonZeroLight[i]) chunkFlags[i] |= CHUNK_CUSTOM_LIGHT;
            }
        } else {
            for (int i = 0; i < present; i++) {
                int off = i * COLUMNS;
                for (int c = 0; c < COLUMNS; c++) {
                    if (SurfaceData.columnLight(columns[off + c]) != modeLight[colState[off + c]]) {
                        chunkFlags[i] |= CHUNK_CUSTOM_LIGHT;
                        break;
                    }
                }
            }
        }

        // Pass 2: encode all chunks in row-major order into the nine scratch streams.
        MapBytes.Sink escapes = new MapBytes.Sink(256);
        MapBytes.Sink colorEx = new MapBytes.Sink(64);
        MapBytes.Sink chunkMeta = new MapBytes.Sink(present * 3 + 16);

        int exceptions = 0;
        int lastEx = -1;
        int colAt = 0;
        int wS = 0;
        int wF = 0;
        int wH = 62;
        int wBot = 0;
        int wD = 1;
        int wMid = 0;
        int[] southState = sc.southState;
        int[] nextSouthState = sc.nextSouthState;
        int[] southFloor = sc.southFloor;
        int[] nextSouthFloor = sc.nextSouthFloor;
        int[] southBot = sc.southBot;
        int[] nextSouthBot = sc.nextSouthBot;
        boolean[] prevRowPres = sc.prevRowPres;
        boolean[] curRowPres = sc.curRowPres;
        Arrays.fill(prevRowPres, false);
        int[] cFloor = sc.cFloor;
        int[] cBot = sc.cBot;
        int[] cLight = sc.cLight;
        int[] cQBiome = sc.cQBiome;

        for (int cz = 0; cz < SIDE; cz++) {
            Arrays.fill(curRowPres, false);
            for (int cx = 0; cx < SIDE; cx++) {
                int p = posOfLocal[(cz << MapTile.TILE_SHIFT) | cx];
                if (p < 0) continue;
                curRowPres[cx] = true;
                boolean northPres = prevRowPres[cx];
                int xBase = cx << 4;
                int off = p * COLUMNS;
                int fl = chunkFlags[p] & 0xFF;
                boolean hasLayers = (fl & CHUNK_HAS_LAYERS) != 0;
                boolean customLight = (fl & CHUNK_CUSTOM_LIGHT) != 0;
                boolean unifBiome = (fl & CHUNK_UNIF_BIOME) != 0;
                boolean unifState = (fl & CHUNK_UNIF_STATE) != 0;
                boolean unifH = (fl & CHUNK_UNIF_H) != 0;
                short h0 = heights[off];
                chunkMeta.writeByte(fl);
                if (unifBiome && biomeCount > 0) chunkMeta.writeVarInt(chunkUniformBiomeVal[p]);
                if (unifState) chunkMeta.writeVarInt(chunkUniformStateVal[p]);
                if (unifH) chunkMeta.writeVarInt(zigzag(h0 - wH));

                byte[] sSt = sc.ensureEnc(STR_STATES, COLUMNS);
                int nSt = sc.encLen[STR_STATES];
                byte[] sFl = sc.ensureEnc(STR_FLOOR, COLUMNS);
                int nFl = sc.encLen[STR_FLOOR];
                byte[] sWH = sc.ensureEnc(STR_WATER_H, COLUMNS);
                int nWH = sc.encLen[STR_WATER_H];
                byte[] sCt = sc.ensureEnc(STR_COUNTS, COLUMNS);
                int nCt = sc.encLen[STR_COUNTS];
                byte[] sBS = sc.ensureEnc(STR_BOT_ST, COLUMNS);
                int nBS = sc.encLen[STR_BOT_ST];
                int[] chLayers = layers[p];
                byte[] sMS = sc.ensureEnc(STR_MID_ST, chLayers.length);
                int nMS = sc.encLen[STR_MID_ST];
                byte[] sLD = sc.ensureEnc(STR_LAST_D, COLUMNS);
                int nLD = sc.encLen[STR_LAST_D];
                byte[] sMD = sc.ensureEnc(STR_MID_D, chLayers.length);
                int nMD = sc.encLen[STR_MID_D];
                byte[] sBi = sc.ensureEnc(STR_BIOMES, COLUMNS + 16);
                int nBi = sc.encLen[STR_BIOMES];
                byte[] sLt = sc.ensureEnc(STR_LIGHT, COLUMNS);
                int nLt = sc.encLen[STR_LIGHT];

                // Pass 2A: states (escape order matches read: states -> floor -> biomes -> layers).
                if (!unifState) {
                    int initN = wS;
                    for (int lx = 0; lx < 16; lx++) {
                        int s = colState[off + lx];
                        int nS = northPres ? southState[xBase + lx] : initN;
                        if (s == wS) sSt[nSt++] = 0;
                        else if (s == nS) sSt[nSt++] = 1;
                        else if (s < 253) sSt[nSt++] = (byte) (s + 2);
                        else {
                            sSt[nSt++] = (byte) 255;
                            escapes.writeVarInt(s - 253);
                        }
                        wS = s;
                    }
                    for (int c = 16; c < COLUMNS; c++) {
                        int s = colState[off + c];
                        if (s == wS) sSt[nSt++] = 0;
                        else if (s == colState[off + c - 16]) sSt[nSt++] = 1;
                        else if (s < 253) sSt[nSt++] = (byte) (s + 2);
                        else {
                            sSt[nSt++] = (byte) 255;
                            escapes.writeVarInt(s - 253);
                        }
                        wS = s;
                    }
                } else {
                    wS = chunkUniformStateVal[p];
                }
                System.arraycopy(colState, off + 240, nextSouthState, xBase, 16);

                // Pass 2B: compute cFloor[0..255] and encode floor MED residuals.
                if (!hasLayers) {
                    for (int c = 0; c < COLUMNS; c++) cFloor[c] = heights[off + c];
                } else {
                    int lAtF = 0;
                    for (int c = 0; c < COLUMNS; c++) {
                        int cnt = SurfaceData.layerCount(columns[off + c]);
                        int h = heights[off + c];
                        if (cnt == 0) {
                            cFloor[c] = h;
                        } else {
                            cFloor[c] = h - SurfaceData.layerDepth(chLayers[lAtF + cnt - 1]);
                            lAtF += cnt;
                        }
                    }
                }
                if (!(unifH && !hasLayers)) {
                    int initNF = wF;
                    int nwF = northPres ? southFloor[xBase] : initNF;
                    {
                        int f0 = cFloor[0];
                        int fz = zigzag(f0 - nwF);
                        if (fz < 254) sFl[nFl++] = (byte) fz;
                        else {
                            sFl[nFl++] = (byte) 254;
                            escapes.writeVarInt(fz - 254);
                        }
                        wF = f0;
                    }
                    for (int lx = 1; lx < 16; lx++) {
                        int nF = northPres ? southFloor[xBase + lx] : initNF;
                        int min = Math.min(wF, nF);
                        int max = Math.max(wF, nF);
                        int pred = nwF >= max ? min : (nwF <= min ? max : wF + nF - nwF);
                        int f = cFloor[lx];
                        int fz = zigzag(f - pred);
                        if (fz < 254) sFl[nFl++] = (byte) fz;
                        else {
                            sFl[nFl++] = (byte) 254;
                            escapes.writeVarInt(fz - 254);
                        }
                        nwF = nF;
                        wF = f;
                    }
                    for (int lz = 1; lz < 16; lz++) {
                        int row = lz << 4;
                        nwF = cFloor[row - 16];
                        int f0 = cFloor[row];
                        int fz0 = zigzag(f0 - nwF);
                        if (fz0 < 254) sFl[nFl++] = (byte) fz0;
                        else {
                            sFl[nFl++] = (byte) 254;
                            escapes.writeVarInt(fz0 - 254);
                        }
                        wF = f0;
                        for (int lx = 1; lx < 16; lx++) {
                            int nF = cFloor[row - 16 + lx];
                            int min = Math.min(wF, nF);
                            int max = Math.max(wF, nF);
                            int pred = nwF >= max ? min : (nwF <= min ? max : wF + nF - nwF);
                            int f = cFloor[row + lx];
                            int fz = zigzag(f - pred);
                            if (fz < 254) sFl[nFl++] = (byte) fz;
                            else {
                                sFl[nFl++] = (byte) 254;
                                escapes.writeVarInt(fz - 254);
                            }
                            nwF = nF;
                            wF = f;
                        }
                    }
                } else {
                    wF = h0;
                }
                System.arraycopy(cFloor, 240, nextSouthFloor, xBase, 16);

                // Pass 2C: biomes (4x4 quart grid on chunks crossing biome borders).
                if (biomeCount > 0 && !unifBiome) {
                    int prevQB = 0;
                    for (int qz = 0; qz < 4; qz++) {
                        int lzBase = qz << 2;
                        for (int qx = 0; qx < 4; qx++) {
                            int lxBase = qx << 2;
                            int qi = (qz << 2) | qx;
                            int firstB = colBiome[off + (lzBase << 4) + lxBase];
                            boolean u = true;
                            for (int dz = 0; dz < 4 && u; dz++) {
                                int r = off + ((lzBase + dz) << 4) + lxBase;
                                if (colBiome[r] != firstB
                                        || colBiome[r + 1] != firstB
                                        || colBiome[r + 2] != firstB
                                        || colBiome[r + 3] != firstB) {
                                    u = false;
                                }
                            }
                            cQBiome[qi] = firstB;
                            if (u) {
                                if (firstB == prevQB) sBi[nBi++] = 0;
                                else if (qz > 0 && cQBiome[qi - 4] == firstB) sBi[nBi++] = 1;
                                else if (firstB < 252) sBi[nBi++] = (byte) (firstB + 3);
                                else {
                                    sBi[nBi++] = (byte) 255;
                                    escapes.writeVarInt(firstB - 252);
                                }
                                prevQB = firstB;
                            } else {
                                sBi[nBi++] = 2;
                                int prevPx = prevQB;
                                for (int dz = 0; dz < 4; dz++) {
                                    int r = off + ((lzBase + dz) << 4) + lxBase;
                                    for (int dx = 0; dx < 4; dx++) {
                                        int b = colBiome[r + dx];
                                        if (b == prevPx) sBi[nBi++] = 0;
                                        else if (dz > 0 && b == colBiome[r - 16 + dx])
                                            sBi[nBi++] = 1;
                                        else if (b < 252) sBi[nBi++] = (byte) (b + 3);
                                        else {
                                            sBi[nBi++] = (byte) 255;
                                            escapes.writeVarInt(b - 252);
                                        }
                                        prevPx = b;
                                    }
                                }
                                prevQB = firstB;
                            }
                        }
                    }
                }

                // Pass 2D: layers, counts, bottom states, colors.
                if (!hasLayers) {
                    wBot = colState[off + 255];
                    System.arraycopy(colState, off + 240, nextSouthBot, xBase, 16);
                    for (int lx = 0; lx < 16; lx++, colAt++) {
                        int idx = off + lx;
                        int base = paletteColors[colState[idx]];
                        byte told = base == 0 ? 0 : (byte) ((base << 2) | 1);
                        if (colors[idx] != told) {
                            colorEx.writeVarInt(colAt - lastEx - 1);
                            colorEx.writeByte(colors[idx]);
                            lastEx = colAt;
                            exceptions++;
                        }
                    }
                    for (int c = 16; c < COLUMNS; c++, colAt++) {
                        int idx = off + c;
                        int base = paletteColors[colState[idx]];
                        byte told = SurfaceData.packColor(base, heights[idx], heights[idx - 16]);
                        if (colors[idx] != told) {
                            colorEx.writeVarInt(colAt - lastEx - 1);
                            colorEx.writeByte(colors[idx]);
                            lastEx = colAt;
                            exceptions++;
                        }
                    }
                } else {
                    int lAt = 0;
                    int initNBot = wBot;
                    for (int c = 0; c < COLUMNS; c++, colAt++) {
                        int idx = off + c;
                        int s = colState[idx];
                        int col = columns[idx];
                        int cnt = SurfaceData.layerCount(col);
                        int code = cnt | (SurfaceData.isUnknownBelow(col) ? 16 : 0);
                        if (!fixedCount[s]) {
                            sCt[nCt++] =
                                    (byte)
                                            (code == modeCount[s]
                                                    ? 0
                                                    : (code == 0 ? modeCount[s] : code));
                        }
                        int h = heights[idx];
                        int base = paletteColors[s];
                        if (cnt == 0) {
                            cBot[c] = wBot = s;
                        } else {
                            int lastLw = chLayers[lAt + cnt - 1];
                            int lastDepth = SurfaceData.layerDepth(lastLw);
                            int lst = SurfaceData.layerState(lastLw);
                            int botState;
                            if (lst == prevLst) {
                                botState = prevBs;
                            } else if (lst == 0) {
                                botState = 0;
                                prevLst = 0;
                                prevBs = 0;
                            } else {
                                int slot = (lst * 0x9E3779B9) >>> 24;
                                if (stCacheKey[slot] == lst) {
                                    botState = stCacheVal[slot];
                                } else {
                                    botState = stateIndex.get(lst);
                                    stCacheKey[slot] = lst;
                                    stCacheVal[slot] = botState;
                                }
                                prevLst = lst;
                                prevBs = botState;
                            }
                            if (flatTop[s]) {
                                if (!unifH) {
                                    int hz = zigzag(h - wH);
                                    if (hz < 254) sWH[nWH++] = (byte) hz;
                                    else {
                                        sWH[nWH++] = (byte) 254;
                                        escapes.writeVarInt(hz - 254);
                                    }
                                }
                                wH = h;
                            } else if (!fixedDepthOne[s]) {
                                if (!unifH) {
                                    int dz = zigzag(lastDepth - wD);
                                    if (dz < 254) sLD[nLD++] = (byte) dz;
                                    else {
                                        sLD[nLD++] = (byte) 254;
                                        escapes.writeVarInt(dz - 254);
                                    }
                                }
                                wD = lastDepth;
                            }
                            if (!fixedBot[s]) {
                                int nBot =
                                        c < 16
                                                ? (northPres ? southBot[xBase + c] : initNBot)
                                                : cBot[c - 16];
                                if (botState == wBot) sBS[nBS++] = 0;
                                else if (botState == nBot) sBS[nBS++] = 1;
                                else if (botState == modeBot[s]) sBS[nBS++] = 2;
                                else if (botState < 252) sBS[nBS++] = (byte) (botState + 3);
                                else {
                                    sBS[nBS++] = (byte) 255;
                                    escapes.writeVarInt(botState - 252);
                                }
                            }
                            cBot[c] = wBot = botState;
                            if (cnt > 1) {
                                int prevD = lastDepth;
                                for (int k = 0; k < cnt - 1 && base == 0; k++) {
                                    int ls0 = SurfaceData.layerState(chLayers[lAt + k]);
                                    base = paletteColors[ls0 == 0 ? 0 : stateIndex.get(ls0)];
                                }
                                if (base == 0) base = paletteColors[botState];
                                for (int k = cnt - 2; k >= 0; k--) {
                                    int lw = chLayers[lAt + k];
                                    int mlst = SurfaceData.layerState(lw);
                                    int ls;
                                    if (mlst == prevLst) {
                                        ls = prevBs;
                                    } else if (mlst == 0) {
                                        ls = 0;
                                        prevLst = 0;
                                        prevBs = 0;
                                    } else {
                                        int slot = (mlst * 0x9E3779B9) >>> 24;
                                        if (stCacheKey[slot] == mlst) {
                                            ls = stCacheVal[slot];
                                        } else {
                                            ls = stateIndex.get(mlst);
                                            stCacheKey[slot] = mlst;
                                            stCacheVal[slot] = ls;
                                        }
                                        prevLst = mlst;
                                        prevBs = ls;
                                    }
                                    if (ls == wMid) sMS[nMS++] = 0;
                                    else if (ls < 254) sMS[nMS++] = (byte) (ls + 1);
                                    else {
                                        sMS[nMS++] = (byte) 255;
                                        escapes.writeVarInt(ls - 254);
                                    }
                                    wMid = ls;
                                    int d = SurfaceData.layerDepth(lw);
                                    int dz = zigzag(prevD - d - 1);
                                    if (dz < 254) sMD[nMD++] = (byte) dz;
                                    else {
                                        sMD[nMD++] = (byte) 254;
                                        escapes.writeVarInt(dz - 254);
                                    }
                                    prevD = d;
                                }
                            } else if (base == 0) {
                                base = paletteColors[botState];
                            }
                            lAt += cnt;
                        }
                        short northH = c < 16 ? SurfaceData.NO_HEIGHT : heights[idx - 16];
                        byte told = SurfaceData.packColor(base, (short) h, northH);
                        if (colors[idx] != told) {
                            colorEx.writeVarInt(colAt - lastEx - 1);
                            colorEx.writeByte(colors[idx]);
                            lastEx = colAt;
                            exceptions++;
                        }
                    }
                    System.arraycopy(cBot, 240, nextSouthBot, xBase, 16);
                }

                if (customLight) {
                    for (int c = 0; c < COLUMNS; c++) {
                        cLight[c] = SurfaceData.columnLight(columns[off + c]);
                    }
                    sLt[nLt++] = (byte) zigzag(cLight[0] - modeLight[colState[off]]);
                    for (int lx = 1; lx < 16; lx++) {
                        sLt[nLt++] = (byte) zigzag(cLight[lx] - cLight[lx - 1]);
                    }
                    for (int lz = 1; lz < 16; lz++) {
                        int row = lz << 4;
                        sLt[nLt++] = (byte) zigzag(cLight[row] - cLight[row - 16]);
                        for (int lx = 1; lx < 16; lx++) {
                            int c = row + lx;
                            int w = cLight[c - 1];
                            int n = cLight[c - 16];
                            int nw = cLight[c - 17];
                            int min = Math.min(w, n);
                            int max = Math.max(w, n);
                            int pred = nw >= max ? min : (nw <= min ? max : w + n - nw);
                            sLt[nLt++] = (byte) zigzag(cLight[c] - pred);
                        }
                    }
                }
                if (unifH) wH = h0;

                sc.encLen[STR_STATES] = nSt;
                sc.encLen[STR_FLOOR] = nFl;
                sc.encLen[STR_WATER_H] = nWH;
                sc.encLen[STR_COUNTS] = nCt;
                sc.encLen[STR_BOT_ST] = nBS;
                sc.encLen[STR_MID_ST] = nMS;
                sc.encLen[STR_LAST_D] = nLD;
                sc.encLen[STR_MID_D] = nMD;
                sc.encLen[STR_BIOMES] = nBi;
                sc.encLen[STR_LIGHT] = nLt;
            }
            System.arraycopy(curRowPres, 0, prevRowPres, 0, SIDE);
            System.arraycopy(nextSouthState, 0, southState, 0, MapTile.TILE_PIXELS);
            System.arraycopy(nextSouthFloor, 0, southFloor, 0, MapTile.TILE_PIXELS);
            System.arraycopy(nextSouthBot, 0, southBot, 0, MapTile.TILE_PIXELS);
        }

        // Assemble metadata block (palettes, state tables, bitmap, stamps, chunk meta, exceptions,
        // escapes) and deflate it when smaller.
        MapBytes.Sink meta = new MapBytes.Sink(Math.max(1024, present * 12));
        meta.writeVarInt(named);
        byte[] prevBytes = new byte[0];
        for (int i = 1; i <= named; i++) {
            prevBytes = writeNamePrefixed(meta, stateNamesArr[i], prevBytes);
            meta.writeByte(paletteColors[i]);
        }
        for (int i = 0; i <= named; i++) {
            meta.writeByte(
                    (fixedCount[i] ? STATE_FIXED_COUNT : 0)
                            | (fixedDepthOne[i] ? STATE_FIXED_DEPTH_ONE : 0)
                            | (flatTop[i] ? STATE_FLAT_TOP : 0)
                            | (fixedBot[i] ? STATE_FIXED_BOT : 0)
                            | (modeLight[i] << 4));
            meta.writeByte(modeCount[i]);
            meta.writeVarInt(hasBot[i] ? modeBot[i] + 1 : 0);
        }
        meta.writeVarInt(biomeCount);
        prevBytes = new byte[0];
        for (int i = 1; i <= biomeCount; i++) {
            prevBytes = writeNamePrefixed(meta, biomeNamesArr[i], prevBytes);
        }

        byte[] map = new byte[CHUNKS / 8];
        for (int local = 0; local < CHUNKS; local++) {
            if (posOfLocal[local] >= 0) map[local >>> 3] |= (byte) (1 << (local & 7));
        }
        meta.writeBytes(map, 0, map.length);

        boolean anyStamp = false;
        for (int i = 0; i < present; i++) {
            if (snap.presentStamps()[i] != 0) {
                anyStamp = true;
                break;
            }
        }
        if (!anyStamp) {
            meta.writeByte(0);
        } else {
            meta.writeByte(1);
            long prevS = 0;
            long prevDelta = 0;
            for (int i = 0; i < present; i++) {
                long st = snap.presentStamps()[i];
                long delta = st - prevS;
                meta.writeVarLong(zigzag(delta - prevDelta));
                prevDelta = delta;
                prevS = st;
            }
        }
        meta.writeVarInt(chunkMeta.size());
        meta.writeBytes(chunkMeta.array(), 0, chunkMeta.size());
        meta.writeVarInt(exceptions);
        if (exceptions > 0) {
            meta.writeVarInt(colorEx.size());
            meta.writeBytes(colorEx.array(), 0, colorEx.size());
        }
        meta.writeVarInt(escapes.size());
        if (escapes.size() > 0) meta.writeBytes(escapes.array(), 0, escapes.size());

        // Assemble final file bytes: fixed header + compressed metadata + 10 rANS streams + CRC-32.
        MapBytes.Sink out = new MapBytes.Sink(Math.max(4096, present * 128));
        out.writeInt(fileMagic);
        out.writeInt(LAYOUT);
        out.writeInt(SurfaceData.FORMAT);
        out.writeInt(snap.tileX());
        out.writeInt(snap.tileZ());
        out.writeByte(hasNoHeight ? 1 : 0);
        writeCompressedMeta(out, meta.array(), meta.size(), sc);

        for (int k = 0; k < NUM_STREAMS; k++) TileRans.encode(sc.enc[k], sc.encLen[k], out);
        sc.trimOversized();

        CRC32 crc = new CRC32();
        crc.update(out.array(), 0, out.size());
        out.writeInt((int) crc.getValue());
        return out;
    }

    private static void writeCompressedMeta(
            MapBytes.Sink out, byte[] raw, int rawLen, EncodeScratch sc) {
        if (rawLen < 64) {
            out.writeByte(0);
            out.writeVarInt(rawLen);
            out.writeBytes(raw, 0, rawLen);
            return;
        }
        Deflater def = sc.metaDeflater;
        def.reset();
        def.setInput(raw, 0, rawLen);
        def.finish();
        MapBytes.Sink comp = new MapBytes.Sink(rawLen);
        byte[] tmp = sc.metaTmp;
        while (!def.finished()) {
            int n = def.deflate(tmp, 0, tmp.length);
            if (n > 0) comp.writeBytes(tmp, 0, n);
        }
        if (comp.size() + 4 < rawLen) {
            out.writeByte(1);
            out.writeVarInt(rawLen);
            out.writeVarInt(comp.size());
            out.writeBytes(comp.array(), 0, comp.size());
        } else {
            out.writeByte(0);
            out.writeVarInt(rawLen);
            out.writeBytes(raw, 0, rawLen);
        }
    }

    private static MapBytes readCompressedMeta(MapBytes in, byte[] rawFile, DecodeScratch sc)
            throws IOException {
        int mode = in.readUnsignedByte();
        int rawLen = in.readVarInt();
        if (rawLen < 0 || rawLen > MapBytes.MAX_FILE_BYTES) {
            throw new IOException("Invalid metadata length: " + rawLen);
        }
        if (mode == 0) {
            return in.slice(rawLen);
        }
        if (mode != 1) {
            throw new IOException("Invalid metadata mode: " + mode);
        }
        int compLen = in.readVarInt();
        if (compLen < 0 || compLen > in.remaining()) {
            throw new IOException("Invalid compressed metadata length: " + compLen);
        }
        int compStart = in.position();
        in.slice(compLen);
        // The declared size is only a claim: the buffer grows as data really arrives, so a small
        // damaged or hostile file cannot make this allocate the whole limit.
        byte[] metaBuf = new byte[Math.min(rawLen, META_INITIAL_BYTES)];
        Inflater inf = sc.metaInflater;
        inf.reset();
        inf.setInput(rawFile, compStart, compLen);
        try {
            int pos = 0;
            while (!inf.finished()) {
                if (pos == rawLen) throw new IOException("Metadata inflated past declared size");
                if (pos == metaBuf.length) {
                    metaBuf =
                            Arrays.copyOf(
                                    metaBuf, (int) Math.min(rawLen, (long) metaBuf.length * 2));
                }
                int got = inf.inflate(metaBuf, pos, metaBuf.length - pos);
                if (got == 0 && (inf.needsInput() || inf.needsDictionary())) {
                    throw new IOException("Truncated compressed metadata");
                }
                pos += got;
            }
            if (pos != rawLen || inf.getRemaining() != 0) {
                throw new IOException("Compressed metadata size mismatch");
            }
        } catch (DataFormatException e) {
            throw new IOException("Corrupt compressed metadata", e);
        }
        return new MapBytes(metaBuf, 0, rawLen);
    }

    /**
     * Decodes a layout-9 tile directly into a {@link MapTile}, verifying its header, coordinates,
     * and trailing CRC-32 checksum.
     */
    static MapTile read(
            byte[] data,
            int fileMagic,
            int expectedTx,
            int expectedTz,
            SurfaceNames.Blocks names,
            SurfaceNames.Biomes biomeNames)
            throws IOException {
        if (data.length < 25) throw new EOFException("Truncated map tile");
        CRC32 crc = new CRC32();
        crc.update(data, 0, data.length - 4);
        int expectedCrc = new MapBytes(data, data.length - 4, data.length).readInt();
        if ((int) crc.getValue() != expectedCrc) {
            throw new IOException("Map tile checksum mismatch");
        }

        MapBytes in = new MapBytes(data, 0, data.length - 4);
        int magic = in.readInt();
        int layout = in.readInt();
        if (magic != fileMagic || layout != LAYOUT) {
            throw new IOException("Unsupported map tile header");
        }
        int format = in.readInt();
        boolean resample = format != SurfaceData.FORMAT;
        int tx = in.readInt();
        int tz = in.readInt();
        if (tx != expectedTx || tz != expectedTz) {
            throw new IOException("Mismatched tile coordinates in file");
        }
        int tileFlags = in.readUnsignedByte();
        if ((tileFlags & ~1) != 0) throw new IOException("Invalid tile flags: " + tileFlags);
        boolean hasNoHeight = (tileFlags & 1) != 0;

        DecodeScratch sc = DECODE_SCRATCH.get();
        MapBytes meta = readCompressedMeta(in, data, sc);

        int named = meta.readVarInt();
        if (named < 0 || named > MAX_PALETTE || named > meta.remaining() / 3) {
            throw new IOException("Invalid block palette size: " + named);
        }
        int[] stateIds = new int[named + 1];
        int[] paletteColors = new int[named + 1];
        byte[] nameBuf = new byte[256];
        int prevLen = 0;
        for (int i = 1; i <= named; i++) {
            int shared = meta.readVarInt();
            int suffix = meta.readVarInt();
            if (shared < 0
                    || shared > prevLen
                    || suffix < 0
                    || suffix > meta.remaining()
                    || shared + suffix > MAX_NAME_BYTES) {
                throw new IOException("Invalid block name prefix/length");
            }
            int total = shared + suffix;
            if (nameBuf.length < total) {
                nameBuf = Arrays.copyOf(nameBuf, Math.max(nameBuf.length * 2, total));
            }
            meta.readFully(nameBuf, shared, suffix);
            prevLen = total;
            stateIds[i] = names.id(new String(nameBuf, 0, total, StandardCharsets.UTF_8));
            int color = meta.readUnsignedByte();
            if (color >= 64) throw new IOException("Invalid map color: " + color);
            paletteColors[i] = color;
        }

        byte[] stateFixedCode = new byte[named + 1];
        byte[] stateKind = new byte[named + 1];
        int[] modeCount = new int[named + 1];
        int[] modeLight = new int[named + 1];
        int[] modeBot = new int[named + 1];
        boolean[] fixedDepthOne = new boolean[named + 1];
        boolean[] flatTop = new boolean[named + 1];
        boolean[] fixedBot = new boolean[named + 1];
        int[] instantLayerWord = new int[named + 1];
        int[] instantColor = new int[named + 1];
        char[] modeColChar = new char[named + 1];

        for (int i = 0; i <= named; i++) {
            int flags = meta.readUnsignedByte();
            boolean fc = (flags & STATE_FIXED_COUNT) != 0;
            fixedDepthOne[i] = (flags & STATE_FIXED_DEPTH_ONE) != 0;
            flatTop[i] = (flags & STATE_FLAT_TOP) != 0;
            fixedBot[i] = (flags & STATE_FIXED_BOT) != 0;
            modeLight[i] = flags >>> 4;
            int mc = meta.readUnsignedByte();
            if ((mc & ~0x1F) != 0 || (mc & 0xF) > SurfaceData.MAX_LAYERS) {
                throw new IOException("Invalid mode count: " + mc);
            }
            modeCount[i] = mc;
            stateFixedCode[i] = fc ? (byte) mc : (byte) -1;
            int mb = meta.readVarInt();
            if (mb < 0 || mb > named + 1) {
                throw new IOException("Invalid mode floor state: " + mb);
            }
            modeBot[i] = mb > 0 ? mb - 1 : 0;
            modeColChar[i] = (char) (modeLight[i] << 4);
            if (fc && mc == 0) {
                stateKind[i] = 0;
            } else if (fc && mc == 1 && fixedDepthOne[i] && fixedBot[i]) {
                stateKind[i] = 1;
                instantLayerWord[i] = SurfaceData.packLayer(1, stateIds[modeBot[i]]);
                instantColor[i] =
                        paletteColors[i] != 0 ? paletteColors[i] : paletteColors[modeBot[i]];
            } else if (fc && mc == 1 && !flatTop[i] && !fixedDepthOne[i] && !fixedBot[i]) {
                stateKind[i] = 2;
            } else {
                stateKind[i] = 3;
            }
        }

        int biomeCount = meta.readVarInt();
        if (biomeCount < 0 || biomeCount > MAX_PALETTE || biomeCount > meta.remaining() / 2) {
            throw new IOException("Invalid biome palette size: " + biomeCount);
        }
        int[] biomeIds = new int[biomeCount + 1];
        biomeIds[0] = -1;
        prevLen = 0;
        for (int i = 1; i <= biomeCount; i++) {
            int shared = meta.readVarInt();
            int suffix = meta.readVarInt();
            if (shared < 0
                    || shared > prevLen
                    || suffix < 0
                    || suffix > meta.remaining()
                    || shared + suffix > MAX_NAME_BYTES) {
                throw new IOException("Invalid biome name prefix/length");
            }
            int total = shared + suffix;
            if (nameBuf.length < total) {
                nameBuf = Arrays.copyOf(nameBuf, Math.max(nameBuf.length * 2, total));
            }
            meta.readFully(nameBuf, shared, suffix);
            prevLen = total;
            biomeIds[i] = biomeNames.id(new String(nameBuf, 0, total, StandardCharsets.UTF_8));
        }

        byte[] map = new byte[CHUNKS / 8];
        meta.readFully(map, 0, map.length);
        int[] posOfLocal = sc.posOfLocal;
        short[] presentIndices = new short[CHUNKS];
        int present = 0;
        for (int local = 0; local < CHUNKS; local++) {
            if (((map[local >>> 3] >>> (local & 7)) & 1) != 0) {
                posOfLocal[local] = present;
                presentIndices[present++] = (short) local;
            } else {
                posOfLocal[local] = -1;
            }
        }
        presentIndices = Arrays.copyOf(presentIndices, present);

        long[] stamps = new long[present];
        int hasStamps = meta.readUnsignedByte();
        if (hasStamps != 0 && hasStamps != 1) {
            throw new IOException("Invalid stamps flag: " + hasStamps);
        }
        if (hasStamps == 1) {
            long prevS = 0;
            long prevDelta = 0;
            for (int i = 0; i < present; i++) {
                long dd = meta.readVarLong();
                prevDelta += unzigzag(dd);
                prevS += prevDelta;
                stamps[i] = resample ? 0L : prevS;
            }
        }

        MapBytes chunkMeta = meta.slice(meta.readVarInt());
        int maxCols = present * COLUMNS;
        int exceptions = meta.readVarInt();
        if (exceptions < 0 || exceptions > maxCols) {
            throw new IOException("Invalid color exception count: " + exceptions);
        }
        MapBytes colorEx = exceptions > 0 ? meta.slice(meta.readVarInt()) : null;
        int escLen = meta.readVarInt();
        if (escLen < 0) throw new IOException("Invalid escape length: " + escLen);
        MapBytes escIn = escLen > 0 ? meta.slice(escLen) : null;
        meta.requireEnd();

        int maxLayers = present * SurfaceData.MAX_CHUNK_LAYERS;
        int[] caps = {
            maxCols,
            maxCols,
            maxCols,
            maxCols,
            maxCols,
            maxLayers,
            maxCols,
            maxLayers,
            present * (COLUMNS + 16),
            maxCols
        };
        int[] decLen = sc.decLen;
        byte[][] holder = new byte[1][];
        for (int k = 0; k < NUM_STREAMS; k++) {
            holder[0] = sc.dec[k];
            decLen[k] = TileRans.decode(in, data, holder, caps[k]);
            sc.dec[k] = holder[0];
        }
        in.requireEnd();

        try {
            if (present == 0) {
                chunkMeta.requireEnd();
                if (colorEx != null) colorEx.requireEnd();
                if (escIn != null) escIn.requireEnd();
                for (int k = 0; k < NUM_STREAMS; k++) {
                    if (decLen[k] != 0) throw new IOException("Non-empty stream in empty tile");
                }
                return new MapTile(tx, tz);
            }

            byte[] colors = new byte[maxCols];
            short[] heights = new short[maxCols];
            TileBlockPalette pal = new TileBlockPalette();
            char[] refs = pal.initRefs(maxCols);
            char[] columns = new char[maxCols];
            int[][] outLayers = new int[present][];

            boolean useRefTable = (long) (biomeCount + 1) * (named + 1) <= 16384;
            char[][] refTable = useRefTable ? new char[biomeCount + 1][named + 1] : null;
            int[] stLastBiome = useRefTable ? null : new int[named + 1];
            char[] stLastRef = useRefTable ? null : new char[named + 1];
            if (stLastBiome != null) Arrays.fill(stLastBiome, -1);

            int[] ptrs = sc.ptrs;
            Arrays.fill(ptrs, 0);
            int[] regs = sc.regs;
            regs[0] = 0;
            regs[1] = 0;
            regs[2] = 62;
            regs[3] = 0;
            regs[4] = 1;
            regs[5] = 0;
            boolean[] prevRowPres = sc.prevRowPres;
            boolean[] curRowPres = sc.curRowPres;
            Arrays.fill(prevRowPres, false);
            int[] southState = sc.southState;
            int[] nextSouthState = sc.nextSouthState;
            int[] southFloor = sc.southFloor;
            int[] nextSouthFloor = sc.nextSouthFloor;
            int[] southBot = sc.southBot;
            int[] nextSouthBot = sc.nextSouthBot;
            int[] cState = sc.cState;
            int[] cFloor = sc.cFloor;
            int[] cBot = sc.cBot;
            int[] cBiome = sc.cBiome;
            int[] cBase = sc.cBase;
            int[] cQBiome = sc.cQBiome;

            for (int cz = 0; cz < SIDE; cz++) {
                Arrays.fill(curRowPres, false);
                for (int cx = 0; cx < SIDE; cx++) {
                    int p = posOfLocal[(cz << MapTile.TILE_SHIFT) | cx];
                    if (p < 0) continue;
                    curRowPres[cx] = true;
                    boolean northPres = prevRowPres[cx];
                    int xBase = cx << 4;
                    int off = p * COLUMNS;
                    int fl = chunkMeta.readUnsignedByte();
                    if ((fl & ~31) != 0) throw new IOException("Invalid chunk flags: " + fl);
                    boolean hasLayers = (fl & CHUNK_HAS_LAYERS) != 0;
                    boolean customLight = (fl & CHUNK_CUSTOM_LIGHT) != 0;
                    boolean unifBiome = (fl & CHUNK_UNIF_BIOME) != 0;
                    boolean unifState = (fl & CHUNK_UNIF_STATE) != 0;
                    boolean unifH = (fl & CHUNK_UNIF_H) != 0;
                    int unifB = (unifBiome && biomeCount > 0) ? chunkMeta.readVarInt() : 0;
                    if (unifB < 0 || unifB > biomeCount) {
                        throw new IOException("Invalid chunk biome index: " + unifB);
                    }
                    int unifS = unifState ? chunkMeta.readVarInt() : 0;
                    if (unifS < 0 || unifS > named) {
                        throw new IOException("Invalid chunk state index: " + unifS);
                    }
                    int unifHVal = 0;
                    if (unifH) {
                        unifHVal = regs[2] + unzigzag(chunkMeta.readVarInt());
                    }

                    // Instant uniform flat opaque chunk.
                    if (!hasLayers
                            && !customLight
                            && (unifBiome || biomeCount == 0)
                            && unifState
                            && unifH) {
                        Arrays.fill(heights, off, off + COLUMNS, (short) unifHVal);
                        fillUniformRef(
                                off,
                                unifS,
                                unifB,
                                useRefTable ? refTable[unifB] : null,
                                stateIds[unifS],
                                biomeIds[unifB],
                                refs,
                                pal);
                        Arrays.fill(columns, off, off + COLUMNS, modeColChar[unifS]);
                        int base = paletteColors[unifS];
                        Arrays.fill(
                                colors,
                                off,
                                off + COLUMNS,
                                base == 0 ? 0 : (byte) ((base << 2) | 1));
                        regs[0] = unifS;
                        regs[1] = unifHVal;
                        regs[2] = unifHVal;
                        regs[3] = unifS;
                        Arrays.fill(nextSouthState, xBase, xBase + 16, unifS);
                        Arrays.fill(nextSouthFloor, xBase, xBase + 16, unifHVal);
                        Arrays.fill(nextSouthBot, xBase, xBase + 16, unifS);
                        outLayers[p] = SurfaceData.NO_LAYERS;
                        continue;
                    }

                    // Pass A: states (north row pre-loaded in cState[0..15]).
                    if (unifState) {
                        Arrays.fill(cState, 16, COLUMNS + 16, unifS);
                        regs[0] = unifS;
                    } else {
                        if (northPres) System.arraycopy(southState, xBase, cState, 0, 16);
                        else Arrays.fill(cState, 0, 16, regs[0]);
                        ptrs[STR_STATES] =
                                decodeStates(
                                        sc.dec[STR_STATES],
                                        ptrs[STR_STATES],
                                        decLen[STR_STATES],
                                        regs[0],
                                        named,
                                        cState,
                                        escIn,
                                        regs);
                    }
                    System.arraycopy(cState, COLUMNS, nextSouthState, xBase, 16);

                    // Pass B: floor (north row pre-loaded in cFloor[0..15]).
                    if (unifH && !hasLayers) {
                        Arrays.fill(cFloor, 16, COLUMNS + 16, unifHVal);
                        regs[1] = unifHVal;
                    } else {
                        if (northPres) System.arraycopy(southFloor, xBase, cFloor, 0, 16);
                        else Arrays.fill(cFloor, 0, 16, regs[1]);
                        ptrs[STR_FLOOR] =
                                decodeFloor(
                                        sc.dec[STR_FLOOR],
                                        ptrs[STR_FLOOR],
                                        decLen[STR_FLOOR],
                                        regs[1],
                                        cFloor,
                                        escIn,
                                        regs);
                    }
                    System.arraycopy(cFloor, COLUMNS, nextSouthFloor, xBase, 16);

                    // Pass C: biomes & palette references.
                    if (unifBiome || biomeCount == 0) {
                        if (unifState) {
                            fillUniformRef(
                                    off,
                                    unifS,
                                    unifB,
                                    useRefTable ? refTable[unifB] : null,
                                    stateIds[unifS],
                                    biomeIds[unifB],
                                    refs,
                                    pal);
                        } else if (useRefTable) {
                            fillRefsUniformBiome(
                                    off,
                                    cState,
                                    refTable[unifB],
                                    stateIds,
                                    biomeIds[unifB],
                                    refs,
                                    pal);
                        } else {
                            fillRefsFallbackUniform(
                                    off,
                                    cState,
                                    unifB,
                                    stLastBiome,
                                    stLastRef,
                                    stateIds,
                                    biomeIds[unifB],
                                    refs,
                                    pal);
                        }
                    } else {
                        ptrs[STR_BIOMES] =
                                decodeBiomes(
                                        sc.dec[STR_BIOMES],
                                        ptrs[STR_BIOMES],
                                        decLen[STR_BIOMES],
                                        biomeCount,
                                        cQBiome,
                                        cBiome,
                                        escIn);
                        if (useRefTable) {
                            for (int c = 0; c < COLUMNS; c++) {
                                int s = cState[16 + c];
                                int bi = cBiome[c];
                                char[] bRef = refTable[bi];
                                char r = bRef[s];
                                if (r == 0) {
                                    r =
                                            internCold(
                                                    bRef,
                                                    s,
                                                    stateIds[s],
                                                    biomeIds[bi],
                                                    pal,
                                                    off + c);
                                }
                                refs[off + c] = r;
                            }
                        } else {
                            for (int c = 0; c < COLUMNS; c++) {
                                int s = cState[16 + c];
                                int bi = cBiome[c];
                                if (stLastBiome[s] != bi) {
                                    int word = SurfaceData.packBlock(stateIds[s], biomeIds[bi]);
                                    char r = pal.intern(word);
                                    if (r == TileBlockPalette.OVERFLOW) {
                                        pal.set(off + c, word);
                                        continue;
                                    }
                                    stLastBiome[s] = bi;
                                    stLastRef[s] = r;
                                }
                                refs[off + c] = stLastRef[s];
                            }
                        }
                    }

                    // Pass D + E: heights, layers, columns, colors.
                    if (!hasLayers) {
                        fillOpaqueChunk(
                                off,
                                cState,
                                cFloor,
                                paletteColors,
                                modeColChar,
                                heights,
                                columns,
                                colors,
                                hasNoHeight);
                        regs[3] = cState[COLUMNS + 15];
                        System.arraycopy(cState, COLUMNS, nextSouthBot, xBase, 16);
                        outLayers[p] = SurfaceData.NO_LAYERS;
                    } else if (unifState && unifH && !customLight && flatTop[unifS]) {
                        if (northPres) System.arraycopy(southBot, xBase, cBot, 0, 16);
                        else Arrays.fill(cBot, 0, 16, regs[3]);
                        int lc =
                                decodeFlatWaterLayers(
                                        off,
                                        unifS,
                                        unifHVal,
                                        named,
                                        cFloor,
                                        cBot,
                                        sc.cLayers,
                                        stateIds,
                                        paletteColors,
                                        stateFixedCode,
                                        modeCount,
                                        modeBot,
                                        modeColChar,
                                        fixedBot,
                                        sc.dec,
                                        ptrs,
                                        decLen,
                                        regs,
                                        escIn,
                                        heights,
                                        columns,
                                        colors);
                        outLayers[p] =
                                lc == 0 ? SurfaceData.NO_LAYERS : Arrays.copyOf(sc.cLayers, lc);
                        System.arraycopy(cBot, COLUMNS, nextSouthBot, xBase, 16);
                    } else {
                        if (northPres) System.arraycopy(southBot, xBase, cBot, 0, 16);
                        else Arrays.fill(cBot, 0, 16, regs[3]);
                        int lc =
                                decodeLayeredBody(
                                        off,
                                        unifH,
                                        unifHVal,
                                        named,
                                        cState,
                                        cFloor,
                                        cBot,
                                        cBase,
                                        sc.cLayers,
                                        stateIds,
                                        paletteColors,
                                        stateKind,
                                        stateFixedCode,
                                        modeCount,
                                        modeBot,
                                        modeColChar,
                                        fixedDepthOne,
                                        flatTop,
                                        fixedBot,
                                        instantLayerWord,
                                        instantColor,
                                        sc.dec,
                                        ptrs,
                                        decLen,
                                        regs,
                                        escIn,
                                        heights,
                                        columns);
                        outLayers[p] =
                                lc == 0 ? SurfaceData.NO_LAYERS : Arrays.copyOf(sc.cLayers, lc);
                        System.arraycopy(cBot, COLUMNS, nextSouthBot, xBase, 16);
                        fillColorsFromBase(off, cBase, heights, colors, hasNoHeight);
                    }

                    if (customLight) {
                        byte[] lightStr = sc.dec[STR_LIGHT];
                        int pLT = ptrs[STR_LIGHT];
                        if (pLT + COLUMNS > decLen[STR_LIGHT]) {
                            throw new EOFException("Truncated light stream");
                        }
                        int[] cLight = sc.cLight;
                        int z0 = lightStr[pLT++] & 0xFF;
                        if (z0 > 30) throw new IOException("Invalid light residual: " + z0);
                        int l0 = modeLight[cState[16]] + unzigzag(z0);
                        if ((l0 & ~15) != 0) throw new IOException("Light out of range: " + l0);
                        cLight[0] = l0;
                        columns[off] = (char) ((columns[off] & ~0xF0) | (l0 << 4));
                        for (int lx = 1; lx < 16; lx++) {
                            int z = lightStr[pLT++] & 0xFF;
                            if (z > 30) throw new IOException("Invalid light residual: " + z);
                            int lt = cLight[lx - 1] + unzigzag(z);
                            if ((lt & ~15) != 0) throw new IOException("Light out of range: " + lt);
                            cLight[lx] = lt;
                            columns[off + lx] = (char) ((columns[off + lx] & ~0xF0) | (lt << 4));
                        }
                        for (int lz = 1; lz < 16; lz++) {
                            int row = lz << 4;
                            int zr = lightStr[pLT++] & 0xFF;
                            if (zr > 30) throw new IOException("Invalid light residual: " + zr);
                            int lr = cLight[row - 16] + unzigzag(zr);
                            if ((lr & ~15) != 0) throw new IOException("Light out of range: " + lr);
                            cLight[row] = lr;
                            columns[off + row] = (char) ((columns[off + row] & ~0xF0) | (lr << 4));
                            for (int lx = 1; lx < 16; lx++) {
                                int c = row + lx;
                                int w = cLight[c - 1];
                                int n = cLight[c - 16];
                                int nw = cLight[c - 17];
                                int min = Math.min(w, n);
                                int max = Math.max(w, n);
                                int pred = nw >= max ? min : (nw <= min ? max : w + n - nw);
                                int z = lightStr[pLT++] & 0xFF;
                                if (z > 30) throw new IOException("Invalid light residual: " + z);
                                int lt = pred + unzigzag(z);
                                if ((lt & ~15) != 0) {
                                    throw new IOException("Light out of range: " + lt);
                                }
                                cLight[c] = lt;
                                columns[off + c] = (char) ((columns[off + c] & ~0xF0) | (lt << 4));
                            }
                        }
                        ptrs[STR_LIGHT] = pLT;
                    }
                    if (unifH) regs[2] = unifHVal;
                }
                System.arraycopy(curRowPres, 0, prevRowPres, 0, SIDE);
                System.arraycopy(nextSouthState, 0, southState, 0, MapTile.TILE_PIXELS);
                System.arraycopy(nextSouthFloor, 0, southFloor, 0, MapTile.TILE_PIXELS);
                System.arraycopy(nextSouthBot, 0, southBot, 0, MapTile.TILE_PIXELS);
            }

            if (exceptions > 0) {
                int at = -1;
                for (int e = 0; e < exceptions; e++) {
                    int gap = colorEx.readVarInt();
                    if (gap < 0 || gap >= maxCols - 1 - at) {
                        throw new IOException("Color exception out of range");
                    }
                    at += gap + 1;
                    colors[at] = colorEx.readByte();
                }
                colorEx.requireEnd();
            }
            chunkMeta.requireEnd();
            if (escIn != null) escIn.requireEnd();
            for (int k = 0; k < NUM_STREAMS; k++) {
                if (ptrs[k] != decLen[k]) {
                    throw new IOException("Unused bytes in stream " + k);
                }
            }
            return MapTile.adoptDirect(
                    tx, tz, presentIndices, stamps, colors, heights, pal, columns, outLayers);
        } finally {
            sc.trimOversized();
        }
    }

    private static int decodeStates(
            byte[] statesStr,
            int pS,
            int lenS,
            int wS,
            int named,
            int[] cState,
            @Nullable MapBytes escIn,
            int[] regs)
            throws IOException {
        if (pS + COLUMNS > lenS) throw new EOFException("Truncated states stream");
        if (escIn == null) {
            int maxTok = Math.min(named + 2, 254);
            for (int c = 16; c < COLUMNS + 16; c++) {
                int tok = statesStr[pS++] & 0xFF;
                if (tok > maxTok) throw new IOException("State token out of range: " + tok);
                int s = tok == 0 ? wS : (tok == 1 ? cState[c - 16] : tok - 2);
                cState[c] = wS = s;
            }
        } else {
            for (int c = 16; c < COLUMNS + 16; c++) {
                int tok = statesStr[pS++] & 0xFF;
                int s;
                if (tok == 255) {
                    int extra = escIn.readVarInt();
                    if (extra < 0 || extra > named - 253) {
                        throw new IOException("Escaped state index out of range");
                    }
                    s = 253 + extra;
                } else {
                    s = tok == 0 ? wS : (tok == 1 ? cState[c - 16] : tok - 2);
                    if (s > named) throw new IOException("State index out of range: " + s);
                }
                cState[c] = wS = s;
            }
        }
        regs[0] = wS;
        return pS;
    }

    private static int decodeFloor(
            byte[] floorStr,
            int pF,
            int lenF,
            int wF,
            int[] cFloor,
            @Nullable MapBytes escIn,
            int[] regs)
            throws IOException {
        if (pF + COLUMNS > lenF) throw new EOFException("Truncated floor stream");
        if (escIn == null) {
            for (int row = 16; row < COLUMNS + 16; row += 16) {
                int nwF = cFloor[row - 16];
                int fz0 = floorStr[pF++] & 0xFF;
                if (fz0 >= 254) throw new IOException("Unexpected floor escape");
                wF = nwF + unzigzag(fz0);
                cFloor[row] = wF;
                for (int lx = 1; lx < 16; lx++) {
                    int nF = cFloor[row - 16 + lx];
                    int min = Math.min(wF, nF);
                    int max = Math.max(wF, nF);
                    int pred = nwF >= max ? min : (nwF <= min ? max : wF + nF - nwF);
                    int fz = floorStr[pF++] & 0xFF;
                    if (fz >= 254) throw new IOException("Unexpected floor escape");
                    wF = pred + unzigzag(fz);
                    cFloor[row + lx] = wF;
                    nwF = nF;
                }
            }
        } else {
            for (int row = 16; row < COLUMNS + 16; row += 16) {
                int nwF = cFloor[row - 16];
                int fz0 = floorStr[pF++] & 0xFF;
                if (fz0 == 255) throw new IOException("Invalid floor token");
                if (fz0 == 254) fz0 = readEscapedResidual(escIn, 254);
                wF = nwF + unzigzag(fz0);
                cFloor[row] = wF;
                for (int lx = 1; lx < 16; lx++) {
                    int nF = cFloor[row - 16 + lx];
                    int min = Math.min(wF, nF);
                    int max = Math.max(wF, nF);
                    int pred = nwF >= max ? min : (nwF <= min ? max : wF + nF - nwF);
                    int fz = floorStr[pF++] & 0xFF;
                    if (fz == 255) throw new IOException("Invalid floor token");
                    if (fz == 254) fz = readEscapedResidual(escIn, 254);
                    wF = pred + unzigzag(fz);
                    cFloor[row + lx] = wF;
                    nwF = nF;
                }
            }
        }
        regs[1] = wF;
        return pF;
    }

    private static int decodeBiomes(
            byte[] biomesStr,
            int pB,
            int lenB,
            int biomeCount,
            int[] cQBiome,
            int[] cBiome,
            @Nullable MapBytes escIn)
            throws IOException {
        int prevQB = 0;
        for (int qz = 0; qz < 4; qz++) {
            int lzBase = qz << 2;
            for (int qx = 0; qx < 4; qx++) {
                int lxBase = qx << 2;
                int qi = (qz << 2) | qx;
                if (pB >= lenB) throw new EOFException("Truncated biomes stream");
                int tok = biomesStr[pB++] & 0xFF;
                if (tok != 2) {
                    int b;
                    if (tok == 0) {
                        b = prevQB;
                    } else if (tok == 1) {
                        if (qz == 0) throw new IOException("Invalid north quart biome reference");
                        b = cQBiome[qi - 4];
                    } else if (tok == 255) {
                        if (escIn == null) throw new IOException("Unexpected biome escape");
                        int extra = escIn.readVarInt();
                        if (extra < 0 || extra > biomeCount - 252) {
                            throw new IOException("Escaped biome index out of range");
                        }
                        b = 252 + extra;
                    } else {
                        b = tok - 3;
                        if (b > biomeCount) throw new IOException("Biome index out of range: " + b);
                    }
                    cQBiome[qi] = prevQB = b;
                    for (int dz = 0; dz < 4; dz++) {
                        int r = ((lzBase + dz) << 4) + lxBase;
                        cBiome[r] = b;
                        cBiome[r + 1] = b;
                        cBiome[r + 2] = b;
                        cBiome[r + 3] = b;
                    }
                } else {
                    if (pB + 16 > lenB) throw new EOFException("Truncated biomes sub-quart");
                    int prevPx = prevQB;
                    for (int dz = 0; dz < 4; dz++) {
                        int r = ((lzBase + dz) << 4) + lxBase;
                        for (int dx = 0; dx < 4; dx++) {
                            int pt = biomesStr[pB++] & 0xFF;
                            int b;
                            if (pt == 0) {
                                b = prevPx;
                            } else if (pt == 1) {
                                if (dz == 0) throw new IOException("Invalid north pixel biome ref");
                                b = cBiome[r - 16 + dx];
                            } else if (pt == 2) {
                                throw new IOException("Invalid sub-quart biome token");
                            } else if (pt == 255) {
                                if (escIn == null) throw new IOException("Unexpected biome escape");
                                int extra = escIn.readVarInt();
                                if (extra < 0 || extra > biomeCount - 252) {
                                    throw new IOException("Escaped biome index out of range");
                                }
                                b = 252 + extra;
                            } else {
                                b = pt - 3;
                                if (b > biomeCount) {
                                    throw new IOException("Biome index out of range: " + b);
                                }
                            }
                            cBiome[r + dx] = prevPx = b;
                        }
                    }
                    cQBiome[qi] = prevQB = cBiome[(lzBase << 4) + lxBase];
                }
            }
        }
        return pB;
    }

    private static void fillUniformRef(
            int off,
            int unifS,
            int unifB,
            char @Nullable [] bRef,
            int stateId,
            int biomeId,
            char[] refs,
            TileBlockPalette pal) {
        if (stateId == 0) {
            Arrays.fill(refs, off, off + COLUMNS, (char) 0);
            return;
        }
        char r = bRef != null ? bRef[unifS] : 0;
        if (r == 0) {
            int word = SurfaceData.packBlock(stateId, biomeId);
            r = pal.intern(word);
            if (r == TileBlockPalette.OVERFLOW) {
                for (int c = 0; c < COLUMNS; c++) pal.set(off + c, word);
                return;
            }
            if (bRef != null) bRef[unifS] = r;
        }
        Arrays.fill(refs, off, off + COLUMNS, r);
    }

    private static char internCold(
            char[] bRef, int s, int stateId, int biomeId, TileBlockPalette pal, int off) {
        if (stateId == 0) return 0;
        int word = SurfaceData.packBlock(stateId, biomeId);
        char r = pal.intern(word);
        if (r == TileBlockPalette.OVERFLOW) {
            pal.set(off, word);
            return TileBlockPalette.OVERFLOW;
        }
        bRef[s] = r;
        return r;
    }

    private static void fillRefsUniformBiome(
            int off,
            int[] cState,
            char[] bRef,
            int[] stateIds,
            int biomeId,
            char[] refs,
            TileBlockPalette pal) {
        for (int c = 0; c < COLUMNS; c++) {
            int s = cState[16 + c];
            char r = bRef[s];
            if (r == 0) r = internCold(bRef, s, stateIds[s], biomeId, pal, off + c);
            refs[off + c] = r;
        }
    }

    private static void fillRefsFallbackUniform(
            int off,
            int[] cState,
            int unifB,
            int[] stLastBiome,
            char[] stLastRef,
            int[] stateIds,
            int biomeId,
            char[] refs,
            TileBlockPalette pal) {
        for (int c = 0; c < COLUMNS; c++) {
            int s = cState[16 + c];
            if (stLastBiome[s] != unifB) {
                int word = SurfaceData.packBlock(stateIds[s], biomeId);
                char r = pal.intern(word);
                if (r == TileBlockPalette.OVERFLOW) {
                    pal.set(off + c, word);
                    continue;
                }
                stLastBiome[s] = unifB;
                stLastRef[s] = r;
            }
            refs[off + c] = stLastRef[s];
        }
    }

    private static void fillOpaqueChunk(
            int off,
            int[] cState,
            int[] cFloor,
            int[] paletteColors,
            char[] modeColChar,
            short[] heights,
            char[] columns,
            byte[] colors,
            boolean hasNoHeight) {
        for (int lx = 0; lx < 16; lx++) {
            int s = cState[16 + lx];
            int idx = off + lx;
            heights[idx] = (short) cFloor[16 + lx];
            columns[idx] = modeColChar[s];
            int b = paletteColors[s];
            colors[idx] = b == 0 ? 0 : (byte) ((b << 2) | 1);
        }
        if (!hasNoHeight) {
            for (int c = 16; c < COLUMNS; c++) {
                int s = cState[16 + c];
                int idx = off + c;
                int h = cFloor[16 + c];
                heights[idx] = (short) h;
                columns[idx] = modeColChar[s];
                int b = paletteColors[s];
                int diff = h - cFloor[c];
                colors[idx] =
                        b == 0 ? 0 : (byte) ((b << 2) | (1 + (diff >> 31) + ((-diff) >>> 31)));
            }
        } else {
            for (int c = 16; c < COLUMNS; c++) {
                int s = cState[16 + c];
                int idx = off + c;
                short h = (short) cFloor[16 + c];
                heights[idx] = h;
                columns[idx] = modeColChar[s];
                colors[idx] = SurfaceData.packColor(paletteColors[s], h, heights[idx - 16]);
            }
        }
    }

    private static int decodeFlatWaterLayers(
            int off,
            int unifS,
            int unifHVal,
            int named,
            int[] cFloor,
            int[] cBot,
            int[] cLayers,
            int[] stateIds,
            int[] paletteColors,
            byte[] stateFixedCode,
            int[] modeCount,
            int[] modeBot,
            char[] modeColChar,
            boolean[] fixedBot,
            byte[][] dec,
            int[] ptrs,
            int[] decLen,
            int[] regs,
            @Nullable MapBytes escIn,
            short[] heights,
            char[] columns,
            byte[] colors)
            throws IOException {
        Arrays.fill(heights, off, off + COLUMNS, (short) unifHVal);
        int surfBase = paletteColors[unifS];
        boolean surfColored = surfBase != 0;
        if (surfColored) Arrays.fill(colors, off, off + COLUMNS, (byte) ((surfBase << 2) | 1));
        byte[] countsStr = dec[STR_COUNTS];
        byte[] botStr = dec[STR_BOT_ST];
        byte[] midStr = dec[STR_MID_ST];
        byte[] midDStr = dec[STR_MID_D];
        int pCV = ptrs[STR_COUNTS];
        int pBS = ptrs[STR_BOT_ST];
        int pMS = ptrs[STR_MID_ST];
        int pMD = ptrs[STR_MID_D];
        int lenCV = decLen[STR_COUNTS];
        int lenBS = decLen[STR_BOT_ST];
        int lenMS = decLen[STR_MID_ST];
        int lenMD = decLen[STR_MID_D];
        int wBot = regs[3];
        int wMid = regs[5];
        int fc = stateFixedCode[unifS];
        int mc = modeCount[unifS];
        int mb = modeBot[unifS];
        char ltChar = modeColChar[unifS];
        boolean fb = fixedBot[unifS];
        int lc = 0;

        if (escIn == null && surfColored && fc < 0 && !fb) {
            if (pCV + COLUMNS > lenCV) throw new EOFException("Truncated counts stream");
            int maxBotTok = Math.min(named + 3, 254);
            int maxMidTok = Math.min(named + 1, 254);
            for (int c = 0; c < COLUMNS; c++) {
                int cSym = countsStr[pCV++] & 0xFF;
                int code = cSym == 0 ? mc : (cSym == mc ? 0 : cSym);
                if ((code & ~0x1F) != 0 || (code & 0xF) > SurfaceData.MAX_LAYERS) {
                    throw new IOException("Invalid column code: " + code);
                }
                int cnt = code & 0xF;
                if (cnt == 1) {
                    int lastDepth = unifHVal - cFloor[16 + c];
                    if (lastDepth < 1 || lastDepth > SurfaceData.MAX_DEPTH) {
                        throw new IOException("Invalid layer depth: " + lastDepth);
                    }
                    if (pBS >= lenBS) throw new EOFException("Truncated bot state stream");
                    int tok = botStr[pBS++] & 0xFF;
                    if (tok > maxBotTok) throw new IOException("Invalid bot state token: " + tok);
                    int botState =
                            tok == 0 ? wBot : (tok == 1 ? cBot[c] : (tok == 2 ? mb : tok - 3));
                    cBot[16 + c] = wBot = botState;
                    cLayers[lc++] = SurfaceData.packLayer(lastDepth, stateIds[botState]);
                } else if (cnt == 2) {
                    int lastDepth = unifHVal - cFloor[16 + c];
                    if (lastDepth < 1 || lastDepth > SurfaceData.MAX_DEPTH) {
                        throw new IOException("Invalid layer depth: " + lastDepth);
                    }
                    if (pBS >= lenBS || pMS >= lenMS || pMD >= lenMD) {
                        throw new EOFException("Truncated layer stream");
                    }
                    int tok = botStr[pBS++] & 0xFF;
                    if (tok > maxBotTok) throw new IOException("Invalid bot state token: " + tok);
                    int botState =
                            tok == 0 ? wBot : (tok == 1 ? cBot[c] : (tok == 2 ? mb : tok - 3));
                    cBot[16 + c] = wBot = botState;
                    int mt = midStr[pMS++] & 0xFF;
                    if (mt > maxMidTok) throw new IOException("Invalid mid state token: " + mt);
                    int ls = mt == 0 ? wMid : mt - 1;
                    wMid = ls;
                    int dz = midDStr[pMD++] & 0xFF;
                    if (dz >= 254) throw new IOException("Unexpected layer depth escape");
                    int d0 = lastDepth - 1 - unzigzag(dz);
                    if (d0 < 1 || d0 > SurfaceData.MAX_DEPTH) {
                        throw new IOException("Invalid layer depth: " + d0);
                    }
                    cLayers[lc] = SurfaceData.packLayer(d0, stateIds[ls]);
                    cLayers[lc + 1] = SurfaceData.packLayer(lastDepth, stateIds[botState]);
                    lc += 2;
                } else if (cnt > 2) {
                    int lastDepth = unifHVal - cFloor[16 + c];
                    if (lastDepth < 1 || lastDepth > SurfaceData.MAX_DEPTH) {
                        throw new IOException("Invalid layer depth: " + lastDepth);
                    }
                    if (pBS >= lenBS || pMS + cnt - 1 > lenMS || pMD + cnt - 1 > lenMD) {
                        throw new EOFException("Truncated layer stream");
                    }
                    int tok = botStr[pBS++] & 0xFF;
                    if (tok > maxBotTok) throw new IOException("Invalid bot state token: " + tok);
                    int botState =
                            tok == 0 ? wBot : (tok == 1 ? cBot[c] : (tok == 2 ? mb : tok - 3));
                    cBot[16 + c] = wBot = botState;
                    cLayers[lc + cnt - 1] = SurfaceData.packLayer(lastDepth, stateIds[botState]);
                    int prevD = lastDepth;
                    for (int k = cnt - 2; k >= 0; k--) {
                        int mt = midStr[pMS++] & 0xFF;
                        if (mt > maxMidTok) throw new IOException("Invalid mid state token: " + mt);
                        int ls = mt == 0 ? wMid : mt - 1;
                        wMid = ls;
                        int dz = midDStr[pMD++] & 0xFF;
                        if (dz >= 254) throw new IOException("Unexpected layer depth escape");
                        int d = prevD - 1 - unzigzag(dz);
                        if (d < 1 || d > SurfaceData.MAX_DEPTH) {
                            throw new IOException("Invalid layer depth: " + d);
                        }
                        cLayers[lc + k] = SurfaceData.packLayer(d, stateIds[ls]);
                        prevD = d;
                    }
                    lc += cnt;
                } else {
                    cBot[16 + c] = wBot = unifS;
                }
                int colWord = cnt | ltChar;
                columns[off + c] =
                        (code & 16) == 0
                                ? (char) colWord
                                : (char) SurfaceData.withUnknownBelow(colWord);
            }
            ptrs[STR_COUNTS] = pCV;
            ptrs[STR_BOT_ST] = pBS;
            ptrs[STR_MID_ST] = pMS;
            ptrs[STR_MID_D] = pMD;
            regs[3] = wBot;
            regs[5] = wMid;
            return lc;
        }

        for (int c = 0; c < COLUMNS; c++) {
            int code;
            if (fc >= 0) {
                code = fc;
            } else {
                if (pCV >= lenCV) throw new EOFException("Truncated counts stream");
                int cSym = countsStr[pCV++] & 0xFF;
                code = cSym == 0 ? mc : (cSym == mc ? 0 : cSym);
                if ((code & ~0x1F) != 0 || (code & 0xF) > SurfaceData.MAX_LAYERS) {
                    throw new IOException("Invalid column code: " + code);
                }
            }
            int cnt = code & 0xF;
            if (cnt > 0) {
                int lastDepth = unifHVal - cFloor[16 + c];
                if (lastDepth < 1 || lastDepth > SurfaceData.MAX_DEPTH) {
                    throw new IOException("Invalid layer depth: " + lastDepth);
                }
                int botState;
                if (fb) {
                    botState = mb;
                } else {
                    if (pBS >= lenBS) throw new EOFException("Truncated bot state stream");
                    int tok = botStr[pBS++] & 0xFF;
                    if (tok == 255) {
                        if (escIn == null) throw new IOException("Unexpected bot state escape");
                        int extra = escIn.readVarInt();
                        if (extra < 0 || extra > named - 252) {
                            throw new IOException("Escaped bot state out of range");
                        }
                        botState = 252 + extra;
                    } else {
                        botState =
                                tok == 0 ? wBot : (tok == 1 ? cBot[c] : (tok == 2 ? mb : tok - 3));
                        if (botState > named) {
                            throw new IOException("Bot state out of range: " + botState);
                        }
                    }
                }
                cBot[16 + c] = wBot = botState;
                cLayers[lc + cnt - 1] = SurfaceData.packLayer(lastDepth, stateIds[botState]);
                if (cnt == 1) {
                    lc++;
                    if (!surfColored) {
                        int b = paletteColors[botState];
                        colors[off + c] = b == 0 ? 0 : (byte) ((b << 2) | 1);
                    }
                } else {
                    int prevD = lastDepth;
                    int topColor = 0;
                    for (int k = cnt - 2; k >= 0; k--) {
                        if (pMS >= lenMS || pMD >= lenMD) {
                            throw new EOFException("Truncated layer stream");
                        }
                        int mt = midStr[pMS++] & 0xFF;
                        int ls;
                        if (mt == 255) {
                            if (escIn == null) throw new IOException("Unexpected mid state escape");
                            int extra = escIn.readVarInt();
                            if (extra < 0 || extra > named - 254) {
                                throw new IOException("Escaped mid state out of range");
                            }
                            ls = 254 + extra;
                        } else {
                            ls = mt == 0 ? wMid : mt - 1;
                            if (ls > named) {
                                throw new IOException("Mid state out of range: " + ls);
                            }
                        }
                        wMid = ls;
                        int dz = midDStr[pMD++] & 0xFF;
                        if (dz == 255) throw new IOException("Invalid layer depth token");
                        if (dz == 254) {
                            if (escIn == null) throw new IOException("Unexpected depth escape");
                            dz = readEscapedResidual(escIn, 254);
                        }
                        int d = prevD - 1 - unzigzag(dz);
                        if (d < 1 || d > SurfaceData.MAX_DEPTH) {
                            throw new IOException("Invalid layer depth: " + d);
                        }
                        cLayers[lc + k] = SurfaceData.packLayer(d, stateIds[ls]);
                        if (!surfColored && paletteColors[ls] != 0) topColor = paletteColors[ls];
                        prevD = d;
                    }
                    if (!surfColored) {
                        int b = topColor != 0 ? topColor : paletteColors[botState];
                        colors[off + c] = b == 0 ? 0 : (byte) ((b << 2) | 1);
                    }
                    lc += cnt;
                }
            } else {
                cBot[16 + c] = wBot = unifS;
                if (!surfColored) colors[off + c] = 0;
            }
            int colWord = cnt | ltChar;
            columns[off + c] =
                    (code & 16) == 0
                            ? (char) colWord
                            : (char) SurfaceData.withUnknownBelow(colWord);
        }
        ptrs[STR_COUNTS] = pCV;
        ptrs[STR_BOT_ST] = pBS;
        ptrs[STR_MID_ST] = pMS;
        ptrs[STR_MID_D] = pMD;
        regs[3] = wBot;
        regs[5] = wMid;
        return lc;
    }

    private static int decodeLayeredBody(
            int off,
            boolean unifH,
            int unifHVal,
            int named,
            int[] cState,
            int[] cFloor,
            int[] cBot,
            int[] cBase,
            int[] cLayers,
            int[] stateIds,
            int[] paletteColors,
            byte[] stateKind,
            byte[] stateFixedCode,
            int[] modeCount,
            int[] modeBot,
            char[] modeColChar,
            boolean[] fixedDepthOne,
            boolean[] flatTop,
            boolean[] fixedBot,
            int[] instantLayerWord,
            int[] instantColor,
            byte[][] dec,
            int[] ptrs,
            int[] decLen,
            int[] regs,
            @Nullable MapBytes escIn,
            short[] heights,
            char[] columns)
            throws IOException {
        byte[] waterHStr = dec[STR_WATER_H];
        byte[] countsStr = dec[STR_COUNTS];
        byte[] botStr = dec[STR_BOT_ST];
        byte[] midStr = dec[STR_MID_ST];
        byte[] lastDStr = dec[STR_LAST_D];
        byte[] midDStr = dec[STR_MID_D];
        int pWH = ptrs[STR_WATER_H];
        int pCV = ptrs[STR_COUNTS];
        int pBS = ptrs[STR_BOT_ST];
        int pMS = ptrs[STR_MID_ST];
        int pLD = ptrs[STR_LAST_D];
        int pMD = ptrs[STR_MID_D];
        int lenWH = decLen[STR_WATER_H];
        int lenCV = decLen[STR_COUNTS];
        int lenBS = decLen[STR_BOT_ST];
        int lenMS = decLen[STR_MID_ST];
        int lenLD = decLen[STR_LAST_D];
        int lenMD = decLen[STR_MID_D];
        int wH = regs[2];
        int wBot = regs[3];
        int wD = regs[4];
        int wMid = regs[5];
        int lc = 0;
        boolean noEsc = escIn == null;
        int maxBotTok = Math.min(named + 3, 254);

        for (int c = 0; c < COLUMNS; c++) {
            int ci = 16 + c;
            int s = cState[ci];
            int idx = off + c;
            int kind = stateKind[s];
            if (kind == 0) {
                heights[idx] = (short) cFloor[ci];
                cBase[c] = paletteColors[s];
                cBot[ci] = wBot = s;
                columns[idx] = modeColChar[s];
                continue;
            }
            if (kind == 1) {
                heights[idx] = (short) (cFloor[ci] + 1);
                cLayers[lc++] = instantLayerWord[s];
                cBase[c] = instantColor[s];
                cBot[ci] = wBot = modeBot[s];
                columns[idx] = (char) (1 | modeColChar[s]);
                continue;
            }
            if (kind == 2 && !unifH && noEsc) {
                if (pLD >= lenLD || pBS >= lenBS) throw new EOFException("Truncated layer stream");
                int dz = lastDStr[pLD++] & 0xFF;
                if (dz >= 254) throw new IOException("Unexpected layer depth escape");
                wD += unzigzag(dz);
                if (wD < 1 || wD > SurfaceData.MAX_DEPTH) {
                    throw new IOException("Invalid layer depth: " + wD);
                }
                heights[idx] = (short) (cFloor[ci] + wD);
                int tok = botStr[pBS++] & 0xFF;
                if (tok > maxBotTok) throw new IOException("Invalid bot state token: " + tok);
                int botState =
                        tok == 0 ? wBot : (tok == 1 ? cBot[c] : (tok == 2 ? modeBot[s] : tok - 3));
                cBot[ci] = wBot = botState;
                cLayers[lc++] = SurfaceData.packLayer(wD, stateIds[botState]);
                int base = paletteColors[s];
                cBase[c] = base != 0 ? base : paletteColors[botState];
                columns[idx] = (char) (1 | modeColChar[s]);
                continue;
            }
            int fc = stateFixedCode[s];
            int code;
            if (fc >= 0) {
                code = fc;
            } else {
                if (pCV >= lenCV) throw new EOFException("Truncated counts stream");
                int cSym = countsStr[pCV++] & 0xFF;
                code = cSym == 0 ? modeCount[s] : (cSym == modeCount[s] ? 0 : cSym);
                if ((code & ~0x1F) != 0 || (code & 0xF) > SurfaceData.MAX_LAYERS) {
                    throw new IOException("Invalid column code: " + code);
                }
            }
            int cnt = code & 0xF;
            if (cnt == 0) {
                heights[idx] = (short) cFloor[ci];
                cBase[c] = paletteColors[s];
                cBot[ci] = wBot = s;
                columns[idx] =
                        (code & 16) == 0
                                ? modeColChar[s]
                                : (char) SurfaceData.withUnknownBelow(modeColChar[s]);
                continue;
            }
            int floorY = cFloor[ci];
            int hh;
            int lastDepth;
            if (flatTop[s]) {
                if (unifH) {
                    hh = unifHVal;
                } else {
                    if (pWH >= lenWH) throw new EOFException("Truncated water height stream");
                    int hz = waterHStr[pWH++] & 0xFF;
                    if (hz == 255) throw new IOException("Invalid water height token");
                    if (hz == 254) {
                        if (escIn == null) throw new IOException("Unexpected water height escape");
                        hz = readEscapedResidual(escIn, 254);
                    }
                    hh = wH + unzigzag(hz);
                }
                wH = hh;
                lastDepth = hh - floorY;
            } else if (fixedDepthOne[s]) {
                lastDepth = 1;
                hh = floorY + 1;
            } else {
                if (unifH) {
                    hh = unifHVal;
                    lastDepth = hh - floorY;
                } else {
                    if (pLD >= lenLD) throw new EOFException("Truncated layer depth stream");
                    int dz = lastDStr[pLD++] & 0xFF;
                    if (dz == 255) throw new IOException("Invalid layer depth token");
                    if (dz == 254) {
                        if (escIn == null) throw new IOException("Unexpected layer depth escape");
                        dz = readEscapedResidual(escIn, 254);
                    }
                    lastDepth = wD + unzigzag(dz);
                    hh = floorY + lastDepth;
                }
                wD = lastDepth;
            }
            if (lastDepth < 1 || lastDepth > SurfaceData.MAX_DEPTH) {
                throw new IOException("Invalid layer depth: " + lastDepth);
            }
            heights[idx] = (short) hh;
            int botState;
            if (fixedBot[s]) {
                botState = modeBot[s];
            } else {
                if (pBS >= lenBS) throw new EOFException("Truncated bot state stream");
                int tok = botStr[pBS++] & 0xFF;
                if (tok == 255) {
                    if (escIn == null) throw new IOException("Unexpected bot state escape");
                    int extra = escIn.readVarInt();
                    if (extra < 0 || extra > named - 252) {
                        throw new IOException("Escaped bot state out of range");
                    }
                    botState = 252 + extra;
                } else {
                    botState =
                            tok == 0
                                    ? wBot
                                    : (tok == 1 ? cBot[c] : (tok == 2 ? modeBot[s] : tok - 3));
                    if (botState > named) {
                        throw new IOException("Bot state out of range: " + botState);
                    }
                }
            }
            cBot[ci] = wBot = botState;
            int base = paletteColors[s];
            if (cnt == 1) {
                cLayers[lc++] = SurfaceData.packLayer(lastDepth, stateIds[botState]);
                cBase[c] = base != 0 ? base : paletteColors[botState];
            } else {
                cLayers[lc + cnt - 1] = SurfaceData.packLayer(lastDepth, stateIds[botState]);
                int prevD = lastDepth;
                int topColor = 0;
                for (int k = cnt - 2; k >= 0; k--) {
                    if (pMS >= lenMS || pMD >= lenMD) {
                        throw new EOFException("Truncated layer stream");
                    }
                    int mt = midStr[pMS++] & 0xFF;
                    int ls;
                    if (mt == 255) {
                        if (escIn == null) throw new IOException("Unexpected mid state escape");
                        int extra = escIn.readVarInt();
                        if (extra < 0 || extra > named - 254) {
                            throw new IOException("Escaped mid state out of range");
                        }
                        ls = 254 + extra;
                    } else {
                        ls = mt == 0 ? wMid : mt - 1;
                        if (ls > named) {
                            throw new IOException("Mid state out of range: " + ls);
                        }
                    }
                    wMid = ls;
                    int dz = midDStr[pMD++] & 0xFF;
                    if (dz == 255) throw new IOException("Invalid layer depth token");
                    if (dz == 254) {
                        if (escIn == null) throw new IOException("Unexpected layer depth escape");
                        dz = readEscapedResidual(escIn, 254);
                    }
                    int d = prevD - 1 - unzigzag(dz);
                    if (d < 1 || d > SurfaceData.MAX_DEPTH) {
                        throw new IOException("Invalid layer depth: " + d);
                    }
                    cLayers[lc + k] = SurfaceData.packLayer(d, stateIds[ls]);
                    if (paletteColors[ls] != 0) topColor = paletteColors[ls];
                    prevD = d;
                }
                cBase[c] = base != 0 ? base : (topColor != 0 ? topColor : paletteColors[botState]);
                lc += cnt;
            }
            int colWord = cnt | modeColChar[s];
            columns[idx] =
                    (code & 16) == 0
                            ? (char) colWord
                            : (char) SurfaceData.withUnknownBelow(colWord);
        }
        ptrs[STR_WATER_H] = pWH;
        ptrs[STR_COUNTS] = pCV;
        ptrs[STR_BOT_ST] = pBS;
        ptrs[STR_MID_ST] = pMS;
        ptrs[STR_LAST_D] = pLD;
        ptrs[STR_MID_D] = pMD;
        regs[2] = wH;
        regs[3] = wBot;
        regs[4] = wD;
        regs[5] = wMid;
        return lc;
    }

    private static void fillColorsFromBase(
            int off, int[] cBase, short[] heights, byte[] colors, boolean hasNoHeight) {
        for (int lx = 0; lx < 16; lx++) {
            int b = cBase[lx];
            colors[off + lx] = b == 0 ? 0 : (byte) ((b << 2) | 1);
        }
        if (!hasNoHeight) {
            for (int c = 16; c < COLUMNS; c++) {
                int b = cBase[c];
                int idx = off + c;
                int diff = heights[idx] - heights[idx - 16];
                colors[idx] =
                        b == 0 ? 0 : (byte) ((b << 2) | (1 + (diff >> 31) + ((-diff) >>> 31)));
            }
        } else {
            for (int c = 16; c < COLUMNS; c++) {
                int idx = off + c;
                colors[idx] = SurfaceData.packColor(cBase[c], heights[idx], heights[idx - 16]);
            }
        }
    }

    private static int readEscapedResidual(MapBytes escIn, int base) throws IOException {
        int extra = escIn.readVarInt();
        if (extra < 0 || extra > Integer.MAX_VALUE - base) {
            throw new IOException("Escaped residual overflow");
        }
        return base + extra;
    }

    private static byte[] writeNamePrefixed(MapBytes.Sink out, String name, byte[] prev) {
        byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
        int shared = 0;
        int lim = Math.min(bytes.length, prev.length);
        while (shared < lim && bytes[shared] == prev[shared]) shared++;
        out.writeVarInt(shared);
        out.writeVarInt(bytes.length - shared);
        out.writeBytes(bytes, shared, bytes.length - shared);
        return bytes;
    }

    /** Distinct keys, most used first (ties by key, so equal tiles write equal bytes). */
    private static int[] byUse(Int2IntOpenHashMap uses) {
        int[] keys = uses.keySet().toIntArray();
        long[] order = new long[keys.length];
        for (int i = 0; i < keys.length; i++) {
            order[i] =
                    (long) (Integer.MAX_VALUE - uses.get(keys[i])) << 32 | (keys[i] & 0xFFFFFFFFL);
        }
        Arrays.sort(order);
        for (int i = 0; i < keys.length; i++) keys[i] = (int) order[i];
        return keys;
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
}
