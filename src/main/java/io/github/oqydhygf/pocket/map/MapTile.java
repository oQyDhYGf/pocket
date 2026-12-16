package io.github.oqydhygf.pocket.map;

import io.github.oqydhygf.pocket.AtomicFiles;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.CRC32;
import org.jspecify.annotations.Nullable;

/**
 * One 32×32 chunk (512×512 block) surface tile stored purely in primitive arrays.
 *
 * <p>Chunk payload arrays grow lazily in a flat slot pool (16 → 64 → 256 → 512 → 1024 slots) so
 * sparsely explored tiles consume only a few kilobytes while full tiles stay contiguous and
 * allocation-free per block. The layers under each chunk's columns, as many as it has, are kept in
 * an array per chunk.
 *
 * <p>Block words are kept as references into a palette ({@link TileBlockPalette}) and column words
 * in 16 bits, which halves both: a full tile takes about a megabyte less. Read them by column
 * offset ({@link #blockWord}, {@link #columnWord}) or a chunk at a time ({@link #chunkWords}).
 */
public final class MapTile {
    public static final int TILE_SHIFT = 5;
    public static final int TILE_CHUNKS = 1 << TILE_SHIFT; // 32
    public static final int TILE_MASK = TILE_CHUNKS - 1; // 31
    public static final int CHUNKS_PER_TILE = TILE_CHUNKS * TILE_CHUNKS; // 1024
    public static final int TILE_PIXELS = TILE_CHUNKS * SurfaceData.CHUNK_SIDE; // 512

    private static final int FILE_MAGIC = 0x554D4150; // "UMAP"

    /**
     * The layout of a tile file, bumped only when its bytes change. The {@link SurfaceData#FORMAT}
     * its chunks were sampled with follows it, so a new sampling format never makes saved tiles
     * unreadable: tiles sampled with another one are read with no server stamp, so a server checks
     * their chunks by hash and sends those that sample differently now.
     *
     * <p>Tiles are written in nine rANS-compressed column streams with a CRC-32 trailer ({@link
     * TileFormat}, layout 9). Older GZIP-wrapped layouts, still read: 1 (Pocket 1.0.0, format 1),
     * with no light beside the floor depths, read as unlit; 5 (format 5), layout 6 without the
     * format field; 6 (Pocket 1.1.0, format 5), with one floor under each column instead of its
     * layers, read as its one layer; 7 (Pocket 1.2.0), chunk by chunk with every field side by
     * side; and 8 ({@link TileColumns}), column-wise inside GZIP.
     */
    private static final int FILE_LAYOUT = TileFormat.LAYOUT;

    private static final int LAYOUT_1 = 1;
    private static final int LAYOUT_5 = 5;
    private static final int LAYOUT_6 = 6;
    private static final int LAYOUT_7 = 7;
    private static final int LAYOUT_8 = TileColumns.LAYOUT;

    // Layouts 1 to 6 kept one floor under each column, at most this many blocks down (0 without a
    // floor).
    private static final int OLD_MAX_DEPTH = 64;
    private static final int LOD_MAGIC = 0x554C4F44; // "ULOD"
    // How zoomed-out images are saved: 1, their alpha deflated and their colors as a JPEG.
    private static final int LOD_LAYOUT = 1;
    // How zoomed-out images are built from the level under them: 1, each drawn anew from its
    // children rather than its own saved image (which wore the colors of thin lines away).
    private static final int LOD_BUILD = 1;
    // Zoomed-out images are redrawn when their data is sampled, drawn, built or saved differently.
    static final int LOD_VERSION =
            LOD_BUILD << 24 | LOD_LAYOUT << 16 | (SurfaceData.FORMAT << 8) | SurfaceData.DRAWING;
    // Magic, version, level, coordinates and palette.
    private static final int LOD_HEADER_BYTES = 21;
    // Far more than any valid LOD image (even a legacy raw GZIP one is ~1 MiB).
    private static final long MAX_LOD_FILE_BYTES = 8L << 20;
    private static final AtomicLong NEXT_ID = new AtomicLong();
    private static final int BASE_OVERHEAD_BYTES = 20_480; // fixed metadata arrays

    public final int tileX;
    public final int tileZ;

    private final byte[] status = new byte[CHUNKS_PER_TILE];
    private final short[] slots = new short[CHUNKS_PER_TILE];
    private final long[] hashes = new long[CHUNKS_PER_TILE];
    // Which chunks' hashes are worked out: a loaded tile hashes a chunk only when it is asked for.
    private final long[] hashed = new long[CHUNKS_PER_TILE / 64];
    private final long[] stamps = new long[CHUNKS_PER_TILE];
    private byte[] colors = new byte[0];
    private short[] heights = new short[0];
    private TileBlockPalette blocks = new TileBlockPalette();
    // Column words ({@link SurfaceData#packColumn}) fit in 16 bits.
    private char[] columns = new char[0];
    // Per slot, the layer words under its chunk's columns.
    private int[][] layers = new int[0][];
    private long layerBytes;
    private int slotCount;
    private int presentCount;
    private final long id = NEXT_ID.incrementAndGet();
    private int version = 1;
    private int edgeVersion = 1;
    private final long[] dirtyTextureChunks = new long[16];
    // Per chunk, how often it (or the heights of a chunk beside it) changed.
    private final int[] chunkVersions = new int[CHUNKS_PER_TILE];
    private boolean fullTextureDirty = true;
    private boolean dirtyDisk;
    private boolean dirtyLod;
    // Read from a file of an older layout whose every block and biome name is still known.
    private boolean olderLayout;

    public MapTile(int tileX, int tileZ) {
        this.tileX = tileX;
        this.tileZ = tileZ;
        Arrays.fill(slots, (short) -1);
    }

    public static int tileCoord(int chunkCoord) {
        return chunkCoord >> TILE_SHIFT;
    }

    public static int localIndex(int chunkX, int chunkZ) {
        return ((chunkZ & TILE_MASK) << TILE_SHIFT) | (chunkX & TILE_MASK);
    }

    public byte status(int localIdx) {
        return status[localIdx];
    }

    /**
     * The chunk's {@link SurfaceData#hashCanonical} fingerprint, 0 when it is not present. Worked
     * out on first use: drawing a loaded tile never needs it, only comparing it with a server's.
     */
    public long hash(int localIdx) {
        if (status[localIdx] != SurfaceData.STATUS_PRESENT) return 0L;
        if (!isHashed(localIdx)) {
            int slot = slots[localIdx];
            int off = slot * SurfaceData.COLUMNS;
            int[] chunkBlocks = new int[SurfaceData.COLUMNS];
            int[] chunkColumns = new int[SurfaceData.COLUMNS];
            chunkWords(localIdx, chunkBlocks, chunkColumns);
            setHash(
                    localIdx,
                    SurfaceData.hashCanonical(
                            colors, off, heights, off, chunkBlocks, chunkColumns, 0, layers[slot]));
        }
        return hashes[localIdx];
    }

