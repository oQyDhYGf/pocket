package io.github.oqydhygf.pocket.map;

import io.github.oqydhygf.pocket.AtomicFiles;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.jspecify.annotations.Nullable;

/**
 * One 32×32 chunk (512×512 block) surface tile stored purely in primitive arrays.
 *
 * <p>Chunk payload arrays grow lazily in a flat slot pool (16 → 64 → 256 → 512 → 1024 slots) so
 * sparsely explored tiles consume only a few kilobytes while full tiles stay contiguous and
 * allocation-free per block.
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
     * <p>Older layouts, still read: 1 (Pocket 1.0.0, format 1), with no light beside the floor
     * depths, read as unlit; and 5 (format 5), today's layout without the format field.
     */
    private static final int FILE_LAYOUT = 6;

    private static final int LAYOUT_1 = 1;
    private static final int LAYOUT_5 = 5;
    private static final int LOD_MAGIC = 0x554C4F44; // "ULOD"
    // Zoomed-out images are redrawn when their data is sampled or drawn differently.
    static final int LOD_VERSION = (SurfaceData.FORMAT << 8) | SurfaceData.DRAWING;
    private static final AtomicLong NEXT_ID = new AtomicLong();
    private static final int BASE_OVERHEAD_BYTES = 20_480; // fixed metadata arrays

    public final int tileX;
    public final int tileZ;

    private final byte[] status = new byte[CHUNKS_PER_TILE];
    private final short[] slots = new short[CHUNKS_PER_TILE];
    private final long[] hashes = new long[CHUNKS_PER_TILE];
    private final long[] stamps = new long[CHUNKS_PER_TILE];
    private byte[] colors = new byte[0];
    private short[] heights = new short[0];
    private int[] blocks = new int[0];
    private int[] floors = new int[0];
    private int slotCount;
    private int presentCount;
    private final long id = NEXT_ID.incrementAndGet();
    private int version = 1;
    private int edgeVersion = 1;
    private final long[] dirtyTextureChunks = new long[16];
    private boolean fullTextureDirty = true;
    private boolean dirtyDisk;
    private boolean dirtyLod;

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

    public long hash(int localIdx) {
        return hashes[localIdx];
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

    public boolean isDirtyLod() {
        return dirtyLod;
    }

    public void clearDirtyLod() {
        dirtyLod = false;
    }

    /** Approximate heap usage in bytes for bounded LRU accounting. */
    public int estimatedBytes() {
        return BASE_OVERHEAD_BYTES
                + colors.length
                + (heights.length << 1)
                + (blocks.length << 2)
                + (floors.length << 2);
    }

    public byte[] colorsArray() {
        return colors;
    }

    public short[] heightsArray() {
        return heights;
    }

    /** Block words ({@link SurfaceData#packBlock}) parallel to {@link #colorsArray()}. */
    public int[] blocksArray() {
        return blocks;
    }

    /**
     * Floor words ({@link SurfaceData#packFloor}, with each column's light) parallel to {@link
     * #colorsArray()}.
     */
    public int[] floorsArray() {
        return floors;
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
        return blocks[slot * SurfaceData.COLUMNS + ((localBlockZ << 4) | localBlockX)];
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
                localIdx, srcColors, colorOff, srcHeights, hOff, null, null, 0, stamp, markDirty);
    }

    /**
     * Inserts or updates one chunk's surface data, including block and water floor words ({@code
     * null} for none).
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
            int @Nullable [] srcFloors,
            int blockOff,
            long stamp,
            boolean markDirty) {
        long newHash =
                SurfaceData.hashCanonical(
                        srcColors, colorOff, srcHeights, hOff, srcBlocks, srcFloors, blockOff);
        byte oldStatus = status[localIdx];
        if (oldStatus == SurfaceData.STATUS_PRESENT && hashes[localIdx] == newHash) {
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
                    && wordsEqual(blocks, off, srcBlocks, blockOff)
                    && wordsEqual(floors, off, srcFloors, blockOff)) {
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
        copyWords(srcBlocks, blockOff, blocks, off);
        copyWords(srcFloors, blockOff, floors, off);
        if (oldStatus != SurfaceData.STATUS_PRESENT) presentCount++;
        status[localIdx] = SurfaceData.STATUS_PRESENT;
        hashes[localIdx] = newHash;
        stamps[localIdx] = stamp;
        markChunkVisuallyDirty(localIdx);
        if (markDirty) {
            dirtyDisk = true;
            dirtyLod = true;
        }
        return true;
    }

    private static void copyWords(int @Nullable [] src, int srcOff, int[] dst, int dstOff) {
        if (src == null) {
            Arrays.fill(dst, dstOff, dstOff + SurfaceData.COLUMNS, 0);
        } else {
            System.arraycopy(src, srcOff, dst, dstOff, SurfaceData.COLUMNS);
        }
    }

    private static boolean wordsEqual(int[] words, int off, int @Nullable [] src, int srcOff) {
        if (src != null) {
            return Arrays.equals(
                    words,
                    off,
                    off + SurfaceData.COLUMNS,
                    src,
                    srcOff,
                    srcOff + SurfaceData.COLUMNS);
        }
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            if (words[off + i] != 0) return false;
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
        hashes[localIdx] = 0;
        stamps[localIdx] = 0;
        markChunkVisuallyDirty(localIdx);
        if (markDirty) {
            dirtyDisk = true;
            dirtyLod = true;
        }
        return true;
    }

    /**
     * Recomputes hash and marks dirty after an in-place column update on a loaded chunk. Clears any
     * previous server stamp because the chunk has local live modifications.
     */
    public void commitInPlaceChange(int localIdx) {
        int off = slots[localIdx] * SurfaceData.COLUMNS;
        hashes[localIdx] =
                SurfaceData.hashCanonical(colors, off, heights, off, blocks, floors, off);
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
        // The chunks around shade their edges against this one's heights.
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int x = lcx + dx;
                int z = lcz + dz;
                if ((dx | dz) == 0 || x < 0 || x > TILE_MASK || z < 0 || z > TILE_MASK) continue;
                int near = (z << TILE_SHIFT) | x;
                if (status[near] == SurfaceData.STATUS_PRESENT) {
                    dirtyTextureChunks[near >>> 6] |= 1L << (near & 63);
                }
            }
        }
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
            blocks = Arrays.copyOf(blocks, nextCap * SurfaceData.COLUMNS);
            floors = Arrays.copyOf(floors, nextCap * SurfaceData.COLUMNS);
        }
        slot = slotCount++;
        slots[localIdx] = (short) slot;
        return slot;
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
                int off = tile.chunkDataOffset(((z & TILE_MASK) << TILE_SHIFT) | (x & TILE_MASK));
                if (off < 0) continue;
                SurfaceData.copyIntoWindows(
                        tile.heights, off, tile.blocks, tile.floors, off, dx, dz, surface, floor);
            }
        }
    }

    /** Rasterizes a detached snapshot into a 512×512 ARGB array off-thread. */
    public static void rasterizeSnapshotArgb(Snapshot snap, int[] dstArgb) {
        Arrays.fill(dstArgb, 0);
        // Local index -> snapshot slot, to shade each chunk against the chunks around it.
        short[] idxToPos = new short[CHUNKS_PER_TILE];
        Arrays.fill(idxToPos, (short) -1);
        for (int i = 0; i < snap.presentIndices.length; i++) {
            idxToPos[snap.presentIndices[i] & 0xFFFF] = (short) i;
        }
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        for (int i = 0; i < snap.presentIndices.length; i++) {
            int localIdx = snap.presentIndices[i] & 0xFFFF;
            int lcx = localIdx & TILE_MASK;
            int lcz = localIdx >>> TILE_SHIFT;
            int off = i * SurfaceData.COLUMNS;
            Arrays.fill(surface, SurfaceData.NO_HEIGHT);
            Arrays.fill(floor, SurfaceData.NO_HEIGHT);
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int x = lcx + dx;
                    int z = lcz + dz;
                    if (x < 0 || x > TILE_MASK || z < 0 || z > TILE_MASK) continue;
                    int pos = idxToPos[(z << TILE_SHIFT) | x];
                    if (pos < 0) continue;
                    int o = pos * SurfaceData.COLUMNS;
                    SurfaceData.copyIntoWindows(
                            snap.heights, o, snap.blocks, snap.floors, o, dx, dz, surface, floor);
                }
            }
            SurfaceData.rasterizeChunkArgb(
                    snap.colors,
                    off,
                    snap.blocks,
                    snap.floors,
                    off,
                    surface,
                    floor,
                    dstArgb,
                    lcx << 4,
                    lcz << 4,
                    TILE_PIXELS,
                    ((snap.tileX << TILE_SHIFT) + lcx) << 4,
                    ((snap.tileZ << TILE_SHIFT) + lcz) << 4);
        }
    }

    /** Reconstructs a {@link MapTile} in memory from a detached {@link Snapshot}. */
    public static MapTile fromSnapshot(Snapshot snap) {
        MapTile tile = new MapTile(snap.tileX, snap.tileZ);
        int present = snap.presentIndices.length;
        if (present > 0) {
            tile.colors = snap.colors.clone();
            tile.heights = snap.heights.clone();
            tile.blocks = snap.blocks.clone();
            tile.floors = snap.floors.clone();
            tile.slotCount = present;
            for (int i = 0; i < present; i++) {
                int localIdx = snap.presentIndices[i] & 0xFFFF;
                int off = i * SurfaceData.COLUMNS;
                tile.slots[localIdx] = (short) i;
                tile.status[localIdx] = SurfaceData.STATUS_PRESENT;
                tile.stamps[localIdx] = snap.presentStamps[i];
                tile.hashes[localIdx] =
                        SurfaceData.hashCanonical(
                                tile.colors, off, tile.heights, off, tile.blocks, tile.floors, off);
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
        int[] snapFloors = new int[count * SurfaceData.COLUMNS];
        int p = 0;
        for (int i = 0; i < CHUNKS_PER_TILE; i++) {
            if (status[i] == SurfaceData.STATUS_PRESENT) {
                int srcOff = slots[i] * SurfaceData.COLUMNS;
                int dstOff = p * SurfaceData.COLUMNS;
                presentIndices[p] = (short) i;
                presentStamps[p] = stamps[i];
                System.arraycopy(colors, srcOff, snapColors, dstOff, SurfaceData.COLUMNS);
                System.arraycopy(heights, srcOff, snapHeights, dstOff, SurfaceData.COLUMNS);
                System.arraycopy(blocks, srcOff, snapBlocks, dstOff, SurfaceData.COLUMNS);
                System.arraycopy(floors, srcOff, snapFloors, dstOff, SurfaceData.COLUMNS);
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
                snapFloors);
    }

    public record Snapshot(
            int tileX,
            int tileZ,
            short[] presentIndices,
            long[] presentStamps,
            byte[] colors,
            short[] heights,
            int[] blocks,
            int[] floors) {}

    /** Atomically writes a tile snapshot without biome names (tests and tools). */
    public static void writeFile(Path path, Snapshot snap) throws IOException {
        writeFile(path, snap, SurfaceNames.NO_BIOMES);
    }

    /**
     * Atomically writes a tile snapshot to a GZIP-compressed {@code .umap} file. Block words and
     * water floor blocks are stored through a per-file palette of block state and biome names, the
     * floors' depths and the columns' light beside them.
     */
    public static void writeFile(Path path, Snapshot snap, SurfaceNames.Biomes biomes)
            throws IOException {
        AtomicFiles.write(
                path,
                "tile-",
                ".umap.tmp",
                raw -> {
                    try (DataOutputStream out = gzipOut(raw, false)) {
                        out.writeInt(FILE_MAGIC);
                        out.writeInt(FILE_LAYOUT);
                        out.writeInt(SurfaceData.FORMAT);
                        out.writeInt(snap.tileX);
                        out.writeInt(snap.tileZ);
                        // Palette: file index (1-based) per distinct block word; 0 stays "unknown".
                        Int2IntOpenHashMap fileIndex = new Int2IntOpenHashMap();
                        IntArrayList paletteWords = new IntArrayList();
                        for (int word : snap.blocks) {
                            if (word != 0 && !fileIndex.containsKey(word)) {
                                paletteWords.add(word);
                                fileIndex.put(word, paletteWords.size());
                            }
                        }
                        for (int floor : snap.floors) {
                            int word = SurfaceData.packBlock(SurfaceData.floorState(floor), -1);
                            if (word != 0 && !fileIndex.containsKey(word)) {
                                paletteWords.add(word);
                                fileIndex.put(word, paletteWords.size());
                            }
                        }
                        out.writeInt(paletteWords.size());
                        for (int i = 0; i < paletteWords.size(); i++) {
                            int word = paletteWords.getInt(i);
                            out.writeUTF(SurfaceNames.stateName(SurfaceData.blockState(word)));
                            int biome = SurfaceData.blockBiome(word);
                            String biomeName = biome < 0 ? null : biomes.name(biome);
                            out.writeUTF(biomeName == null ? "" : biomeName);
                        }
                        int[] fileWords = new int[SurfaceData.COLUMNS];
                        int[] depthsAndLight = new int[SurfaceData.COLUMNS];
                        out.writeInt(snap.presentIndices.length);
                        for (int i = 0; i < snap.presentIndices.length; i++) {
                            out.writeShort(snap.presentIndices[i]);
                            out.writeLong(snap.presentStamps[i]);
                            int off = i * SurfaceData.COLUMNS;
                            SurfaceData.writeCompactChunk(out, snap.colors, off, snap.heights, off);
                            for (int c = 0; c < SurfaceData.COLUMNS; c++) {
                                int word = snap.blocks[off + c];
                                fileWords[c] = word == 0 ? 0 : fileIndex.get(word);
                            }
                            SurfaceData.writeBlockLayer(out, fileWords, 0);
                            for (int c = 0; c < SurfaceData.COLUMNS; c++) {
                                int floor = snap.floors[off + c];
                                int word = SurfaceData.packBlock(SurfaceData.floorState(floor), -1);
                                depthsAndLight[c] =
                                        SurfaceData.floorLight(floor) << 8
                                                | SurfaceData.floorDepth(floor);
                                fileWords[c] = word == 0 ? 0 : fileIndex.get(word);
                            }
                            SurfaceData.writeBlockLayer(out, depthsAndLight, 0);
                            SurfaceData.writeBlockLayer(out, fileWords, 0);
                        }
                    }
                });
    }

    /** Reads a compressed {@code .umap} tile file from disk without biome names. */
    public static MapTile readFile(Path path, int expectedTileX, int expectedTileZ)
            throws IOException {
        return readFile(path, expectedTileX, expectedTileZ, SurfaceNames.NO_BIOMES);
    }

    /** Reads a compressed {@code .umap} tile file from disk. */
    public static MapTile readFile(
            Path path, int expectedTileX, int expectedTileZ, SurfaceNames.Biomes biomes)
            throws IOException {
        try (DataInputStream in = gzipIn(path)) {
            int magic = in.readInt();
            int layout = in.readInt();
            if (magic != FILE_MAGIC
                    || (layout != FILE_LAYOUT && layout != LAYOUT_1 && layout != LAYOUT_5)) {
                throw new IOException("Unsupported map tile header");
            }
            // Layouts 1 and 5 named their format by their version.
            int format = layout == FILE_LAYOUT ? in.readInt() : layout;
            boolean resample = format != SurfaceData.FORMAT;
            int tx = in.readInt();
            int tz = in.readInt();
            if (tx != expectedTileX || tz != expectedTileZ) {
                throw new IOException("Mismatched tile coordinates in file");
            }
            int paletteSize = in.readInt();
            if (paletteSize < 0 || paletteSize > 2 * CHUNKS_PER_TILE * SurfaceData.COLUMNS) {
                throw new IOException("Invalid block palette size: " + paletteSize);
            }
            int[] palette = new int[paletteSize + 1];
            for (int i = 1; i <= paletteSize; i++) {
                String stateName = in.readUTF();
                String biomeName = in.readUTF();
                palette[i] =
                        SurfaceData.packBlock(
                                SurfaceNames.stateId(stateName),
                                biomeName.isEmpty() ? -1 : biomes.id(biomeName));
            }
            int present = in.readInt();
            if (present < 0 || present > CHUNKS_PER_TILE) {
                throw new IOException("Invalid chunk count in map tile: " + present);
            }
            MapTile tile = new MapTile(tx, tz);
            int[] depthsAndLight = new int[SurfaceData.COLUMNS];
            if (present > 0) {
                tile.colors = new byte[present * SurfaceData.COLUMNS];
                tile.heights = new short[present * SurfaceData.COLUMNS];
                tile.blocks = new int[present * SurfaceData.COLUMNS];
                tile.floors = new int[present * SurfaceData.COLUMNS];
                tile.slotCount = present;
            }
            for (int i = 0; i < present; i++) {
                int localIdx = in.readUnsignedShort();
                if (localIdx >= CHUNKS_PER_TILE || tile.status[localIdx] != 0) {
                    throw new IOException("Invalid or duplicate chunk index: " + localIdx);
                }
                long stamp = in.readLong();
                if (resample) stamp = 0L;
                int off = i * SurfaceData.COLUMNS;
                SurfaceData.readCompactChunk(in, tile.colors, off, tile.heights, off);
                SurfaceData.readBlockLayer(in, tile.blocks, off);
                for (int c = off; c < off + SurfaceData.COLUMNS; c++) {
                    tile.blocks[c] = paletteWord(palette, tile.blocks[c]);
                }
                SurfaceData.readBlockLayer(in, depthsAndLight, 0);
                SurfaceData.readBlockLayer(in, tile.floors, off);
                for (int c = 0; c < SurfaceData.COLUMNS; c++) {
                    int depth = depthsAndLight[c] & 0xFF;
                    int light = depthsAndLight[c] >>> 8;
                    if (depth > SurfaceData.MAX_FLOOR_DEPTH) {
                        throw new IOException("Invalid floor depth: " + depth);
                    }
                    if (light > SurfaceData.MAX_LIGHT) {
                        throw new IOException("Invalid block light: " + light);
                    }
                    int state = SurfaceData.blockState(paletteWord(palette, tile.floors[off + c]));
                    int floor = depth == 0 ? 0 : SurfaceData.packFloor(depth, state);
                    tile.floors[off + c] = SurfaceData.withLight(floor, light);
                }
                tile.slots[localIdx] = (short) i;
                tile.status[localIdx] = SurfaceData.STATUS_PRESENT;
                tile.stamps[localIdx] = stamp;
                tile.hashes[localIdx] =
                        SurfaceData.hashCanonical(
                                tile.colors, off, tile.heights, off, tile.blocks, tile.floors, off);
                tile.presentCount++;
            }
            requireEnd(in);
            tile.fullTextureDirty = true;
            return tile;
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
     * Atomically writes a 512×512 ARGB downsampled LOD tile to a compressed {@code .ulod} file,
     * tagged with the {@link SurfaceData.Colorizer#signature()} that produced its colors.
     */
    public static void writeLodFile(
            Path path, int level, int tx, int tz, int[] argb, int colorSignature)
            throws IOException {
        AtomicFiles.write(
                path,
                "lod-",
                ".ulod.tmp",
                raw -> {
                    try (DataOutputStream out = gzipOut(raw, true)) {
                        out.writeInt(LOD_MAGIC);
                        out.writeInt(LOD_VERSION);
                        out.writeByte(level);
                        out.writeInt(tx);
                        out.writeInt(tz);
                        out.writeInt(colorSignature);
                        byte[] rowBuf = new byte[TILE_PIXELS * 4];
                        for (int y = 0; y < TILE_PIXELS; y++) {
                            int base = y * TILE_PIXELS;
                            for (int x = 0; x < TILE_PIXELS; x++) {
                                int p = argb[base + x];
                                int o = x << 2;
                                rowBuf[o] = (byte) (p >>> 24);
                                rowBuf[o + 1] = (byte) (p >>> 16);
                                rowBuf[o + 2] = (byte) (p >>> 8);
                                rowBuf[o + 3] = (byte) p;
                            }
                            out.write(rowBuf);
                        }
                    }
                });
    }

    /** Thrown when a LOD tile was drawn with another palette, or by another version. */
    public static final class StaleLodException extends IOException {
        StaleLodException() {
            super("LOD tile was drawn with another palette or version");
        }
    }

    /** Reads a compressed 512×512 ARGB {@code .ulod} tile drawn with the default palette. */
    public static int[] readLodFile(Path path, int expectedLevel, int expectedTx, int expectedTz)
            throws IOException {
        return readLodFile(
                path, expectedLevel, expectedTx, expectedTz, SurfaceData.MAP_COLORS.signature());
    }

    /**
     * Reads a compressed 512×512 ARGB {@code .ulod} tile from disk.
     *
     * @throws StaleLodException if it was drawn with another palette or by another version
     */
    public static int[] readLodFile(
            Path path, int expectedLevel, int expectedTx, int expectedTz, int colorSignature)
            throws IOException {
        try (DataInputStream in = gzipIn(path)) {
            int magic = in.readInt();
            int ver = in.readInt();
            int level = in.readUnsignedByte();
            int tx = in.readInt();
            int tz = in.readInt();
            if (magic != LOD_MAGIC
                    || level != expectedLevel
                    || tx != expectedTx
                    || tz != expectedTz) {
                throw new IOException("Invalid LOD tile header");
            }
            // Drawn by another version: redrawn like one drawn with another palette.
            if (ver != LOD_VERSION || in.readInt() != colorSignature) {
                throw new StaleLodException();
            }
            int[] argb = new int[TILE_PIXELS * TILE_PIXELS];
            byte[] rowBuf = new byte[TILE_PIXELS * 4];
            for (int y = 0; y < TILE_PIXELS; y++) {
                in.readFully(rowBuf);
                int base = y * TILE_PIXELS;
                for (int x = 0; x < TILE_PIXELS; x++) {
                    int o = x << 2;
                    argb[base + x] =
                            ((rowBuf[o] & 0xFF) << 24)
                                    | ((rowBuf[o + 1] & 0xFF) << 16)
                                    | ((rowBuf[o + 2] & 0xFF) << 8)
                                    | (rowBuf[o + 3] & 0xFF);
                }
            }
            requireEnd(in);
            return argb;
        }
    }

    /** Reads to the end so the GZIP trailer's checksum is verified, rejecting trailing data. */
    private static void requireEnd(DataInputStream in) throws IOException {
        if (in.read() != -1) throw new IOException("Unexpected trailing map data");
    }

    private static DataInputStream gzipIn(Path path) throws IOException {
        InputStream file = Files.newInputStream(path);
        try {
            // GZIPInputStream reads the header now: a corrupt one must not leave the file open.
            return new DataInputStream(
                    new BufferedInputStream(
                            new GZIPInputStream(new BufferedInputStream(file, 8192), 8192), 8192));
        } catch (IOException | RuntimeException exception) {
            file.close();
            throw exception;
        }
    }

    private static DataOutputStream gzipOut(OutputStream raw, boolean fast) throws IOException {
        BufferedOutputStream buffered = new BufferedOutputStream(raw, 8192);
        GZIPOutputStream gzip =
                fast
                        ? new GZIPOutputStream(buffered, 8192) {
                            {
                                def.setLevel(Deflater.BEST_SPEED);
                            }
                        }
                        : new GZIPOutputStream(buffered, 8192);
        return new DataOutputStream(new BufferedOutputStream(gzip, 8192));
    }
}
