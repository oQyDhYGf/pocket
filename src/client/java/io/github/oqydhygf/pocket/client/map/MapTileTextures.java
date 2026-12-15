package io.github.oqydhygf.pocket.client.map;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import io.github.oqydhygf.pocket.map.TileRelief;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * LRU cache of GPU textures for 2D map tiles across all LOD levels.
 *
 * <p>Uses direct {@link GpuTexture}s backed by one shared 512×512 staging {@link NativeImage} and
 * one shared 16×16 chunk staging {@link NativeImage}, halving memory compared to per-tile {@code
 * DynamicTexture}s and uploading only dirty 16×16 chunk sub-rectangles (1 KiB) on live block edits
 * instead of the entire 1 MiB tile texture.
 *
 * <p>Whole level-0 tiles are drawn on worker threads ({@link #DRAW_THREADS}), from a snapshot of
 * the tile and the ring of relief around it taken on the render thread, into pixels ready to copy
 * into the staging image in one go: the render thread only copies and uploads them. The tile's
 * previous image stays on screen meanwhile.
 *
 * <p>Level-0 textures and those of the coarser levels are kept in two pools of their own, each with
 * its own share of the cache: panning a close view never drops the coarser images the map falls
 * back on, and zooming out never drops the close-up ones it returns to.
 *
 * <p>Frame safety: textures used during the current or previous frame are never closed until a
 * later frame. Each pool grows past its base cap when one screenful needs more tiles, and shrinks
 * back in {@link #beginFrame} as soon as those tiles leave the screen.
 */
public final class MapTileTextures {
    // Each pool keeps at least this many textures, whatever the 2D map cache size.
    private static final int MIN_POOL_TEXTURES = 8;
    // The pools: level 0, then the coarser levels together.
    private static final int FINE = 0;
    private static final int COARSE = 1;
    // Whole images copied to the GPU per frame: about a millisecond each.
    private static final int MAX_UPLOADS_PER_FRAME = 8;
    // More changed chunks than this are drawn as a whole tile, off the render thread.
    private static final int MAX_PARTIAL_CHUNKS_BEFORE_FULL = 48;
    // Whole tiles being drawn at once, each holding a snapshot of up to a few MiB.
    private static final int MAX_DRAWS_IN_FLIGHT = 8;
    private static final int DRAW_THREADS =
            Math.clamp(Runtime.getRuntime().availableProcessors() / 4, 1, 2);
    private static final int PIXELS = MapTile.TILE_PIXELS * MapTile.TILE_PIXELS;
    // The eight tiles around a tile, as (dx, dz) pairs. Its edge chunks shade against them.
    private static final int[] AROUND = {-1, -1, 0, -1, 1, -1, -1, 0, 1, 0, -1, 1, 0, 1, 1, 1};

    private static final ExecutorService DRAWERS =
            Executors.newFixedThreadPool(
                    DRAW_THREADS,
                    Thread.ofPlatform()
                            .daemon()
                            .priority(Thread.NORM_PRIORITY - 1)
                            .name("pocket-map-draw-", 0)
                            .factory());

    /** A whole level-0 tile being drawn off the render thread, and what it is drawn from. */
    private static final class Draw {
        final long revision;
        final int colorSignature;
        final long[] aroundEdges;
        final CompletableFuture<int[]> pixels;

        Draw(
                long revision,
                int colorSignature,
                long[] aroundEdges,
                CompletableFuture<int[]> pixels) {
            this.revision = revision;
            this.colorSignature = colorSignature;
            this.aroundEdges = aroundEdges;
            this.pixels = pixels;
        }
    }

    private static final class Entry {
        final GpuTexture texture;
        final GpuTextureView view;
        final int pool;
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
        // The whole tile being drawn for it, if any.
        @Nullable Draw draw;
        // Its last whole draw failed: left as it is until the tile changes, then drawn whole.
        boolean drawFailed;

        Entry(GpuTexture texture, GpuTextureView view, int pool) {
            this.texture = texture;
            this.view = view;
            this.pool = pool;
        }

        void close() {
            if (!view.isClosed()) view.close();
            if (!texture.isClosed()) texture.close();
        }
    }

    /** GPU texture creation and upload seam, overridden in unit tests without an OpenGL context. */
    interface Backend {
        GpuTextureView createTexture(String label);

        void uploadWhole(GpuTexture texture, int[] abgr);
    }

    private final @Nullable Backend backend;

    public MapTileTextures() {
        this(null);
    }

    MapTileTextures(@Nullable Backend backend) {
        this.backend = backend;
    }

    // Least recently used first, per pool.
    @SuppressWarnings("unchecked")
    private final LinkedHashMap<MapTileStore.TileKey, Entry>[] pools =
            new LinkedHashMap[] {
                new LinkedHashMap<>(64, 0.75f, true), new LinkedHashMap<>(64, 0.75f, true)
            };

    // Pixel buffers of finished draws, kept for the next ones.
    private final ConcurrentLinkedQueue<int[]> spareBuffers = new ConcurrentLinkedQueue<>();
    private final long[] dirtyMaskScratch = new long[16];
    private final long[] scratchMask = new long[16];
    private final int[] chunkPixelsScratch = new int[SurfaceData.COLUMNS];
    private final int[] chunkBlocksScratch = new int[SurfaceData.COLUMNS];
    private final int[] chunkColumnsScratch = new int[SurfaceData.COLUMNS];
    private final int[] abgrScratch = new int[PIXELS];
    private final short[] surfaceWindow = new short[SurfaceData.WINDOW_CELLS];
    private final short[] floorWindow = new short[SurfaceData.WINDOW_CELLS];
    private NativeImage fullStaging;
    private NativeImage chunkStaging;
    private final int[] baseCapacity = {40, 24};
    private int uploadsThisFrame;
    private int drawsInFlight;
    private boolean warnedDrawFailure;
    private long frame;
    private final int[] usedThisFrame = new int[2];
    private final int[] peakUsedPerFrame = new int[2];

    /**
     * Forces every level-0 texture to be redrawn (new palette or resource pack). Coarser levels
     * keep their image until the store hands over redrawn LOD tiles.
     */
    public void invalidateAll() {
        for (Entry entry : pools[FINE].values()) entry.colorSignature = 0;
    }

    /**
     * Scales the soft GPU texture count with the configured 2D map cache size: each texture is 1
     * MiB, so one per MiB of it, five eighths for level 0 and the rest for the coarser levels.
     */
    public void setTargetBudgetBytes(long surfaceCacheBytes) {
        int total = (int) Math.min(Integer.MAX_VALUE, surfaceCacheBytes / (1024L * 1024L));
        baseCapacity[FINE] = Math.max(MIN_POOL_TEXTURES, total * 5 / 8);
        baseCapacity[COARSE] = Math.max(MIN_POOL_TEXTURES, total - total * 5 / 8);
    }

    /** Current soft capacity of both pools (see {@link #capacity(int)}). */
    public int capacity() {
        return capacity(0) + capacity(1);
    }

    /**
     * Current soft capacity of the pool of {@code level}'s textures: its base cap, or one recent
     * screenful of them plus slack.
     */
    public int capacity(int level) {
        int pool = level == 0 ? FINE : COARSE;
        return Math.max(baseCapacity[pool], peakUsedPerFrame[pool] + 8);
    }

    private static int pool(MapTileStore.TileKey key) {
        return key.level() == 0 ? FINE : COARSE;
    }

    private LinkedHashMap<MapTileStore.TileKey, Entry> poolOf(MapTileStore.TileKey key) {
        return pools[pool(key)];
    }

    public void beginFrame() {
        frame++;
        uploadsThisFrame = 0;
        for (int pool = 0; pool < 2; pool++) {
            // Decay the screenful estimate slowly so zooming back in releases excess textures.
            peakUsedPerFrame[pool] = Math.max(usedThisFrame[pool], peakUsedPerFrame[pool] - 1);
            usedThisFrame[pool] = 0;
            evictIfNeeded(pool);
        }
        // A draw is otherwise taken up when its tile is next asked for: that of a tile the view
        // has left would keep its place among the draws in flight, and hold up the next ones.
        if (drawsInFlight > 0) {
            for (Entry entry : pools[FINE].values()) finishDraw(entry);
        }
    }

    private void markUsed(Entry entry) {
        if (entry.lastUsedFrame != frame) {
            entry.lastUsedFrame = frame;
            int pool = entry.pool;
            usedThisFrame[pool]++;
            if (usedThisFrame[pool] > peakUsedPerFrame[pool]) {
                peakUsedPerFrame[pool] = usedThisFrame[pool];
            }
        }
    }

    /** Whether whole tiles are being drawn off the render thread, to be uploaded. */
    public boolean isDrawing() {
        return drawsInFlight > 0;
    }

    /**
     * Returns an already-uploaded GPU texture without uploading new data (coarse fallback, or the
     * last uploaded image of a tile that is momentarily not resident in RAM).
     */
    public GpuTextureView peekTextureView(MapTileStore.TileKey key) {
        Entry entry = poolOf(key).get(key);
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
        Entry entry = poolOf(key).get(key);
        if (entry == null) return null;
        finishDraw(entry);
        if (entry.draw != null) markUsed(entry);
        if (!entry.initialized || entry.view.isClosed()) return null;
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

    /** The edge revisions of the tiles around a level-0 tile now, 0 for those not in RAM. */
    private static long[] aroundEdges(MapTileStore store, MapTileStore.TileKey key) {
        long[] edges = new long[8];
        for (int k = 0; k < 8; k++) {
            int tx = key.tx() + AROUND[k * 2];
            int tz = key.tz() + AROUND[k * 2 + 1];
            if (store.peekLoadedTile(key.dimension(), tx, tz) != null) {
                edges[k] = store.edgeRevision(key.dimension(), tx, tz);
            }
        }
        return edges;
    }

    /**
     * Returns the GPU texture for a level-0 {@link MapTile}, drawing what changed since it was last
     * drawn: the chunks that changed, the edges facing tiles around it (in RAM, whose heights shade
     * its edge chunks so tile edges match) that changed or loaded, or all of it, off the render
     * thread. Returns the previous image (or {@code null} when there is none) while it is drawn.
     */
    public GpuTextureView textureForLevel0(
            MapTileStore store, MapTileStore.TileKey key, MapTile tile) {
        Entry entry = pools[FINE].get(key);
        if (entry == null) {
            if (drawsInFlight >= MAX_DRAWS_IN_FLIGHT) return null;
            entry = obtain(key, "l0");
        }
        finishDraw(entry);
        if (entry.draw != null) {
            // Being drawn whole: keep it pinned even before its first upload, and draw any
            // changes made meanwhile once it is up.
            markUsed(entry);
            return shown(entry);
        }
        int signature = SurfaceData.colorizer().signature();
        long revision = store.revision(key);
        boolean sameLook =
                (entry.initialized || entry.drawFailed) && entry.colorSignature == signature;
        int changedAround = sameLook ? changedAround(store, key, entry) : 0;
        if (sameLook && entry.revision == revision && changedAround == 0) {
            // Read again, the tile holds what its texture shows (or what could not be drawn):
            // there is nothing to draw.
            if (tile.isTextureDirtyAll()) tile.consumeDirtyTextureMask(scratchMask);
            if (entry.drawFailed) markUsed(entry);
            return shown(entry);
        }
        // What changed is known chunk by chunk, unless the tile was just read and changed since,
        // or its last draw failed and took the chunks changed before it along.
        boolean full =
                !sameLook
                        || entry.drawFailed
                        || (entry.revision != revision && tile.isTextureDirtyAll());
        int dirtyChunks = 0;
        if (!full) {
            Arrays.fill(dirtyMaskScratch, 0L);
            // Content unchanged (only the tiles around it): its own chunks need no drawing.
            if (entry.revision != revision) tile.peekDirtyTextureMask(dirtyMaskScratch);
            if (changedAround != 0) markEdges(changedAround, dirtyMaskScratch);
            dirtyChunks = countBits(dirtyMaskScratch);
            // Too many to draw here: the whole tile is drawn off the render thread.
            full = dirtyChunks >= MAX_PARTIAL_CHUNKS_BEFORE_FULL;
        }
        if (full) {
            startDraw(store, key, tile, entry, revision, signature);
            return shown(entry);
        }
        tile.consumeDirtyTextureMask(scratchMask);
        if (dirtyChunks > 0) {
            MapTile.Tiles around = (tx, tz) -> store.peekLoadedTile(key.dimension(), tx, tz);
            uploadDirtyChunks(tile, around, dirtyMaskScratch, entry.texture);
        }
        entry.revision = revision;
        System.arraycopy(aroundEdges(store, key), 0, entry.aroundEdges, 0, 8);
        markUsed(entry);
        return entry.view;
    }

    /** The image to draw for an entry being drawn: its previous one, or none yet. */
    private @Nullable GpuTextureView shown(Entry entry) {
        if (!entry.initialized) return null;
        markUsed(entry);
        return entry.view;
    }

    /**
     * Starts drawing a whole tile off the render thread, from a snapshot of it and the ring of
     * relief around it taken now; the changes the tile gets meanwhile are drawn after it.
     */
    private void startDraw(
            MapTileStore store,
            MapTileStore.TileKey key,
            MapTile tile,
            Entry entry,
            long revision,
            int signature) {
        if (drawsInFlight >= MAX_DRAWS_IN_FLIGHT) return; // started on a later frame
        // From here on, the tile's changes are drawn after this draw.
        tile.consumeDirtyTextureMask(scratchMask);
        MapTile.Snapshot snap = tile.snapshot();
        TileRelief.Border border =
                TileRelief.Border.of(
                        key.tx(),
                        key.tz(),
                        (tx, tz) -> store.peekLoadedTile(key.dimension(), tx, tz));
        SurfaceData.Colorizer colorizer = SurfaceData.colorizer();
        int[] buffer = spareBuffers.poll();
        int[] pixels = buffer != null ? buffer : new int[PIXELS];
        drawsInFlight++;
        entry.draw =
                new Draw(
                        revision,
                        signature,
                        aroundEdges(store, key),
                        CompletableFuture.supplyAsync(
                                () -> drawTile(snap, border, colorizer, pixels), DRAWERS));
    }

    /** Draws a whole tile into {@code pixels} as the staging image holds them (ABGR). */
    private static int[] drawTile(
            MapTile.Snapshot snap,
            TileRelief.Border border,
            SurfaceData.Colorizer colorizer,
            int[] pixels) {
        MapTile.rasterizeSnapshotArgb(snap, border, pixels, colorizer);
        for (int i = 0; i < pixels.length; i++) pixels[i] = abgr(pixels[i]);
        return pixels;
    }

    /** An ARGB color as {@link NativeImage} keeps it in memory (ABGR). */
    private static int abgr(int argb) {
        return (argb & 0xFF00FF00) | ((argb >>> 16) & 0xFF) | ((argb & 0xFF) << 16);
    }

    /** Uploads an entry's finished whole-tile draw, if it has one, as far as this frame allows. */
    private void finishDraw(Entry entry) {
        Draw draw = entry.draw;
        if (draw == null || !draw.pixels.isDone()) return;
        if (draw.pixels.isCompletedExceptionally()) {
            entry.draw = null;
            drawsInFlight--;
            if (!warnedDrawFailure) {
                warnedDrawFailure = true;
                Pocket.LOGGER.warn("Map: could not draw a tile", draw.pixels.exceptionNow());
            }
            // Not tried again until the tile changes.
            entry.drawFailed = true;
            entry.revision = draw.revision;
            entry.colorSignature = draw.colorSignature;
            System.arraycopy(draw.aroundEdges, 0, entry.aroundEdges, 0, 8);
            return;
        }
        if (uploadsThisFrame >= MAX_UPLOADS_PER_FRAME) return;
        entry.draw = null;
        drawsInFlight--;
        int[] pixels = draw.pixels.join();
        if (!entry.texture.isClosed()) {
            uploadWhole(entry.texture, pixels);
            entry.revision = draw.revision;
            entry.colorSignature = draw.colorSignature;
            System.arraycopy(draw.aroundEdges, 0, entry.aroundEdges, 0, 8);
            entry.initialized = true;
            entry.drawFailed = false;
        }
        recycle(pixels);
    }

    private void recycle(int[] pixels) {
        if (spareBuffers.size() < 4) spareBuffers.add(pixels);
    }

    /** Copies a whole image (ABGR, as the staging image keeps it) to a texture in one go. */
    private void uploadWhole(GpuTexture texture, int[] abgr) {
        if (backend != null) {
            backend.uploadWhole(texture, abgr);
        } else {
            NativeImage staging = ensureFullStaging();
            MemoryUtil.memIntBuffer(staging.getPointer(), PIXELS).put(0, abgr);
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(texture, staging);
        }
        uploadsThisFrame++;
    }

    /**
     * Returns the GPU texture for a downsampled {@link MapTileStore.LodTile}, uploading only when
     * newly created or redrawn since (its {@link MapTileStore#revision}).
     */
    public GpuTextureView textureForLod(
            MapTileStore store, MapTileStore.TileKey key, MapTileStore.LodTile lod) {
        Entry entry = pools[COARSE].get(key);
        if (entry == null) {
            if (uploadsThisFrame >= MAX_UPLOADS_PER_FRAME) return null;
            entry = obtain(key, "l" + key.level());
        }
        long revision = store.revision(key);
        if (!entry.initialized || entry.revision != revision) {
            if (uploadsThisFrame >= MAX_UPLOADS_PER_FRAME) return shown(entry);
            int[] argb = lod.argb;
            for (int i = 0; i < PIXELS; i++) abgrScratch[i] = abgr(argb[i]);
            uploadWhole(entry.texture, abgrScratch);
            entry.revision = revision;
            entry.initialized = true;
        }
        markUsed(entry);
        return entry.view;
    }

    private Entry obtain(MapTileStore.TileKey key, String label) {
        String name = "pocket map " + label + " " + key.tx() + "," + key.tz();
        GpuTexture texture;
        GpuTextureView view;
        if (backend != null) {
            view = backend.createTexture(name);
            texture = view.texture();
        } else {
            GpuDevice device = RenderSystem.getDevice();
            texture =
                    device.createTexture(
                            () -> name,
                            GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                            GpuFormat.RGBA8_UNORM,
                            MapTile.TILE_PIXELS,
                            MapTile.TILE_PIXELS,
                            1,
                            1);
            view = device.createTextureView(texture);
        }
        Entry entry = new Entry(texture, view, pool(key));
        poolOf(key).put(key, entry);
        // Count the new entry as used before evicting, or it is the first candidate and the
        // caller would write to a closed texture.
        markUsed(entry);
        evictIfNeeded(entry.pool);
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
        for (LinkedHashMap<MapTileStore.TileKey, Entry> pool : pools) {
            for (Entry entry : pool.values()) close(entry);
            pool.clear();
        }
        if (fullStaging != null) {
            fullStaging.close();
            fullStaging = null;
        }
        if (chunkStaging != null) {
            chunkStaging.close();
            chunkStaging = null;
        }
        Arrays.fill(peakUsedPerFrame, 0);
        Arrays.fill(usedThisFrame, 0);
    }

    /** Closes an entry's texture; a draw still running for it is dropped when done. */
    private void close(Entry entry) {
        Draw draw = entry.draw;
        if (draw != null) {
            entry.draw = null;
            drawsInFlight--;
            draw.pixels.thenAccept(this::recycle);
        }
        entry.close();
    }

    private void evictIfNeeded(int pool) {
        LinkedHashMap<MapTileStore.TileKey, Entry> cache = pools[pool];
        int capacity = capacity(pool == FINE ? 0 : 1);
        if (cache.size() <= capacity) return;
        Iterator<Map.Entry<MapTileStore.TileKey, Entry>> it = cache.entrySet().iterator();
        while (cache.size() > capacity && it.hasNext()) {
            Entry candidate = it.next().getValue();
            // Keep textures used this or last frame alive so queued GPU draws never read closed
            // textures.
            if (candidate.lastUsedFrame >= frame - 1) continue;
            it.remove();
            close(candidate);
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
                writeOneChunkToImage(tile, around, localIdx, staging);
                encoder.writeToTexture(texture, staging, 0, 0, dstX, dstY);
            }
        }
    }

    /** Draws one chunk into the 16×16 staging image. */
    private void writeOneChunkToImage(
            MapTile tile, MapTile.Tiles around, int localIdx, NativeImage image) {
        int lcx = localIdx & MapTile.TILE_MASK;
        int lcz = localIdx >>> MapTile.TILE_SHIFT;
        if (tile.status(localIdx) != SurfaceData.STATUS_PRESENT) {
            Arrays.fill(chunkPixelsScratch, 0);
        } else {
            int off = tile.chunkDataOffset(localIdx);
            tile.reliefWindows(localIdx, around, surfaceWindow, floorWindow);
            tile.chunkWords(localIdx, chunkBlocksScratch, chunkColumnsScratch);
            SurfaceData.rasterizeChunkArgb(
                    tile.colorsArray(),
                    off,
                    chunkBlocksScratch,
                    chunkColumnsScratch,
                    0,
                    tile.layersOf(localIdx),
                    surfaceWindow,
                    floorWindow,
                    chunkPixelsScratch,
                    0,
                    0,
                    SurfaceData.CHUNK_SIDE,
                    ((tile.tileX << MapTile.TILE_SHIFT) + lcx) << 4,
                    ((tile.tileZ << MapTile.TILE_SHIFT) + lcz) << 4);
            for (int i = 0; i < SurfaceData.COLUMNS; i++) {
                chunkPixelsScratch[i] = abgr(chunkPixelsScratch[i]);
            }
        }
        MemoryUtil.memIntBuffer(image.getPointer(), SurfaceData.COLUMNS).put(0, chunkPixelsScratch);
    }
}