    /** Whether a chunk's hash is worked out already (see {@link #hash}). */
    boolean isHashed(int localIdx) {
        return (hashed[localIdx >>> 6] & (1L << (localIdx & 63))) != 0;
    }

    private void setHash(int localIdx, long hash) {
        hashes[localIdx] = hash;
        hashed[localIdx >>> 6] |= 1L << (localIdx & 63);
    }

    private void forgetHash(int localIdx) {
        hashes[localIdx] = 0L;
        hashed[localIdx >>> 6] &= ~(1L << (localIdx & 63));
    }

    public long stamp(int localIdx) {
        return stamps[localIdx];
    }

    public int presentCount() {
        return presentCount;
    }

    public int version() {
        return version;
    }

    /** Tells this tile apart from every other one, including later copies of the same area. */
    public long id() {
        return id;
    }

    /**
     * Changes whenever a chunk along the tile's edge changes. Neighboring tiles shade their own
     * edges against these heights, so they only redraw those when this changes.
     */
    public int edgeVersion() {
        return edgeVersion;
    }

    public boolean isDirtyDisk() {
        return dirtyDisk;
    }

    public void clearDirtyDisk() {
        dirtyDisk = false;
    }

    /** Marks the tile as needing another save (e.g. after a failed write). */
    public void markDirtyDisk() {
        dirtyDisk = true;
    }

    /**
     * Whether this tile was read from a file of an older layout and saving it again loses nothing:
     * every block and biome it names is still known (a mod's blocks would be forgotten otherwise).
     */
    public boolean savesToNewerLayout() {
        return olderLayout;
    }

    public boolean isDirtyLod() {
        return dirtyLod;
    }

    public void clearDirtyLod() {
        dirtyLod = false;
    }

    /** Approximate heap usage in bytes for bounded LRU accounting. */
    public int estimatedBytes() {
        return (int)
                Math.min(
                        Integer.MAX_VALUE,
                        BASE_OVERHEAD_BYTES
                                + colors.length
                                + (heights.length << 1)
                                + blocks.estimatedBytes()
                                + ((long) columns.length << 1)
                                + ((long) layers.length << 3)
                                + layerBytes);
    }

    public byte[] colorsArray() {
        return colors;
    }

    public short[] heightsArray() {
        return heights;
    }

    /**
     * The block word ({@link SurfaceData#packBlock}) of the column at {@code off} in {@link
     * #colorsArray()}.
     */
    public int blockWord(int off) {
        return blocks.get(off);
    }

    /**
     * The column word ({@link SurfaceData#packColumn}: the column's light and how many layers lie
     * under it) of the column at {@code off} in {@link #colorsArray()}.
     */
    public int columnWord(int off) {
        return columns[off];
    }

    /**
     * Sets a present chunk's column word in place, as {@link SurfaceData#updateLoadedLight} changes
     * it; call {@link #commitInPlaceChange} once the chunk's changes are all in.
     */
    public void setColumnWord(int off, int column) {
        columns[off] = columnChar(column);
    }

    /**
     * Copies a present chunk's block and column words, {@link SurfaceData#COLUMNS} each, into the
     * start of {@code blocksOut} and {@code columnsOut} (either may be {@code null}).
     *
     * @return whether the chunk is present
     */
    public boolean chunkWords(
            int localIdx, int @Nullable [] blocksOut, int @Nullable [] columnsOut) {
        int off = chunkDataOffset(localIdx);
        if (off < 0) return false;
        if (blocksOut != null) blocks.copyTo(off, blocksOut, 0, SurfaceData.COLUMNS);
        if (columnsOut != null) {
            for (int i = 0; i < SurfaceData.COLUMNS; i++) columnsOut[i] = columns[off + i];
        }
        return true;
    }

    /** A copy of every block word, parallel to {@link #colorsArray()} (for tests and tools). */
    public int[] blockWordsCopy() {
        int[] out = new int[colors.length];
        blocks.copyTo(0, out, 0, out.length);
        return out;
    }

    /** A copy of every column word, parallel to {@link #colorsArray()} (for tests and tools). */
    public int[] columnWordsCopy() {
        int[] out = new int[colors.length];
        for (int i = 0; i < out.length; i++) out[i] = columns[i];
        return out;
    }

    private static char columnChar(int column) {
        if ((column & ~0xFFFF) != 0) {
            throw new IllegalArgumentException(
                    "Invalid column word: " + Integer.toHexString(column));
        }
        return (char) column;
    }

    /**
     * The layer words ({@link SurfaceData#packLayer}) under a present chunk's columns, in column
     * order; {@link SurfaceData#NO_LAYERS} when it is not present.
     */
    public int[] layersOf(int localIdx) {
        if (status[localIdx] != SurfaceData.STATUS_PRESENT) return SurfaceData.NO_LAYERS;
        int slot = slots[localIdx];
        return slot < 0 ? SurfaceData.NO_LAYERS : layers[slot];
    }

    /** Returns the flat offset into {@link #colorsArray()} and {@link #heightsArray()}, or -1. */
    public int chunkDataOffset(int localIdx) {
        if (status[localIdx] != SurfaceData.STATUS_PRESENT) return -1;
        int slot = slots[localIdx];
        return slot < 0 ? -1 : slot * SurfaceData.COLUMNS;
    }

    public short heightAt(int localChunkIdx, int localBlockX, int localBlockZ) {
        if (status[localChunkIdx] != SurfaceData.STATUS_PRESENT) return SurfaceData.NO_HEIGHT;
        int slot = slots[localChunkIdx];
        if (slot < 0) return SurfaceData.NO_HEIGHT;
        return heights[slot * SurfaceData.COLUMNS + ((localBlockZ << 4) | localBlockX)];
    }

    public byte colorAt(int localChunkIdx, int localBlockX, int localBlockZ) {
        if (status[localChunkIdx] != SurfaceData.STATUS_PRESENT) return 0;
        int slot = slots[localChunkIdx];
        if (slot < 0) return 0;
        return colors[slot * SurfaceData.COLUMNS + ((localBlockZ << 4) | localBlockX)];
    }

    /** Block word of a column, or 0 when the chunk or block is unknown. */
    public int blockAt(int localChunkIdx, int localBlockX, int localBlockZ) {
        if (status[localChunkIdx] != SurfaceData.STATUS_PRESENT) return 0;
        int slot = slots[localChunkIdx];
        if (slot < 0) return 0;
        return blocks.get(slot * SurfaceData.COLUMNS + ((localBlockZ << 4) | localBlockX));
    }

