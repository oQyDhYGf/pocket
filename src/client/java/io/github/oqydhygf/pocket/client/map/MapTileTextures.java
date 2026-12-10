package io.github.oqydhygf.pocket.client.map;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import io.github.oqydhygf.pocket.map.TileRelief;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * LRU cache of GPU textures for 2D map tiles across all LOD levels.
 *
 * <p>Uses direct {@link GpuTexture}s backed by one shared 512×512 staging {@link NativeImage} and
 * one shared 16×16 chunk staging {@link NativeImage}, halving memory compared to per-tile {@code
 * DynamicTexture}s and uploading only dirty 16×16 chunk sub-rectangles (1 KiB) on live block edits
 * instead of the entire 1 MiB tile texture.
 *
 * <p>Frame safety: textures used during the current or previous frame are never closed until a
 * later frame. The cache grows past its base cap when one screenful needs more tiles, and shrinks
 * back in {@link #beginFrame} as soon as those tiles leave the screen.
 */
public final class MapTileTextures {
    // Bounds of the base texture cap, which follows the 2D map cache size.
    private static final int MIN_BASE_TEXTURES = 16;
    private static final int MAX_BASE_TEXTURES = 48;
    private static final int MAX_NEW_UPLOADS_PER_FRAME = 4;
    private static final int MAX_PARTIAL_CHUNKS_BEFORE_FULL = 192;
    // The eight tiles around a tile, as (dx, dz) pairs. Its edge chunks shade against them.
    private static final int[] AROUND = {-1, -1, 0, -1, 1, -1, -1, 0, 1, 0, -1, 1, 0, 1, 1, 1};

    private static final class Entry {
        final GpuTexture texture;
        final GpuTextureView view;
        boolean initialized;
        long lastUsedFrame;
        // The revision of the tile's content drawn (MapTileStore#revision): reading the tile
        // again leaves it, so its image stays valid however often the tile leaves RAM.
        long revision;
        // The edge revisions of the level-0 tiles around that its edges were shaded against, 0
        // for those that were not in RAM.
        final long[] aroundEdges = new long[8];
        // Palette the level-0 image was drawn with; a new palette redraws it.
        int colorSignature;

        Entry(GpuTexture texture, GpuTextureView view) {
            this.texture = texture;
            this.view = view;
        }

        void close() {
            if (!view.isClosed()) view.close();
            if (!texture.isClosed()) texture.close();
        }
    }

    private final LinkedHashMap<MapTileStore.TileKey, Entry> cache =
            new LinkedHashMap<>(64, 0.75f, true);
    private final long[] dirtyMaskScratch = new long[16];
    private final int[] chunkPixelsScratch = new int[SurfaceData.COLUMNS];
    private final short[] surfaceWindow = new short[SurfaceData.WINDOW_CELLS];
    private final short[] floorWindow = new short[SurfaceData.WINDOW_CELLS];
    private final TileRelief relief = new TileRelief();
    private NativeImage fullStaging;
    private NativeImage chunkStaging;
    private int baseCapacity = MAX_BASE_TEXTURES;
    private int newUploadsThisFrame;
    private long frame;
    private int usedThisFrame;
    private int peakUsedPerFrame;

    /**
     * Forces every level-0 texture to be redrawn (new palette or resource pack). Coarser levels
     * keep their image until the store hands over redrawn LOD tiles.
     */
    public void invalidateAll() {
        for (Entry entry : cache.values()) entry.colorSignature = 0;
    }

    /** Scales the soft GPU texture count with the configured 2D map cache size. */
    public void setTargetBudgetBytes(long surfaceCacheBytes) {
        // Each GPU texture is 1 MiB: one per MiB of cache, from 16 up to 48 kept off screen
        // (capacity() still grows to fit one screenful).
        baseCapacity =
                Math.clamp(
                        surfaceCacheBytes / (1024L * 1024L), MIN_BASE_TEXTURES, MAX_BASE_TEXTURES);
    }

    /** Current soft capacity: base cap or one recent screenful plus slack. */
    public int capacity() {
        return Math.max(baseCapacity, peakUsedPerFrame + 8);
    }

    public void beginFrame() {
        frame++;
        newUploadsThisFrame = 0;
        // Decay the screenful estimate slowly so zooming back in releases excess GPU textures.
        peakUsedPerFrame = Math.max(usedThisFrame, peakUsedPerFrame - 1);
        usedThisFrame = 0;
        evictIfNeeded();
    }

    private void markUsed(Entry entry) {
        if (entry.lastUsedFrame != frame) {
            entry.lastUsedFrame = frame;
            usedThisFrame++;
            if (usedThisFrame > peakUsedPerFrame) peakUsedPerFrame = usedThisFrame;
        }
    }

    /**
     * Returns an already-uploaded GPU texture without uploading new data (coarse fallback, or the
     * last uploaded image of a tile that is momentarily not resident in RAM).
     */
    public GpuTextureView peekTextureView(MapTileStore.TileKey key) {
        Entry entry = cache.get(key);
        if (entry == null || !entry.initialized || entry.view.isClosed()) return null;
        markUsed(entry);
        return entry.view;
    }

    /**
     * Returns a texture already drawn from what its tile holds now (its {@link
     * MapTileStore#revision}, the palette, and the edges of the tiles around it in RAM), or {@code
     * null}. Such a texture is drawn as it is: its tile need not be in RAM, read or drawn again.
     */
    public @Nullable GpuTextureView cleanView(MapTileStore store, MapTileStore.TileKey key) {
        Entry entry = cache.get(key);
        if (entry == null || !entry.initialized || entry.view.isClosed()) return null;
        if (entry.revision != store.revision(key)) return null;
        if (key.level() == 0
                && (entry.colorSignature != SurfaceData.colorizer().signature()
                        || changedAround(store, key, entry) != 0)) {
            return null;
        }
        markUsed(entry);
        return entry.view;
    }

    /**
     * Which of the tiles around a level-0 tile (bits in {@link #AROUND} order) changed their edges
     * since its texture was shaded against them. Only tiles in RAM count: the others cannot be
     * shaded against anyway.
     */
    private static int changedAround(MapTileStore store, MapTileStore.TileKey key, Entry entry) {
        int changed = 0;
        for (int k = 0; k < 8; k++) {
            int tx = key.tx() + AROUND[k * 2];
            int tz = key.tz() + AROUND[k * 2 + 1];
            if (store.peekLoadedTile(key.dimension(), tx, tz) == null) continue;
            if (store.edgeRevision(key.dimension(), tx, tz) != entry.aroundEdges[k]) {
                changed |= 1 << k;
            }
        }
        return changed;
    }

    /**
     * Returns the GPU texture for a level-0 {@link MapTile}, drawing what changed since it was last
     * drawn: the chunks that changed, the edges facing tiles around it (in RAM, whose heights shade
     * its edge chunks so tile edges match) that changed or loaded, or all of it.
     */
    public GpuTextureView textureForLevel0(
            MapTileStore store, MapTileStore.TileKey key, MapTile tile) {
        Entry entry = obtain(key, "l0");
        if (entry == null) return null;
        int signature = SurfaceData.colorizer().signature();
        long revision = store.revision(key);
        boolean isNew = !entry.initialized;
        boolean sameLook = !isNew && entry.colorSignature == signature;
        int changedAround = sameLook ? changedAround(store, key, entry) : 0;
        if (sameLook && entry.revision == revision && changedAround == 0) {
            // Read again, the tile holds what its texture shows: there is nothing to draw.
            if (tile.isTextureDirtyAll()) tile.consumeDirtyTextureMask(dirtyMaskScratch);
            markUsed(entry);
            return entry.view;
        }
        // What changed is known chunk by chunk, unless the tile was just read and changed since.
        boolean full = !sameLook || (entry.revision != revision && tile.isTextureDirtyAll());
        if (full && newUploadsThisFrame >= MAX_NEW_UPLOADS_PER_FRAME) {
            // Redraws are spread over frames; the previous image stays meanwhile.
            if (isNew) return null;
            markUsed(entry);
            return entry.view;
        }
        Arrays.fill(dirtyMaskScratch, 0L);
        tile.consumeDirtyTextureMask(dirtyMaskScratch);
        if (entry.revision == revision) Arrays.fill(dirtyMaskScratch, 0L);
        if (!full && changedAround != 0) markEdges(changedAround, dirtyMaskScratch);
        int dirtyChunks = full ? MapTile.CHUNKS_PER_TILE : countBits(dirtyMaskScratch);
        MapTile.Tiles around = (tx, tz) -> store.peekLoadedTile(key.dimension(), tx, tz);
        if (full || dirtyChunks >= MAX_PARTIAL_CHUNKS_BEFORE_FULL) {
            NativeImage staging = ensureFullStaging();
            writeFullTileToImage(tile, around, staging);
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(entry.texture, staging);
        } else if (dirtyChunks > 0) {
            uploadDirtyChunks(tile, around, dirtyMaskScratch, entry.texture);
        }
        entry.colorSignature = signature;
        entry.revision = revision;
        for (int k = 0; k < 8; k++) {
            int tx = key.tx() + AROUND[k * 2];
            int tz = key.tz() + AROUND[k * 2 + 1];
            entry.aroundEdges[k] =
                    store.peekLoadedTile(key.dimension(), tx, tz) == null
                            ? 0L
                            : store.edgeRevision(key.dimension(), tx, tz);
        }
        entry.initialized = true;
        if (full) newUploadsThisFrame++;
        markUsed(entry);
        return entry.view;
    }

    /**
     * Returns the GPU texture for a downsampled {@link MapTileStore.LodTile}, uploading only when
     * newly created or redrawn since (its {@link MapTileStore#revision}).
     */
    public GpuTextureView textureForLod(
            MapTileStore store, MapTileStore.TileKey key, MapTileStore.LodTile lod) {
        Entry entry = obtain(key, "l" + key.level());
        if (entry == null) return null;
        long revision = store.revision(key);
        if (!entry.initialized || entry.revision != revision) {
            boolean isNew = !entry.initialized;
            if (isNew && newUploadsThisFrame >= MAX_NEW_UPLOADS_PER_FRAME) return null;
            NativeImage staging = ensureFullStaging();
            int[] argb = lod.argb;
            for (int y = 0; y < MapTile.TILE_PIXELS; y++) {
                int row = y * MapTile.TILE_PIXELS;
                for (int x = 0; x < MapTile.TILE_PIXELS; x++) {
                    staging.setPixel(x, y, argb[row + x]);
                }
            }
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(entry.texture, staging);
            entry.revision = revision;
            entry.initialized = true;
            if (isNew) newUploadsThisFrame++;
        }
        markUsed(entry);
        return entry.view;
    }

    private Entry obtain(MapTileStore.TileKey key, String label) {
        Entry entry = cache.get(key);
        if (entry != null) return entry;
        if (newUploadsThisFrame >= MAX_NEW_UPLOADS_PER_FRAME) return null;
        GpuDevice device = RenderSystem.getDevice();
        GpuTexture texture =
                device.createTexture(
                        () -> "pocket map " + label + " " + key.tx() + "," + key.tz(),
                        GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                        GpuFormat.RGBA8_UNORM,
                        MapTile.TILE_PIXELS,
                        MapTile.TILE_PIXELS,
                        1,
                        1);
        GpuTextureView view = device.createTextureView(texture);
        entry = new Entry(texture, view);
        cache.put(key, entry);
        // Count the new entry as used before evicting, or it is the first candidate and the
        // caller would write to a closed texture.
        markUsed(entry);
        evictIfNeeded();
        return entry;
    }

    private NativeImage ensureFullStaging() {
        if (fullStaging == null) {
            fullStaging = new NativeImage(MapTile.TILE_PIXELS, MapTile.TILE_PIXELS, false);
        }
        return fullStaging;
    }

    private NativeImage ensureChunkStaging() {
        if (chunkStaging == null) {
            chunkStaging = new NativeImage(SurfaceData.CHUNK_SIDE, SurfaceData.CHUNK_SIDE, false);
        }
        return chunkStaging;
    }

    public void closeAll() {
        for (Entry entry : cache.values()) {
            entry.close();
        }
        cache.clear();
        if (fullStaging != null) {
            fullStaging.close();
            fullStaging = null;
        }
        if (chunkStaging != null) {
            chunkStaging.close();
            chunkStaging = null;
        }
        peakUsedPerFrame = 0;
        usedThisFrame = 0;
    }

    private void evictIfNeeded() {
        int capacity = capacity();
        if (cache.size() <= capacity) return;
        Iterator<Map.Entry<MapTileStore.TileKey, Entry>> it = cache.entrySet().iterator();
        while (cache.size() > capacity && it.hasNext()) {
            Entry candidate = it.next().getValue();
            // Keep textures used this or last frame alive so queued GPU draws never read closed
            // textures.
            if (candidate.lastUsedFrame >= frame - 1) continue;
            it.remove();
            candidate.close();
        }
    }

    /** Marks the edge chunks facing each tile around whose bit is set in {@code sides}. */
    private static void markEdges(int sides, long[] mask16) {
        for (int k = 0; k < 8; k++) {
            if ((sides & (1 << k)) == 0) continue;
            int dx = AROUND[k * 2];
            int dz = AROUND[k * 2 + 1];
            for (int i = 0; i < MapTile.TILE_CHUNKS; i++) {
                int lcx = dx < 0 ? 0 : dx > 0 ? MapTile.TILE_MASK : i;
                int lcz = dz < 0 ? 0 : dz > 0 ? MapTile.TILE_MASK : i;
                int localIdx = (lcz << MapTile.TILE_SHIFT) | lcx;
                mask16[localIdx >>> 6] |= 1L << (localIdx & 63);
                if (dx != 0 && dz != 0) break; // a corner is one chunk
            }
        }
    }

    private static int countBits(long[] mask16) {
        int total = 0;
        for (long word : mask16) total += Long.bitCount(word);
        return total;
    }

    private void writeFullTileToImage(MapTile tile, MapTile.Tiles around, NativeImage image) {
        // Each column's relief once for the whole tile, rather than once per chunk it borders.
        relief.fill(tile, around);
        for (int localIdx = 0; localIdx < MapTile.CHUNKS_PER_TILE; localIdx++) {
            int lcx = localIdx & MapTile.TILE_MASK;
            int lcz = localIdx >>> MapTile.TILE_SHIFT;
            if (tile.status(localIdx) == SurfaceData.STATUS_PRESENT) {
                relief.windows(localIdx, surfaceWindow, floorWindow);
            }
            writeOneChunkToImage(tile, localIdx, image, lcx << 4, lcz << 4);
        }
    }

    private void uploadDirtyChunks(
            MapTile tile, MapTile.Tiles around, long[] mask16, GpuTexture texture) {
        NativeImage staging = ensureChunkStaging();
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        for (int word = 0; word < 16; word++) {
            long bits = mask16[word];
            while (bits != 0L) {
                int bit = Long.numberOfTrailingZeros(bits);
                bits &= bits - 1;
                int localIdx = (word << 6) | bit;
                int dstX = (localIdx & MapTile.TILE_MASK) << 4;
                int dstY = (localIdx >>> MapTile.TILE_SHIFT) << 4;
                if (tile.status(localIdx) == SurfaceData.STATUS_PRESENT) {
                    tile.reliefWindows(localIdx, around, surfaceWindow, floorWindow);
                }
                writeOneChunkToImage(tile, localIdx, staging, 0, 0);
                encoder.writeToTexture(texture, staging, 0, 0, dstX, dstY);
            }
        }
    }

    /** Draws one chunk, shaded by the relief windows already filled for it. */
    private void writeOneChunkToImage(
            MapTile tile, int localIdx, NativeImage image, int imgX, int imgY) {
        int lcx = localIdx & MapTile.TILE_MASK;
        int lcz = localIdx >>> MapTile.TILE_SHIFT;
        byte status = tile.status(localIdx);
        if (status != SurfaceData.STATUS_PRESENT) {
            for (int lz = 0; lz < SurfaceData.CHUNK_SIDE; lz++) {
                for (int lx = 0; lx < SurfaceData.CHUNK_SIDE; lx++) {
                    image.setPixel(imgX + lx, imgY + lz, 0);
                }
            }
            return;
        }
        int off = tile.chunkDataOffset(localIdx);
        SurfaceData.rasterizeChunkArgb(
                tile.colorsArray(),
                off,
                tile.blocksArray(),
                tile.columnsArray(),
                off,
                tile.layersOf(localIdx),
                surfaceWindow,
                floorWindow,
                chunkPixelsScratch,
                0,
                0,
                SurfaceData.CHUNK_SIDE,
                ((tile.tileX << MapTile.TILE_SHIFT) + lcx) << 4,
                ((tile.tileZ << MapTile.TILE_SHIFT) + lcz) << 4);
        for (int lz = 0; lz < SurfaceData.CHUNK_SIDE; lz++) {
            int row = lz << 4;
            for (int lx = 0; lx < SurfaceData.CHUNK_SIDE; lx++) {
                image.setPixel(imgX + lx, imgY + lz, chunkPixelsScratch[row + lx]);
            }
        }
    }
}