    /**
     * Inserts or updates one chunk's surface data.
     *
     * @return {@code true} if surface bytes, status, or stamp changed
     */
    public boolean putChunk(
            int localIdx,
            byte[] srcColors,
            int colorOff,
            short[] srcHeights,
            int hOff,
            long stamp,
            boolean markDirty) {
        return putChunk(
                localIdx,
                srcColors,
                colorOff,
                srcHeights,
                hOff,
                null,
                null,
                0,
                null,
                stamp,
                markDirty);
    }

    /**
     * Inserts or updates one chunk's surface data, including its block and column words ({@code
     * null} for none) and the layer words under its columns.
     *
     * @return {@code true} if surface bytes, status, or stamp changed
     */
    public boolean putChunk(
            int localIdx,
            byte[] srcColors,
            int colorOff,
            short[] srcHeights,
            int hOff,
            int @Nullable [] srcBlocks,
            int @Nullable [] srcColumns,
            int blockOff,
            int @Nullable [] srcLayers,
            long stamp,
            boolean markDirty) {
        int[] newLayers = chunkLayers(srcColumns, blockOff, srcLayers);
        long newHash =
                SurfaceData.hashCanonical(
                        srcColors,
                        colorOff,
                        srcHeights,
                        hOff,
                        srcBlocks,
                        srcColumns,
                        blockOff,
                        newLayers);
        byte oldStatus = status[localIdx];
        // A chunk not hashed yet is compared by its contents alone.
        if (oldStatus == SurfaceData.STATUS_PRESENT
                && (!isHashed(localIdx) || hashes[localIdx] == newHash)) {
            int off = slots[localIdx] * SurfaceData.COLUMNS;
            if (Arrays.equals(
                            colors,
                            off,
                            off + SurfaceData.COLUMNS,
                            srcColors,
                            colorOff,
                            colorOff + SurfaceData.COLUMNS)
                    && Arrays.equals(
                            heights,
                            off,
                            off + SurfaceData.COLUMNS,
                            srcHeights,
                            hOff,
                            hOff + SurfaceData.COLUMNS)
                    && blocks.equals(off, srcBlocks, blockOff, SurfaceData.COLUMNS)
                    && columnsEqual(columns, off, srcColumns, blockOff)
                    && Arrays.equals(layers[slots[localIdx]], newLayers)) {
                setHash(localIdx, newHash);
                if (stamp != 0 && stamps[localIdx] != stamp) {
                    stamps[localIdx] = stamp;
                    if (markDirty) dirtyDisk = true;
                    return true;
                }
                return false;
            }
        }
        int slot = ensureSlot(localIdx);
        int off = slot * SurfaceData.COLUMNS;
        System.arraycopy(srcColors, colorOff, colors, off, SurfaceData.COLUMNS);
        System.arraycopy(srcHeights, hOff, heights, off, SurfaceData.COLUMNS);
        blocks.copyFrom(srcBlocks, blockOff, off, SurfaceData.COLUMNS);
        copyColumns(srcColumns, blockOff, columns, off);
        setLayers(slot, newLayers);
        if (oldStatus != SurfaceData.STATUS_PRESENT) presentCount++;
        status[localIdx] = SurfaceData.STATUS_PRESENT;
        setHash(localIdx, newHash);
        stamps[localIdx] = stamp;
        markChunkVisuallyDirty(localIdx);
        if (markDirty) {
            dirtyDisk = true;
            dirtyLod = true;
        }
        return true;
    }

    /**
     * The layer words a chunk keeps: exactly as many of {@code src} as its column words count, none
     * without column words.
     */
    static int[] chunkLayers(int @Nullable [] columns, int off, int @Nullable [] src) {
        if (columns == null || src == null) return SurfaceData.NO_LAYERS;
        int total = SurfaceData.layerTotal(columns, off);
        if (total == 0) return SurfaceData.NO_LAYERS;
        if (src.length < total) {
            throw new IllegalArgumentException(
                    "Columns count " + total + " layers, but only " + src.length + " are given");
        }
        return Arrays.copyOf(src, total);
    }

    private void setLayers(int slot, int[] chunkLayers) {
        int[] old = layers[slot];
        layerBytes += ((long) chunkLayers.length - (old == null ? 0 : old.length)) << 2;
        layers[slot] = chunkLayers;
    }

    private static void copyColumns(int @Nullable [] src, int srcOff, char[] dst, int dstOff) {
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            dst[dstOff + i] = src == null ? 0 : columnChar(src[srcOff + i]);
        }
    }

    private static boolean columnsEqual(char[] words, int off, int @Nullable [] src, int srcOff) {
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            if (words[off + i] != (src == null ? 0 : src[srcOff + i])) return false;
        }
        return true;
    }

    /** Updates only the server modification stamp for an already-present chunk. */
    public boolean updateStamp(int localIdx, long stamp) {
        if (status[localIdx] != SurfaceData.STATUS_PRESENT
                || stamp == 0
                || stamps[localIdx] == stamp) return false;
        stamps[localIdx] = stamp;
        dirtyDisk = true;
        return true;
    }

    /**
     * Forgets a saved chunk (the server no longer has it), so it shows as unexplored again.
     *
     * @return {@code true} if the chunk was saved
     */
    public boolean removeChunk(int localIdx, boolean markDirty) {
        if (status[localIdx] != SurfaceData.STATUS_PRESENT) return false;
        presentCount--;
        status[localIdx] = SurfaceData.STATUS_ABSENT;
        forgetHash(localIdx);
        stamps[localIdx] = 0;
        setLayers(slots[localIdx], SurfaceData.NO_LAYERS);
        markChunkVisuallyDirty(localIdx);
        if (markDirty) {
            dirtyDisk = true;
            dirtyLod = true;
        }
        return true;
    }

    /**
     * Marks a loaded chunk changed after in-place column updates: its hash is worked out again when
     * next asked for. Clears any previous server stamp because the chunk has local live
     * modifications.
     */
    public void commitInPlaceChange(int localIdx) {
        forgetHash(localIdx);
        stamps[localIdx] = 0;
        markChunkVisuallyDirty(localIdx);
        dirtyDisk = true;
        dirtyLod = true;
    }

    private void markChunkVisuallyDirty(int localIdx) {
        version++;
        int lcx = localIdx & TILE_MASK;
        int lcz = localIdx >>> TILE_SHIFT;
        if (lcx == 0 || lcx == TILE_MASK || lcz == 0 || lcz == TILE_MASK) edgeVersion++;
        dirtyTextureChunks[localIdx >>> 6] |= 1L << (localIdx & 63);
        chunkVersions[localIdx]++;
        // The chunks around shade their edges against this one's heights.
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int x = lcx + dx;
                int z = lcz + dz;
                if ((dx | dz) == 0 || x < 0 || x > TILE_MASK || z < 0 || z > TILE_MASK) continue;
                int near = (z << TILE_SHIFT) | x;
                chunkVersions[near]++;
                if (status[near] == SurfaceData.STATUS_PRESENT) {
                    dirtyTextureChunks[near >>> 6] |= 1L << (near & 63);
                }
            }
        }
    }

    /**
     * Changes whenever chunk {@code localIdx} looks different: it changed, or a chunk of this tile
     * beside it did (its relief shades against theirs). Only comparable for this very tile object.
     */
    public int chunkVersion(int localIdx) {
        return chunkVersions[localIdx];
    }

    /**
     * Whether the whole tile is yet to be drawn: it was just read or made, so which of its chunks
     * changed since it was last drawn is unknown.
     */
    public boolean isTextureDirtyAll() {
        return fullTextureDirty;
    }

    /**
     * Copies which chunks changed since the tile was last drawn into {@code out16}, without
     * forgetting them as {@link #consumeDirtyTextureMask} does.
     */
    public void peekDirtyTextureMask(long[] out16) {
        System.arraycopy(dirtyTextureChunks, 0, out16, 0, 16);
    }

    public boolean consumeDirtyTextureMask(long[] out16) {
        if (fullTextureDirty) {
            fullTextureDirty = false;
            Arrays.fill(dirtyTextureChunks, 0L);
            return true;
        }
        System.arraycopy(dirtyTextureChunks, 0, out16, 0, 16);
        Arrays.fill(dirtyTextureChunks, 0L);
        return false;
    }

    private int ensureSlot(int localIdx) {
        int slot = slots[localIdx];
        if (slot >= 0) return slot;
        int capacity = colors.length / SurfaceData.COLUMNS;
        if (slotCount >= capacity) {
            int nextCap =
                    capacity == 0
                            ? 16
                            : Math.min(
                                    CHUNKS_PER_TILE, capacity < 256 ? capacity * 4 : capacity * 2);
            colors = Arrays.copyOf(colors, nextCap * SurfaceData.COLUMNS);
            heights = Arrays.copyOf(heights, nextCap * SurfaceData.COLUMNS);
            blocks.grow(nextCap * SurfaceData.COLUMNS);
            columns = Arrays.copyOf(columns, nextCap * SurfaceData.COLUMNS);
            layers = Arrays.copyOf(layers, nextCap);
        }
        slot = slotCount++;
        slots[localIdx] = (short) slot;
        layers[slot] = SurfaceData.NO_LAYERS;
        return slot;
    }

    /**
     * Puts one column of a present chunk, sampled on its own ({@link
     * SurfaceData#sampleLoadedColumn}), in place: shaded against the column north of it, and the
     * column south of it shaded against it again, as sampling the whole chunk would. Call {@link
     * #commitInPlaceChange} once a chunk's changed columns are all in.
     *
     * @return whether anything changed
     */
    public boolean updateColumn(int localIdx, int column, SurfaceData.Column sample) {
        int slot = slots[localIdx];
        if (status[localIdx] != SurfaceData.STATUS_PRESENT || slot < 0) return false;
        int off = slot * SurfaceData.COLUMNS;
        int idx = off + column;
        short northH =
                column < SurfaceData.CHUNK_SIDE
                        ? SurfaceData.NO_HEIGHT
                        : heights[idx - SurfaceData.CHUNK_SIDE];
        byte packed = SurfaceData.packColor(sample.color, sample.height, northH);
        boolean changed =
                colors[idx] != packed
                        || heights[idx] != sample.height
                        || blocks.get(idx) != sample.block
                        || columns[idx] != sample.column;
        int[] chunkLayers = layers[slot];
        int start = 0;
        for (int i = off; i < idx; i++) start += SurfaceData.layerCount(columns[i]);
        int oldCount = SurfaceData.layerCount(columns[idx]);
        int newCount = SurfaceData.layerCount(sample.column);
        if (!Arrays.equals(chunkLayers, start, start + oldCount, sample.layers, 0, newCount)) {
            int[] next = new int[chunkLayers.length - oldCount + newCount];
            System.arraycopy(chunkLayers, 0, next, 0, start);
            System.arraycopy(sample.layers, 0, next, start, newCount);
            System.arraycopy(
                    chunkLayers,
                    start + oldCount,
                    next,
                    start + newCount,
                    chunkLayers.length - start - oldCount);
            setLayers(slot, next.length == 0 ? SurfaceData.NO_LAYERS : next);
            changed = true;
        }
        colors[idx] = packed;
        heights[idx] = sample.height;
        blocks.set(idx, sample.block);
        columns[idx] = columnChar(sample.column);
        if (column + SurfaceData.CHUNK_SIDE < SurfaceData.COLUMNS) {
            int south = idx + SurfaceData.CHUNK_SIDE;
            byte southPacked =
                    SurfaceData.packColor(
                            (colors[south] & 0xFF) >> 2, heights[south], sample.height);
            if (colors[south] != southPacked) {
                colors[south] = southPacked;
                changed = true;
            }
        }
        return changed;
    }

    /** Finds a loaded tile by tile coordinates. */
    @FunctionalInterface
    public interface Tiles {
        @Nullable MapTile at(int tx, int tz);
    }

    /**
     * Fills the {@link SurfaceData#relief} windows of chunk {@code localIdx}: its own heights and
     * the bordering columns of the chunks around it, which may lie in the tiles around this one
     * ({@code around}, or {@code null} to read only this tile).
     */
    public void reliefWindows(
            int localIdx, @Nullable Tiles around, short[] surface, short[] floor) {
        Arrays.fill(surface, SurfaceData.NO_HEIGHT);
        Arrays.fill(floor, SurfaceData.NO_HEIGHT);
        int lcx = localIdx & TILE_MASK;
        int lcz = localIdx >>> TILE_SHIFT;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int x = lcx + dx;
                int z = lcz + dz;
                MapTile tile = this;
                if (x < 0 || x > TILE_MASK || z < 0 || z > TILE_MASK) {
                    if (around == null) continue;
                    tile =
                            around.at(
                                    tileX + Math.floorDiv(x, TILE_CHUNKS),
                                    tileZ + Math.floorDiv(z, TILE_CHUNKS));
                    if (tile == null) continue;
                }
                int near = ((z & TILE_MASK) << TILE_SHIFT) | (x & TILE_MASK);
                int off = tile.chunkDataOffset(near);
                if (off < 0) continue;
                int[][] words = CHUNK_WORDS.get();
                tile.chunkWords(near, words[0], words[1]);
                SurfaceData.copyIntoWindows(
                        tile.heights,
                        off,
                        words[0],
                        words[1],
                        0,
                        tile.layersOf(near),
                        dx,
                        dz,
                        surface,
                        floor);
            }
        }
    }

    /**
     * Fills {@code out} ({@link SurfaceData#WINDOW_CELLS}, laid out like the {@link
     * #reliefWindows}) with the heights of chunk {@code localIdx}'s columns and of the columns
     * bordering it: the height of each column's top block, {@link SurfaceData#NO_HEIGHT} where
     * nothing is known. A top block that covers little of the one under it (a torch, a fence, a
     * lantern: {@link SurfaceData#isNarrow}) counts at the height of that one, which shows past it.
     */
    public void heightWindow(int localIdx, @Nullable Tiles around, short[] out) {
        Arrays.fill(out, SurfaceData.NO_HEIGHT);
        int lcx = localIdx & TILE_MASK;
        int lcz = localIdx >>> TILE_SHIFT;
        int side = SurfaceData.CHUNK_SIDE;
        for (int wz = 0; wz < SurfaceData.WINDOW; wz++) {
            int dz = wz == 0 ? -1 : wz > side ? 1 : 0;
            for (int wx = 0; wx < SurfaceData.WINDOW; wx++) {
                int dx = wx == 0 ? -1 : wx > side ? 1 : 0;
                int x = lcx + dx;
                int z = lcz + dz;
                MapTile tile = this;
                if (x < 0 || x > TILE_MASK || z < 0 || z > TILE_MASK) {
                    if (around == null) continue;
                    tile =
                            around.at(
                                    tileX + Math.floorDiv(x, TILE_CHUNKS),
                                    tileZ + Math.floorDiv(z, TILE_CHUNKS));
                    if (tile == null) continue;
                }
                int off = tile.chunkDataOffset(((z & TILE_MASK) << TILE_SHIFT) | (x & TILE_MASK));
                if (off < 0) continue;
                int lx = (wx - 1) & (side - 1);
                int lz = (wz - 1) & (side - 1);
                int column = off + (lz << 4 | lx);
                short h = tile.heights[column];
                if (h != SurfaceData.NO_HEIGHT
                        && SurfaceData.isNarrow(SurfaceData.blockState(tile.blockWord(column))))
                    h--;
                out[wz * SurfaceData.WINDOW + wx] = h;
            }
        }
    }

    // Per thread: one chunk's block and column words, read out of a tile to work on.
    private static final ThreadLocal<int[][]> CHUNK_WORDS =
            ThreadLocal.withInitial(
                    () -> new int[][] {new int[SurfaceData.COLUMNS], new int[SurfaceData.COLUMNS]});

    // Per thread: the relief grids of the tile being drawn.
    private static final ThreadLocal<TileRelief> RELIEF = ThreadLocal.withInitial(TileRelief::new);

    /** Rasterizes a detached snapshot into a 512×512 ARGB array off-thread. */
    public static void rasterizeSnapshotArgb(Snapshot snap, int[] dstArgb) {
        rasterizeSnapshotArgb(snap, null, dstArgb, SurfaceData.colorizer());
    }

    /**
     * Rasterizes a detached snapshot into a 512×512 ARGB array, its edges shaded against the ring
     * of columns around it in {@code border} ({@code null} for none), with {@code colorizer}. Each
     * column's relief is worked out once for the whole tile ({@link TileRelief}).
     */
    public static void rasterizeSnapshotArgb(
            Snapshot snap,
            TileRelief.@Nullable Border border,
            int[] dstArgb,
            SurfaceData.Colorizer colorizer) {
        rasterizeSnapshot(snap, border, dstArgb, colorizer, false);
    }

    /**
     * Like {@link #rasterizeSnapshotArgb(Snapshot, TileRelief.Border, int[],
     * SurfaceData.Colorizer)}, writing pixels directly in {@code NativeImage}'s ABGR layout so the
     * caller does not need a second pass over the 512×512 buffer.
     */
    public static void rasterizeSnapshotAbgr(
            Snapshot snap,
            TileRelief.@Nullable Border border,
            int[] dstAbgr,
            SurfaceData.Colorizer colorizer) {
        rasterizeSnapshot(snap, border, dstAbgr, colorizer, true);
    }

    private static void rasterizeSnapshot(
            Snapshot snap,
            TileRelief.@Nullable Border border,
            int[] dst,
            SurfaceData.Colorizer colorizer,
            boolean abgr) {
        if (snap.presentIndices.length < CHUNKS_PER_TILE) Arrays.fill(dst, 0);
        TileRelief relief = RELIEF.get();
        relief.fill(snap, border);
        short[] surfaceGrid = relief.surfaceGrid();
        short[] floorGrid = relief.floorGrid();
        for (int i = 0; i < snap.presentIndices.length; i++) {
            int localIdx = snap.presentIndices[i] & 0xFFFF;
            int lcx = localIdx & TILE_MASK;
            int lcz = localIdx >>> TILE_SHIFT;
            int off = i * SurfaceData.COLUMNS;
            SurfaceData.rasterizeChunk(
                    snap.colors,
                    off,
                    snap.blocks,
                    snap.columns,
                    off,
                    snap.layers[i],
                    surfaceGrid,
                    floorGrid,
                    TileRelief.chunkOrigin(localIdx),
                    TileRelief.SIDE,
                    relief.floorRowMask(localIdx),
                    relief.hasGlass(localIdx),
                    dst,
                    lcx << 4,
                    lcz << 4,
                    TILE_PIXELS,
                    ((snap.tileX << TILE_SHIFT) + lcx) << 4,
                    ((snap.tileZ << TILE_SHIFT) + lcz) << 4,
                    colorizer,
                    abgr);
        }
    }

    /** Reconstructs a {@link MapTile} in memory from a detached {@link Snapshot}. */
    public static MapTile fromSnapshot(Snapshot snap) {
        // Snapshot layers are never changed in place, so the tile may share them.
        return adopt(
                new Snapshot(
                        snap.tileX,
                        snap.tileZ,
                        snap.presentIndices,
                        snap.presentStamps,
                        snap.colors.clone(),
                        snap.heights.clone(),
                        snap.blocks.clone(),
                        snap.columns.clone(),
                        snap.layers));
    }

    /** A tile holding decoded compact arrays directly, skipping {@link Snapshot} conversion. */
    static MapTile adoptDirect(
            int tileX,
            int tileZ,
            short[] presentIndices,
            long[] presentStamps,
            byte[] colors,
            short[] heights,
            TileBlockPalette blocks,
            char[] columns,
            int[][] layers) {
        MapTile tile = new MapTile(tileX, tileZ);
        int present = presentIndices.length;
        if (present > 0) {
            tile.colors = colors;
            tile.heights = heights;
            tile.blocks = blocks;
            tile.columns = columns;
            tile.layers = new int[present][];
            tile.slotCount = present;
            for (int i = 0; i < present; i++) {
                int localIdx = presentIndices[i] & 0xFFFF;
                tile.slots[localIdx] = (short) i;
                tile.status[localIdx] = SurfaceData.STATUS_PRESENT;
                tile.stamps[localIdx] = presentStamps[i];
                tile.setLayers(i, layers[i]);
                tile.presentCount++;
            }
        }
        tile.fullTextureDirty = true;
        return tile;
    }

    /** A tile holding a snapshot's arrays as they are, for a snapshot no one else holds. */
    private static MapTile adopt(Snapshot snap) {
        MapTile tile = new MapTile(snap.tileX, snap.tileZ);
        int present = snap.presentIndices.length;
        if (present > 0) {
            tile.colors = snap.colors;
            tile.heights = snap.heights;
            int columnCount = present * SurfaceData.COLUMNS;
            tile.blocks.grow(columnCount);
            tile.blocks.copyFrom(snap.blocks, 0, 0, columnCount);
            tile.columns = new char[columnCount];
            for (int i = 0; i < columnCount; i++) tile.columns[i] = columnChar(snap.columns[i]);
            tile.layers = new int[present][];
            tile.slotCount = present;
            for (int i = 0; i < present; i++) {
                int localIdx = snap.presentIndices[i] & 0xFFFF;
                tile.slots[localIdx] = (short) i;
                tile.status[localIdx] = SurfaceData.STATUS_PRESENT;
                tile.stamps[localIdx] = snap.presentStamps[i];
                tile.setLayers(i, snap.layers[i]);
                tile.presentCount++;
            }
        }
        tile.fullTextureDirty = true;
        return tile;
    }

    /** Immutable snapshot of a tile's current contents for safe off-thread disk writing. */
    public Snapshot snapshot() {
        int count = presentCount;
        short[] presentIndices = new short[count];
        long[] presentStamps = new long[count];
        byte[] snapColors = new byte[count * SurfaceData.COLUMNS];
        short[] snapHeights = new short[count * SurfaceData.COLUMNS];
        int[] snapBlocks = new int[count * SurfaceData.COLUMNS];
        int[] snapColumns = new int[count * SurfaceData.COLUMNS];
        int[][] snapLayers = new int[count][];
        int p = 0;
        for (int i = 0; i < CHUNKS_PER_TILE; i++) {
            if (status[i] == SurfaceData.STATUS_PRESENT) {
                int srcOff = slots[i] * SurfaceData.COLUMNS;
                int dstOff = p * SurfaceData.COLUMNS;
                presentIndices[p] = (short) i;
                presentStamps[p] = stamps[i];
                System.arraycopy(colors, srcOff, snapColors, dstOff, SurfaceData.COLUMNS);
                System.arraycopy(heights, srcOff, snapHeights, dstOff, SurfaceData.COLUMNS);
                blocks.copyTo(srcOff, snapBlocks, dstOff, SurfaceData.COLUMNS);
                for (int c = 0; c < SurfaceData.COLUMNS; c++) {
                    snapColumns[dstOff + c] = columns[srcOff + c];
                }
                // Layer arrays are replaced, never changed in place, so they can be shared.
                snapLayers[p] = layers[slots[i]];
                p++;
            }
        }
        return new Snapshot(
                tileX,
                tileZ,
                presentIndices,
                presentStamps,
                snapColors,
                snapHeights,
                snapBlocks,
                snapColumns,
                snapLayers);
    }

    /**
     * A tile's present chunks, in order: their surface arrays side by side, and each one's layer
     * words.
     */
    public record Snapshot(
            int tileX,
            int tileZ,
            short[] presentIndices,
            long[] presentStamps,
            byte[] colors,
            short[] heights,
            int[] blocks,
            int[] columns,
            int[][] layers) {}

    /** Atomically writes a tile snapshot without biome names (tests and tools). */
    public static void writeFile(Path path, Snapshot snap) throws IOException {
        writeFile(path, snap, SurfaceNames.CURRENT, SurfaceNames.NO_BIOMES);
    }

    /**
     * Atomically writes a tile snapshot to a {@code .umap} file ({@link TileFormat}, layout 9).
     * Block states and biomes are stored by name, the states named by {@code blocks}, the numbering
     * they were sampled under. The content reaches the disk before it replaces the old file: on a
     * server without this mod, a lost tile can only be walked again.
     */
    public static void writeFile(
            Path path, Snapshot snap, SurfaceNames.Blocks blocks, SurfaceNames.Biomes biomes)
            throws IOException {
        MapBytes.Sink encoded = TileFormat.encode(FILE_MAGIC, snap, blocks, biomes);
        AtomicFiles.writeContentSynced(
                path, "tile-", ".umap.tmp", raw -> raw.write(encoded.array(), 0, encoded.size()));
    }

    /** Reads a compressed {@code .umap} tile file from disk without biome names. */
    public static MapTile readFile(Path path, int expectedTileX, int expectedTileZ)
            throws IOException {
        return readFile(
                path, expectedTileX, expectedTileZ, SurfaceNames.CURRENT, SurfaceNames.NO_BIOMES);
    }

    /** Reads a compressed {@code .umap} tile file from disk, numbering states by {@code blocks}. */
    public static MapTile readFile(
            Path path,
            int expectedTileX,
            int expectedTileZ,
            SurfaceNames.Blocks blocks,
            SurfaceNames.Biomes biomes)
            throws IOException {
        if (Files.size(path) > MapBytes.MAX_FILE_BYTES) {
            throw new IOException("Map tile file is too large");
        }
        byte[] data = Files.readAllBytes(path);
        // Older layouts (1, 5, 6, 7, 8) wrapped the whole tile in GZIP; layout 9 starts with UMAP.
        if (data.length < 2 || (data[0] & 0xFF) != 0x1F || (data[1] & 0xFF) != 0x8B) {
            return TileFormat.read(data, FILE_MAGIC, expectedTileX, expectedTileZ, blocks, biomes);
        }
        MapBytes in = MapBytes.gunzip(data);
        int magic = in.readInt();
        int layout = in.readInt();
        if (magic != FILE_MAGIC
                || (layout != LAYOUT_8
                        && layout != LAYOUT_1
                        && layout != LAYOUT_5
                        && layout != LAYOUT_6
                        && layout != LAYOUT_7)) {
            throw new IOException("Unsupported map tile header");
        }
        // Layouts 1 and 5 named their format by their version.
        int format = layout == LAYOUT_1 || layout == LAYOUT_5 ? layout : in.readInt();
        boolean resample = format != SurfaceData.FORMAT;
        int tx = in.readInt();
        int tz = in.readInt();
        if (tx != expectedTileX || tz != expectedTileZ) {
            throw new IOException("Mismatched tile coordinates in file");
        }
        if (layout == LAYOUT_8) {
            TileColumns.Decoded decoded = TileColumns.read(in, tx, tz, blocks, biomes, resample);
            in.requireEnd();
            MapTile tile = adopt(decoded.snapshot());
            tile.olderLayout = decoded.allKnown();
            return tile;
        }
        int paletteSize = in.readInt();
        if (paletteSize < 0
                || paletteSize
                        > CHUNKS_PER_TILE * SurfaceData.COLUMNS * (1 + SurfaceData.MAX_LAYERS)
                // Each entry takes at least its two name lengths.
                || paletteSize > in.remaining() / 4) {
            throw new IOException("Invalid block palette size: " + paletteSize);
        }
        int[] palette = new int[paletteSize + 1];
        boolean allKnown = true;
        for (int i = 1; i <= paletteSize; i++) {
            String stateName = in.readUTF();
            String biomeName = in.readUTF();
            int state = blocks.id(stateName);
            int biome = biomeName.isEmpty() ? -1 : biomes.id(biomeName);
            if ((state == 0 && !stateName.isEmpty()) || (biome < 0 && !biomeName.isEmpty())) {
                allKnown = false;
            }
            palette[i] = SurfaceData.packBlock(state, biome);
        }
        int present = in.readInt();
        if (present < 0 || present > CHUNKS_PER_TILE) {
            throw new IOException("Invalid chunk count in map tile: " + present);
        }
        short[] presentIndices = new short[present];
        long[] presentStamps = new long[present];
        byte[] colors = new byte[present * SurfaceData.COLUMNS];
        short[] heights = new short[present * SurfaceData.COLUMNS];
        int[] blockWords = new int[present * SurfaceData.COLUMNS];
        int[] columns = new int[present * SurfaceData.COLUMNS];
        int[][] layers = new int[present][];
        boolean[] seen = new boolean[CHUNKS_PER_TILE];
        for (int i = 0; i < present; i++) {
            int localIdx = in.readUnsignedShort();
            if (localIdx >= CHUNKS_PER_TILE || seen[localIdx]) {
                throw new IOException("Invalid or duplicate chunk index: " + localIdx);
            }
            seen[localIdx] = true;
            long stamp = in.readLong();
            if (resample) stamp = 0L;
            int off = i * SurfaceData.COLUMNS;
            readCompactChunk(in, colors, off, heights, off);
            readBlockLayer(in, blockWords, off);
            for (int c = off; c < off + SurfaceData.COLUMNS; c++) {
                blockWords[c] = paletteWord(palette, blockWords[c]);
            }
            layers[i] =
                    layout == LAYOUT_7
                            ? readLayers(in, palette, columns, off)
                            : readFloors(in, palette, columns, off);
            presentIndices[i] = (short) localIdx;
            presentStamps[i] = stamp;
        }
        in.requireEnd();
        MapTile tile =
                adopt(
                        new Snapshot(
                                tx,
                                tz,
                                presentIndices,
                                presentStamps,
                                colors,
                                heights,
                                blockWords,
                                columns,
                                layers));
        tile.olderLayout = allKnown;
        return tile;
    }

    /** Reads a chunk's column words and its layers (as palette indices and depths) into them. */
    private static int[] readLayers(MapBytes in, int[] palette, int[] columns, int off)
            throws IOException {
        readBlockLayer(in, columns, off);
        SurfaceData.checkColumns(columns, off);
        int total = SurfaceData.layerTotal(columns, off);
        if (in.readVarInt() != total) {
            throw new IOException("Layer count does not match its columns");
        }
        if (total == 0) return SurfaceData.NO_LAYERS;
        int[] chunkLayers = new int[total];
        for (int k = 0; k < total; k++) {
            int state = SurfaceData.blockState(paletteWord(palette, in.readVarInt()));
            int depth = in.readVarInt();
            if (depth < 1 || depth > SurfaceData.MAX_DEPTH) {
                throw new IOException("Invalid layer depth: " + depth);
            }
            chunkLayers[k] = SurfaceData.packLayer(depth, state);
        }
        return chunkLayers;
    }

    /**
     * Reads a chunk saved by an older layout, with one floor under each column (its depth and the
     * column's light, then its block): as a column word, and that floor as its one layer. What lies
     * under that floor was never recorded, so each column is marked as not knowing it ({@link
     * SurfaceData#withUnknownBelow}) rather than lying on the void.
     */
    private static int[] readFloors(MapBytes in, int[] palette, int[] columns, int off)
            throws IOException {
        int[] depthsAndLight = new int[SurfaceData.COLUMNS];
        int[] floorWords = new int[SurfaceData.COLUMNS];
        readBlockLayer(in, depthsAndLight, 0);
        readBlockLayer(in, floorWords, 0);
        IntArrayList chunkLayers = new IntArrayList();
        for (int c = 0; c < SurfaceData.COLUMNS; c++) {
            int depth = depthsAndLight[c] & 0xFF;
            int light = depthsAndLight[c] >>> 8;
            if (depth > OLD_MAX_DEPTH) {
                throw new IOException("Invalid floor depth: " + depth);
            }
            if (light > SurfaceData.MAX_LIGHT) {
                throw new IOException("Invalid block light: " + light);
            }
            int state = SurfaceData.blockState(paletteWord(palette, floorWords[c]));
            // Deep water's unseen floor was saved without a block: nothing is known under it.
            boolean layer = depth > 0 && state != 0;
            if (layer) chunkLayers.add(SurfaceData.packLayer(depth, state));
            columns[off + c] =
                    SurfaceData.withUnknownBelow(SurfaceData.packColumn(layer ? 1 : 0, light));
        }
        return chunkLayers.isEmpty() ? SurfaceData.NO_LAYERS : chunkLayers.toIntArray();
    }

    /** Reads what {@link SurfaceData#writeCompactChunk} wrote: RLE colors, then delta heights. */
    private static void readCompactChunk(
            MapBytes in, byte[] colors, int colorOff, short[] heights, int hOff)
            throws IOException {
        int i = 0;
        while (i < SurfaceData.COLUMNS) {
            int header = in.readByte();
            if (header < 0) {
                int run = -header + 1;
                if (i + run > SurfaceData.COLUMNS) {
                    throw new IOException("RLE repeat overflows chunk");
                }
                byte val = in.readByte();
                Arrays.fill(colors, colorOff + i, colorOff + i + run, val);
                i += run;
            } else {
                int lit = header + 1;
                if (i + lit > SurfaceData.COLUMNS) {
                    throw new IOException("RLE literal overflows chunk");
                }
                in.readFully(colors, colorOff + i, lit);
                i += lit;
            }
        }
        short prev = in.readShort();
        heights[hOff] = prev;
        i = 1;
        while (i < SurfaceData.COLUMNS) {
            int first = in.readUnsignedByte();
            if (first == 0) {
                int run = in.readUnsignedByte();
                if (run <= 0 || i + run > SurfaceData.COLUMNS) {
                    throw new IOException("Invalid height zero run");
                }
                Arrays.fill(heights, hOff + i, hOff + i + run, prev);
                i += run;
            } else {
                int zigzag = in.readVarIntAfter(first);
                int diff = (zigzag >>> 1) ^ -(zigzag & 1);
                prev = (short) (prev + diff);
                heights[hOff + i] = prev;
                i++;
            }
        }
    }

    /** Reads what {@link SurfaceData#writeBlockLayer} wrote: a word palette, then its indices. */
    private static void readBlockLayer(MapBytes in, int[] words, int off) throws IOException {
        int size = in.readVarInt();
        if (size < 0 || size > SurfaceData.COLUMNS) {
            throw new IOException("Invalid block palette size: " + size);
        }
        if (size == 0) {
            Arrays.fill(words, off, off + SurfaceData.COLUMNS, 0);
            return;
        }
        int[] palette = new int[size];
        for (int i = 0; i < size; i++) palette[i] = in.readInt();
        if (size == 1) {
            Arrays.fill(words, off, off + SurfaceData.COLUMNS, palette[0]);
            return;
        }
        int bits = 32 - Integer.numberOfLeadingZeros(size - 1);
        int mask = (1 << bits) - 1;
        int acc = 0;
        int accBits = 0;
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            while (accBits < bits) {
                acc |= in.readUnsignedByte() << accBits;
                accBits += 8;
            }
            int p = acc & mask;
            acc >>>= bits;
            accBits -= bits;
            if (p >= size) throw new IOException("Block palette index out of range");
            words[off + i] = palette[p];
        }
    }

    private static int paletteWord(int[] palette, int index) throws IOException {
        if (index < 0 || index >= palette.length) {
            throw new IOException("Invalid block palette index: " + index);
        }
        return palette[index];
    }

    /** Atomically writes a 512×512 ARGB downsampled LOD tile with the default palette. */
    public static void writeLodFile(Path path, int level, int tx, int tz, int[] argb)
            throws IOException {
        writeLodFile(path, level, tx, tz, argb, SurfaceData.MAP_COLORS.signature());
    }

    /**
     * Atomically writes a 512×512 ARGB downsampled LOD tile to a {@code .ulod} file, tagged with
     * the {@link SurfaceData.Colorizer#signature()} that produced its colors: its header, its alpha
     * plane deflated after its length, its colors as a JPEG ({@link LodImages}) of the blocks drawn
     * after its length and where it starts (in blocks of 8 pixels), or none when nothing is drawn,
     * then a CRC-32 of all of that.
     */
    public static void writeLodFile(
            Path path, int level, int tx, int tz, int[] argb, int colorSignature)
            throws IOException {
        byte[] alpha = LodImages.deflateAlpha(argb);
        int[] blocks = LodImages.drawnBlocks(argb);
        byte[] jpeg =
                blocks == null
                        ? new byte[0]
                        : LodImages.encodeJpeg(
                                LodImages.bleed(argb),
                                blocks[0],
                                blocks[1],
                                blocks[2] - blocks[0],
                                blocks[3] - blocks[1]);
        MapBytes.Sink out = new MapBytes.Sink(LOD_HEADER_BYTES + 14 + alpha.length + jpeg.length);
        out.writeInt(LOD_MAGIC);
        out.writeInt(LOD_VERSION);
        out.writeByte(level);
        out.writeInt(tx);
        out.writeInt(tz);
        out.writeInt(colorSignature);
        out.writeInt(alpha.length);
        out.writeBytes(alpha, 0, alpha.length);
        out.writeInt(jpeg.length);
        if (blocks != null) {
            out.writeByte(blocks[0] >> 3);
            out.writeByte(blocks[1] >> 3);
        }
        out.writeBytes(jpeg, 0, jpeg.length);
        CRC32 crc = new CRC32();
        crc.update(out.array(), 0, out.size());
        out.writeInt((int) crc.getValue());
        AtomicFiles.writeUnsynced(
                path, "lod-", ".ulod.tmp", raw -> raw.write(out.array(), 0, out.size()));
    }

    /** Thrown when a LOD tile was drawn with another palette, or by another version. */
    public static final class StaleLodException extends IOException {
        StaleLodException() {
            super("LOD tile was drawn with another palette or version");
        }
    }

    /** Reads a 512×512 ARGB {@code .ulod} tile drawn with the default palette. */
    public static int[] readLodFile(Path path, int expectedLevel, int expectedTx, int expectedTz)
            throws IOException {
        return readLodFile(
                path, expectedLevel, expectedTx, expectedTz, SurfaceData.MAP_COLORS.signature());
    }

    /**
     * Reads a 512×512 ARGB {@code .ulod} tile from disk. Its alpha is exactly as written, and its
     * colors as near as the JPEG keeps them.
     *
     * @throws StaleLodException if it was drawn with another palette or by another version
     */
    public static int[] readLodFile(
            Path path, int expectedLevel, int expectedTx, int expectedTz, int colorSignature)
            throws IOException {
        if (Files.size(path) > MAX_LOD_FILE_BYTES) {
            throw new IOException("LOD file is too large");
        }
        byte[] data = Files.readAllBytes(path);
        // Versions before these JPEG images saved the raw image compressed with GZIP.
        if (data.length >= 2 && (data[0] & 0xFF) == 0x1F && (data[1] & 0xFF) == 0x8B) {
            throw new StaleLodException();
        }
        MapBytes in = new MapBytes(data, 0, data.length);
        int magic = in.readInt();
        int ver = in.readInt();
        int level = in.readUnsignedByte();
        int tx = in.readInt();
        int tz = in.readInt();
        if (magic != LOD_MAGIC || level != expectedLevel || tx != expectedTx || tz != expectedTz) {
            throw new IOException("Invalid LOD tile header");
        }
        // Drawn by another version: redrawn like one drawn with another palette.
        if (ver != LOD_VERSION || in.readInt() != colorSignature) {
            throw new StaleLodException();
        }
        if (data.length < LOD_HEADER_BYTES + 12) throw new IOException("Truncated LOD tile");
        CRC32 crc = new CRC32();
        crc.update(data, 0, data.length - 4);
        if ((int) crc.getValue() != new MapBytes(data, data.length - 4, data.length).readInt()) {
            throw new IOException("LOD tile checksum mismatch");
        }
        int alphaLength = in.readInt();
        int alphaAt = in.position();
        in.slice(alphaLength);
        byte[] alpha = LodImages.inflateAlpha(data, alphaAt, alphaLength);
        int jpegLength = in.readInt();
        int x0 = jpegLength == 0 ? 0 : in.readUnsignedByte() << 3;
        int y0 = jpegLength == 0 ? 0 : in.readUnsignedByte() << 3;
        int jpegAt = in.position();
        in.slice(jpegLength);
        in.readInt(); // the checksum, checked above
        in.requireEnd();
        int[] argb = new int[TILE_PIXELS * TILE_PIXELS];
        if (jpegLength == 0) {
            for (int i = 0; i < argb.length; i++) {
                if (alpha[i] != 0) throw new IOException("LOD tile has no colors");
            }
            return argb;
        }
        LodImages.decodeJpeg(data, jpegAt, jpegLength, argb, x0, y0);
        for (int i = 0; i < argb.length; i++) {
            int a = alpha[i] & 0xFF;
            argb[i] = a == 0 ? 0 : a << 24 | argb[i];
        }
        return argb;
    }
}
