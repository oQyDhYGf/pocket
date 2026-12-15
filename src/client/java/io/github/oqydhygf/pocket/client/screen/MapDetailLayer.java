package io.github.oqydhygf.pocket.client.screen;

import com.mojang.blaze3d.textures.GpuTextureView;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.map.BlockAppearance;
import io.github.oqydhygf.pocket.client.map.MapClientService;
import io.github.oqydhygf.pocket.client.map.MapLighting;
import io.github.oqydhygf.pocket.client.map.TexturedColorizer;
import io.github.oqydhygf.pocket.client.mixin.GuiGraphicsExtractorAccessor;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.data.AtlasIds;
import org.jspecify.annotations.Nullable;

/**
 * Close-up block texture layer for the 2D map. Zoomed in far enough, draws each column from above
 * with its real textures (tinted and slope-shaded), fading in over the map image. Blocks use the
 * game's per-position model variants, flowers draw as petal spots on the ground, cross-shaped
 * plants as a tint, and partial blocks (torches, fences, rails...) as their top faces. A column is
 * drawn from the layers recorded under its surface up, each over the ones under it, so they show
 * through each other's gaps and see-through pixels (glass, panes, leaves, rails), with the water
 * between them over what lies under it; glass lies over them as a level pane, blurring their
 * relief. Each column is lit by its block light, from day to night, like the map image under it
 * ({@link MapLighting}). What a block's model hangs over the blocks beside it (a piston's arm over
 * its base) is drawn after every column, so it lies over them whichever side it hangs over, except
 * over those standing taller than it, under whose top block it lies.
 */
final class MapDetailLayer {
    /** Real block textures fade in over the map image from this zoom (2^3 = 8 px/block)... */
    static final double DETAIL_FADE_START = 3.0;

    /** ...and fully cover it from here (2^3.6 ≈ 12 px/block). */
    private static final double DETAIL_FADE_END = 3.6;

    /** Block textures show fully while at most this many columns are on screen... */
    private static final int FULL_DETAIL_COLUMNS = 40_000;

    /** ...and fade out up to this many, so big screens fade them in instead of popping. */
    private static final int MAX_DETAIL_COLUMNS = 52_000;

    /** Chunk meshes kept: more than two screenfuls at the widest the layer shows. */
    static final int MAX_MESHES = 512;

    // Time a frame may spend building meshes: the chunks nearest the center are built first, and
    // the rest on the next frames, the map's image showing under them meanwhile.
    private static final long BUILD_BUDGET_NANOS = 4_000_000L;

    // Darkness is drawn into the meshes in this many steps, so a dusk does not rebuild them all
    // every frame (meanwhile they are drawn as they were).
    private static final int DARKNESS_STEPS = 32;

    private final MapDetailBatch[] batches = {new MapDetailBatch(), new MapDetailBatch()};
    private int batchIndex;
    // The meshes of the chunks drawn lately, by chunk, and what they were all built with.
    private final Long2ObjectOpenHashMap<MapDetailMesh> meshes = new Long2ObjectOpenHashMap<>();
    private @Nullable Look builtWith;
    private long frame;
    private final TexturedColorizer.Columns columns = new TexturedColorizer.Columns();
    private final byte[] packed = new byte[SurfaceData.COLUMNS];
    private final int[] chunkBlocks = new int[SurfaceData.COLUMNS];
    private final int[] chunkColumns = new int[SurfaceData.COLUMNS];
    private final short[] surface = new short[SurfaceData.WINDOW_CELLS];
    private final short[] floor = new short[SurfaceData.WINDOW_CELLS];
    // What covers each column and those around it from above, and how high each column's own
    // top block stands, a narrow one (a piston's arm) too.
    private final short[] tops = new short[SurfaceData.WINDOW_CELLS];
    private final short[] heights = new short[SurfaceData.COLUMNS];
    private final int[] shade = new int[SurfaceData.COLUMNS];
    private final int[] floorShade = new int[SurfaceData.COLUMNS];
    private final int[] corners = new int[SurfaceData.COLUMNS * 4];
    private final int[] floorCorners = new int[SurfaceData.COLUMNS * 4];
    private final int[] glassCorners = new int[4];
    private final List<Overhang> overhangs = new ArrayList<>();

    /**
     * The top faces of a column's top block, some hanging over the blocks beside it, to be drawn
     * after every column: where {@link Cell#at} put that column, and its corner brightnesses. The
     * faces are already cut back from the columns beside it that stand taller than it.
     */
    private record Overhang(
            int bx,
            int bz,
            double ox,
            double oy,
            int light,
            BlockAppearance.TopFace[] faces,
            int tint,
            int[] corners) {}

    /** What every mesh is built with; any change means building them all again. */
    private record Look(
            String surfaceKey,
            TexturedColorizer colorizer,
            BlockAppearance look,
            GpuTextureView atlas) {}

    /**
     * Draws the close-up layer over the map: each chunk on screen from its mesh, built (nearest the
     * center first) only when its chunk, a chunk beside it, or how blocks look changed; panning and
     * zooming only move the meshes. Zooming out past where the layer fades, nothing new is built.
     */
    void render(
            GuiGraphicsExtractor graphics,
            Minecraft minecraft,
            MapTileStore store,
            String surfaceKey,
            MapTile.Tiles loadedTiles,
            int width,
            int height,
            int top,
            double viewCenterX,
            double viewCenterZ,
            double cxScreen,
            double cyScreen,
            double logZoom,
            double targetLogZoom,
            float mapAlpha,
            float darkness) {
        MapClientService map = PocketClient.map();
        TexturedColorizer colorizer = map == null ? null : map.detailColorizer();
        if (colorizer == null || logZoom < DETAIL_FADE_START || minecraft == null) {
            release();
            return;
        }
        BlockAppearance look = colorizer.appearance();
        double ppb = Math.pow(2.0, logZoom);
        double halfW = width * 0.5 / ppb;
        double halfH = (height - top) * 0.5 / ppb;
        int minBx = (int) Math.floor(viewCenterX - halfW);
        int maxBx = (int) Math.floor(viewCenterX + halfW);
        int minBz = (int) Math.floor(viewCenterZ - halfH);
        int maxBz = (int) Math.floor(viewCenterZ + halfH);
        long visibleColumns = (long) (maxBx - minBx + 1) * (maxBz - minBz + 1);
        int alpha = (int) Math.round(detailFade(logZoom, visibleColumns) * 255 * mapAlpha);
        if (alpha <= 4) {
            release();
            return;
        }
        GpuTextureView atlas;
        try {
            atlas = minecraft.getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS).getTextureView();
        } catch (RuntimeException exception) {
            return;
        }
        float steppedDarkness = Math.round(darkness * DARKNESS_STEPS) / (float) DARKNESS_STEPS;
        Look current = new Look(surfaceKey, colorizer, look, atlas);
        if (!current.equals(builtWith)) {
            meshes.clear();
            builtWith = current;
        }
        frame++;
        // Zooming out past where the layer fades, it is on its way out: nothing new is built.
        boolean build = !(targetLogZoom < DETAIL_FADE_START && targetLogZoom < logZoom);
        long deadline = System.nanoTime() + BUILD_BUDGET_NANOS;
        int built = 0;
        // Built into the other batch: the one drawn last frame is left untouched.
        batchIndex ^= 1;
        MapDetailBatch batch = batches[batchIndex];
        batch.begin(
                atlas,
                new ScreenRectangle(0, top, width, Math.max(1, height - top)),
                (float) ppb,
                alpha);
        for (long chunk :
                chunksNearestFirst(
                        minBx >> 4, maxBx >> 4, minBz >> 4, maxBz >> 4, viewCenterX, viewCenterZ)) {
            int cx = (int) (chunk >> 32);
            int cz = (int) chunk;
            MapTile tile =
                    store.peekLoadedTile(surfaceKey, MapTile.tileCoord(cx), MapTile.tileCoord(cz));
            if (tile == null) continue;
            int localIdx = MapTile.localIndex(cx, cz);
            if (tile.chunkDataOffset(localIdx) < 0) continue;
            MapDetailMesh mesh = meshes.get(chunk);
            boolean stale =
                    mesh == null
                            || mesh.darkness != steppedDarkness
                            || !current(mesh, store, surfaceKey, tile, cx, cz);
            // Out of time, a chunk keeps its old mesh (or none, the map's image showing) for now.
            if (stale && build && (built == 0 || System.nanoTime() < deadline)) {
                mesh =
                        buildMesh(
                                store,
                                surfaceKey,
                                tile,
                                loadedTiles,
                                colorizer,
                                look,
                                steppedDarkness,
                                cx,
                                cz);
                meshes.put(chunk, mesh);
                built++;
            }
            if (mesh == null) continue;
            mesh.lastUsedFrame = frame;
            batch.add(
                    mesh,
                    (float) (cxScreen + ((cx << 4) - viewCenterX) * ppb),
                    (float) (cyScreen + ((cz << 4) - viewCenterZ) * ppb));
        }
        evictMeshes();
        if (!batch.isEmpty()) {
            ((GuiGraphicsExtractorAccessor) graphics).pocket$guiRenderState().addGuiElement(batch);
        }
    }

    /** The chunks of a range, by {@link #chunkKey}, nearest {@code (x, z)} (in blocks) first. */
    static long[] chunksNearestFirst(
            int minCx, int maxCx, int minCz, int maxCz, double x, double z) {
        int count = (maxCx - minCx + 1) * (maxCz - minCz + 1);
        long[] order = new long[count];
        long[] chunks = new long[count];
        int i = 0;
        for (int cz = minCz; cz <= maxCz; cz++) {
            for (int cx = minCx; cx <= maxCx; cx++, i++) {
                double dx = (cx << 4) + 8 - x;
                double dz = (cz << 4) + 8 - z;
                // Distance in the high bits, the place in the range in the low ones.
                order[i] = (long) Math.min(Integer.MAX_VALUE, dx * dx + dz * dz) << 32 | i;
                chunks[i] = chunkKey(cx, cz);
            }
        }
        Arrays.sort(order);
        long[] sorted = new long[count];
        for (int k = 0; k < count; k++) sorted[k] = chunks[(int) order[k]];
        return sorted;
    }

    /** A chunk as one number: its x in the high half, its z in the low one. */
    static long chunkKey(int cx, int cz) {
        return (long) cx << 32 | (cz & 0xFFFFFFFFL);
    }

    /**
     * Whether a chunk's mesh still shows it: the chunk and those beside it in its tile have not
     * changed (the same tile object at the same chunk version, or a tile read again at the same
     * revision), nor the edges of the tiles around that it touches.
     */
    private boolean current(
            MapDetailMesh mesh,
            MapTileStore store,
            String surfaceKey,
            MapTile tile,
            int cx,
            int cz) {
        int localIdx = MapTile.localIndex(cx, cz);
        int tx = MapTile.tileCoord(cx);
        int tz = MapTile.tileCoord(cz);
        if (mesh.tileId != tile.id() || mesh.chunkVersion != tile.chunkVersion(localIdx)) {
            long revision = store.revision(new MapTileStore.TileKey(surfaceKey, 0, tx, tz));
            if (revision != mesh.tileRevision) return false;
            // Read again, holding what it did: the mesh follows the tile object it now is.
            mesh.tileId = tile.id();
            mesh.chunkVersion = tile.chunkVersion(localIdx);
        }
        return !aroundEdgesChanged(store, surfaceKey, cx, cz, mesh.aroundEdges);
    }

    /**
     * Whether any tile around a chunk's tile that it borders and that is currently in RAM has a
     * different edge revision from what was recorded in {@code recorded}. Neighbors not in RAM are
     * skipped so evicting an off-screen neighbor does not strip already-baked border relief.
     */
    static boolean aroundEdgesChanged(
            MapTileStore store, String surfaceKey, int cx, int cz, long[] recorded) {
        int lcx = cx & MapTile.TILE_MASK;
        int lcz = cz & MapTile.TILE_MASK;
        int tx = MapTile.tileCoord(cx);
        int tz = MapTile.tileCoord(cz);
        int k = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) continue;
                boolean borders =
                        (dx == 0 || lcx == (dx < 0 ? 0 : MapTile.TILE_MASK))
                                && (dz == 0 || lcz == (dz < 0 ? 0 : MapTile.TILE_MASK));
                if (borders
                        && store.peekLoadedTile(surfaceKey, tx + dx, tz + dz) != null
                        && store.edgeRevision(surfaceKey, tx + dx, tz + dz) != recorded[k]) {
                    return true;
                }
                k++;
            }
        }
        return false;
    }

    /**
     * The edge revisions of the tiles around a chunk's tile that it borders (0 for the others, and
     * for those not in RAM), in the order of {@code MapTileTextures}' tiles around.
     */
    static void aroundEdges(MapTileStore store, String surfaceKey, int cx, int cz, long[] edges) {
        Arrays.fill(edges, 0L);
        int lcx = cx & MapTile.TILE_MASK;
        int lcz = cz & MapTile.TILE_MASK;
        int tx = MapTile.tileCoord(cx);
        int tz = MapTile.tileCoord(cz);
        int k = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) continue;
                boolean borders =
                        (dx == 0 || lcx == (dx < 0 ? 0 : MapTile.TILE_MASK))
                                && (dz == 0 || lcz == (dz < 0 ? 0 : MapTile.TILE_MASK));
                if (borders && store.peekLoadedTile(surfaceKey, tx + dx, tz + dz) != null) {
                    edges[k] = store.edgeRevision(surfaceKey, tx + dx, tz + dz);
                }
                k++;
            }
        }
    }

    /** Drops the meshes of chunks not drawn lately, beyond {@link #MAX_MESHES}. */
    private void evictMeshes() {
        evictMeshes(meshes, MAX_MESHES, frame);
    }

    /**
     * Drops least-recently-used meshes beyond {@code cap}, never dropping those from {@code frame}.
     */
    static void evictMeshes(Long2ObjectOpenHashMap<MapDetailMesh> meshes, int cap, long frame) {
        if (meshes.size() <= cap) return;
        long[] used = new long[meshes.size()];
        int i = 0;
        for (MapDetailMesh mesh : meshes.values()) used[i++] = mesh.lastUsedFrame;
        Arrays.sort(used);
        long oldestKept = used[used.length - cap];
        int excess = meshes.size() - cap;
        var it = meshes.values().iterator();
        while (excess > 0 && it.hasNext()) {
            MapDetailMesh mesh = it.next();
            if (mesh.lastUsedFrame < oldestKept && mesh.lastUsedFrame < frame) {
                it.remove();
                excess--;
            }
        }
        if (excess > 0) {
            it = meshes.values().iterator();
            while (excess > 0 && it.hasNext()) {
                MapDetailMesh mesh = it.next();
                if (mesh.lastUsedFrame == oldestKept && mesh.lastUsedFrame < frame) {
                    it.remove();
                    excess--;
                }
            }
        }
    }

    /**
     * How strongly block textures cover the map image: fading in with the zoom, and on screens big
     * enough to show too many columns at that zoom, only as the view narrows (instead of popping in
     * once it is small enough).
     */
    static double detailFade(double logZoom, long columns) {
        double zoom =
                Math.clamp(
                        (logZoom - DETAIL_FADE_START) / (DETAIL_FADE_END - DETAIL_FADE_START),
                        0.0,
                        1.0);
        double size =
                Math.clamp(
                        (double) (MAX_DETAIL_COLUMNS - columns)
                                / (MAX_DETAIL_COLUMNS - FULL_DETAIL_COLUMNS),
                        0.0,
                        1.0);
        return zoom * size;
    }

    /** Drops the close-up layer while it is not drawn, so its meshes do not stay in memory. */
    void release() {
        if (builtWith == null && meshes.isEmpty()) return;
        builtWith = null;
        meshes.clear();
        meshes.trim();
        for (MapDetailBatch batch : batches) batch.release();
    }

    /** Builds one chunk's mesh: each of its columns, from the layers under it up. */
    private MapDetailMesh buildMesh(
            MapTileStore store,
            String surfaceKey,
            MapTile tile,
            MapTile.Tiles loadedTiles,
            TexturedColorizer colorizer,
            BlockAppearance look,
            float darkness,
            int cx,
            int cz) {
        MapDetailMesh mesh = new MapDetailMesh();
        mesh.darkness = darkness;
        int localIdx = MapTile.localIndex(cx, cz);
        mesh.tileId = tile.id();
        mesh.chunkVersion = tile.chunkVersion(localIdx);
        mesh.tileRevision =
                store.revision(
                        new MapTileStore.TileKey(
                                surfaceKey, 0, MapTile.tileCoord(cx), MapTile.tileCoord(cz)));
        aroundEdges(store, surfaceKey, cx, cz, mesh.aroundEdges);
        int off = tile.chunkDataOffset(localIdx);
        int[] blocks = chunkBlocks;
        int[] columnWords = chunkColumns;
        tile.chunkWords(localIdx, blocks, columnWords);
        int[] layers = tile.layersOf(localIdx);
        System.arraycopy(tile.colorsArray(), off, packed, 0, SurfaceData.COLUMNS);
        tile.reliefWindows(localIdx, loadedTiles, surface, floor);
        tile.heightWindow(localIdx, loadedTiles, tops);
        System.arraycopy(tile.heightsArray(), off, heights, 0, SurfaceData.COLUMNS);
        SurfaceData.relief(surface, shade);
        SurfaceData.relief(floor, floorShade);
        SurfaceData.reliefCorners(surface, corners);
        SurfaceData.levelGlass(surface, blocks, 0, shade, corners);
        SurfaceData.reliefCorners(floor, floorCorners);
        TexturedColorizer.Columns cols = this.columns;
        colorizer.resolve(
                packed, blocks, columnWords, layers, 0, shade, floorShade, cx << 4, cz << 4, cols);
        Cell cell = new Cell(mesh, look, darkness);
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            if (packed[i] == 0) continue;
            int lx = i & 15;
            int lz = i >>> 4;
            cell.at(
                    (cx << 4) | lx,
                    (cz << 4) | lz,
                    lx,
                    lz,
                    SurfaceData.columnLight(columnWords[i]));
            drawColumn(cell, look, cols, i, packed[i]);
        }
        mesh.endColumns();
        for (Overhang o : overhangs) {
            cell.at(o.bx(), o.bz(), o.ox(), o.oy(), o.light());
            cell.faces(o.faces(), o.tint(), o.corners(), 0);
        }
        overhangs.clear();
        mesh.trim();
        return mesh;
    }

    /**
     * Draws one column's steps ({@link TexturedColorizer.Columns}) from the bottom up, each over
     * the ones under it, with the water over each: from the highest step whose faces hide
     * everything under it, over the void where nothing ends the column.
     */
    private void drawColumn(
            Cell cell, BlockAppearance look, TexturedColorizer.Columns cols, int i, byte packed) {
        int corner = i * 4;
        int colShade = cols.shade[i];
        if (cols.deepWater[i]) {
            cell.fill(cols.waterColor[i], 1.0f);
            return;
        }
        int count = cols.count[i];
        if (count == 0) {
            // Nothing known to draw: the classic color.
            cell.fill(TexturedColorizer.multiply(SurfaceData.baseArgb(packed), colShade), 1.0f);
            return;
        }
        int[] under = floorCorners;
        int underOff = corner;
        if (cols.underGlass[i]) {
            // Glass blurs the relief of what lies under it.
            for (int k = 0; k < 4; k++) {
                glassCorners[k] =
                        TexturedColorizer.throughGlass(floorCorners[corner + k], colShade & 0xFF);
            }
            under = glassCorners;
            underOff = 0;
        }
        int base = i * TexturedColorizer.Columns.MAX_STEPS;
        int from = 0;
        for (int j = count - 1; j > 0; j--) {
            int step = base + j;
            if (cols.kind[step] == TexturedColorizer.BLOCK
                    && look.coverage(cols.state[step]) >= 1.0f) {
                from = j;
                break;
            }
        }
        if (from == 0 && cols.open[i]) cell.fill(cols.under[i], 1.0f);
        // The steps under water: the water is drawn over them within their own block only.
        int lastUnderWater = -1;
        for (int j = from; j < count; j++) {
            if (cols.water[base + j] > 0.0f) lastUnderWater = j;
        }
        for (int j = from; j < count; j++) {
            int step = base + j;
            int state = cols.state[step];
            int tint = cols.tint[step];
            boolean top = cols.surface[step];
            int[] stepCorners = top ? corners : under;
            int stepOff = top ? corner : underOff;
            int stepShade = top ? colShade : cols.floorShade[i];
            switch (cols.kind[step]) {
                case TexturedColorizer.DECORATION ->
                        cell.decoration(state, tint, stepShade, stepCorners, stepOff);
                case TexturedColorizer.SUBMERGED ->
                        cell.submerged(state, tint, stepShade, stepCorners, stepOff);
                default -> {
                    BlockAppearance.TopFace[] faces = look.topFaces(state, cell.bx, cell.bz);
                    if (!hangsOver(faces)) {
                        cell.faces(faces, tint, stepCorners, stepOff);
                    } else if (j == count - 1 && j > lastUnderWater) {
                        // Hanging over the blocks beside it, it is drawn after all of them, or
                        // it would lie over or under them depending on which is drawn first.
                        // Nothing in its own column is drawn over it.
                        overhangs.add(
                                new Overhang(
                                        cell.bx,
                                        cell.bz,
                                        cell.ox,
                                        cell.oy,
                                        cell.light,
                                        overColumns(faces, i),
                                        tint,
                                        Arrays.copyOfRange(stepCorners, stepOff, stepOff + 4)));
                    } else {
                        // Under water or another block, a model is kept inside its block: what
                        // hung over the blocks around it would be drawn over the water or the
                        // blocks above them.
                        cell.faces(inside(faces), tint, stepCorners, stepOff);
                    }
                }
            }
            if (cols.water[step] > 0.0f) cell.fill(cols.waterColor[i], cols.water[step]);
        }
    }

    /**
     * Draws the layers of one column's square, each over the ones before: {@link #at} moves it to a
     * column. Shades are opaque gray multipliers, and corners the column's corner brightnesses
     * ({@link SurfaceData#reliefCorners}) from {@code cornerOff}. Everything drawn is lit by the
     * column's block light.
     */
    private static final class Cell {
        // Meshes are built in blocks, at full strength: the view scales them, the fade fades them.
        private final double ppb = 1.0;
        private final int alpha = 255;
        private final MapDetailMesh batch;
        private final BlockAppearance look;
        private final float[] plain;
        private final float darkness;
        private final int[] levels = new int[4];
        private int bx;
        private int bz;
        private double ox;
        private double oy;
        private int light;

        Cell(MapDetailMesh mesh, BlockAppearance look, float darkness) {
            this.batch = mesh;
            this.look = look;
            this.plain = look.plainUv();
            this.darkness = darkness;
        }

        /**
         * Moves to block column {@code (bx, bz)}, whose north-west corner is at (ox, oy) blocks
         * from its chunk's, lit by block light {@code light}.
         */
        void at(int bx, int bz, double ox, double oy, int light) {
            this.bx = bx;
            this.bz = bz;
            this.ox = ox;
            this.oy = oy;
            this.light = light;
        }

        /** An opaque color lit by the column's light. */
        private int lit(int color) {
            return MapLighting.light(color, light, darkness);
        }

        /** Covers the column with an opaque {@code color}, {@code share} (0 to 1) of the way. */
        void fill(int color, float share) {
            int a = Math.round(alpha * share);
            rect(ox, oy, ox + ppb, oy + ppb, (a << 24) | (lit(color) & 0xFFFFFF));
        }

        /**
         * A decoration (or a plant recorded as a floor) over the ground: flowers as a spot of their
         * petal color, other plants of upright planes as a tint of their color, and anything else
         * as its top faces.
         */
        void decoration(int state, int tint, int shade, int[] corners, int cornerOff) {
            if (look.petals(state)) {
                petals(state, shade);
            } else if (look.coverage(state) == 0.0f) {
                // Grass, crops and other cross-shaped plants: a tint over the ground.
                int color =
                        TexturedColorizer.multiply(
                                look.accentColor(state), TexturedColorizer.multiply(tint, shade));
                fill(color, look.decorationWeight(state));
            } else {
                faces(look.topFaces(state, bx, bz), tint, corners, cornerOff);
            }
        }

        /**
         * A plant (or anything else) standing on the seabed under water: plants of upright planes
         * as their leaves seen from above and a little to the south (kelp, seagrass), and anything
         * else as its top faces kept inside its block, since what hangs over the water around it
         * would be drawn over that water rather than under it (coral fans).
         */
        void submerged(int state, int tint, int shade, int[] corners, int cornerOff) {
            if (look.petals(state)) {
                petals(state, shade);
            } else if (look.coverage(state) == 0.0f) {
                faces(look.tiltedFaces(state), tint, corners, cornerOff);
            } else {
                faces(inside(look.topFaces(state, bx, bz)), tint, corners, cornerOff);
            }
        }

        /**
         * A block's top faces, shaded per vertex between the column's corner brightnesses so steps
         * shade like smooth lighting.
         */
        void faces(BlockAppearance.TopFace[] faces, int tint, int[] corners, int cornerOff) {
            float nw = corners[cornerOff];
            float ne = corners[cornerOff + 1];
            float sw = corners[cornerOff + 2];
            float se = corners[cornerOff + 3];
            for (BlockAppearance.TopFace face : faces) {
                float[] c = face.corners();
                boolean tinted = face.tintIndex() >= 0;
                for (int v = 0; v < 4; v++) {
                    float fx = Math.clamp(c[v * 4], 0.0f, 1.0f);
                    float fz = Math.clamp(c[v * 4 + 1], 0.0f, 1.0f);
                    float north = nw + (ne - nw) * fx;
                    float south = sw + (se - sw) * fx;
                    levels[v] = Math.round(north + (south - north) * fz);
                }
                // Quads split along their 0-2 diagonal: keep a lone dark or light corner off it, so
                // its shade stays in its own triangle instead of streaking across the face.
                int first = levels[0] + levels[2] < levels[1] + levels[3] ? 1 : 0;
                for (int k = 0; k < 4; k++) {
                    int v = (k + first) & 3;
                    int level = levels[v];
                    int shade = 0xFF000000 | level << 16 | level << 8 | level;
                    int color = lit(tinted ? TexturedColorizer.multiply(tint, shade) : shade);
                    batch.vertex(
                            (float) (ox + c[v * 4] * ppb),
                            (float) (oy + c[v * 4 + 1] * ppb),
                            c[v * 4 + 2],
                            c[v * 4 + 3],
                            (alpha << 24) | (color & 0xFFFFFF));
                }
            }
        }

        /**
         * A flower seen from above: a small rounded spot of its petal color, nudged per position.
         */
        private void petals(int state, int shade) {
            int hash = bx * 73_856_093 ^ bz * 19_349_663;
            double dx = (((hash >>> 4) & 7) - 3.5) / 16.0 * 0.8;
            double dz = (((hash >>> 8) & 7) - 3.5) / 16.0 * 0.8;
            int color =
                    (alpha << 24)
                            | (lit(TexturedColorizer.multiply(look.accentColor(state), shade))
                                    & 0xFFFFFF);
            double px = ppb / 16.0;
            double x0 = ox + (0.5 + dx) * ppb;
            double y0 = oy + (0.5 + dz) * ppb;
            // A plus of two rectangles reads as a round blossom at any size.
            rect(x0 - 3 * px, y0 - 2 * px, x0 + 3 * px, y0 + 2 * px, color);
            rect(x0 - 2 * px, y0 - 3 * px, x0 + 2 * px, y0 - 2 * px, color);
            rect(x0 - 2 * px, y0 + 2 * px, x0 + 2 * px, y0 + 3 * px, color);
        }

        private void rect(double x0, double y0, double x1, double y1, int argb) {
            batch.rect(
                    (float) x0,
                    (float) y0,
                    (float) x1,
                    (float) y1,
                    plain[0],
                    plain[1],
                    plain[2],
                    plain[3],
                    argb);
        }
    }

    /**
     * The faces of column {@code i}'s top block, cut back from each column beside it whose top
     * block stands higher: what reaches over such a column lies inside or under its top block (a
     * piston's arm under the block on its base), while over a column as high (the base itself) or
     * lower it shows. A narrow top block beside it (a torch on the base) covers little, so it
     * counts as what it stands on ({@link MapTile#heightWindow}).
     */
    private BlockAppearance.TopFace[] overColumns(BlockAppearance.TopFace[] faces, int i) {
        int cell = ((i >>> 4) + 1) * SurfaceData.WINDOW + (i & 15) + 1;
        int h = heights[i];
        float x0 = taller(tops[cell - 1], h) ? 0.0f : Float.NEGATIVE_INFINITY;
        float x1 = taller(tops[cell + 1], h) ? 1.0f : Float.POSITIVE_INFINITY;
        float z0 = taller(tops[cell - SurfaceData.WINDOW], h) ? 0.0f : Float.NEGATIVE_INFINITY;
        float z1 = taller(tops[cell + SurfaceData.WINDOW], h) ? 1.0f : Float.POSITIVE_INFINITY;
        return clip(faces, x0, z0, x1, z1);
    }

    private static boolean taller(short neighbor, int h) {
        return neighbor != SurfaceData.NO_HEIGHT && h != SurfaceData.NO_HEIGHT && neighbor > h;
    }

    /** Whether any of a block's faces reaches past its block's edges. */
    private static boolean hangsOver(BlockAppearance.TopFace[] faces) {
        for (BlockAppearance.TopFace face : faces) {
            float[] c = face.corners();
            for (int v = 0; v < 4; v++) {
                if (c[v * 4] < 0 || c[v * 4] > 1 || c[v * 4 + 1] < 0 || c[v * 4 + 1] > 1) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Faces with their corners pulled inside their block. Their UVs follow the corners, so the
     * texture is cropped at the block's edge rather than squeezed into it.
     */
    private static BlockAppearance.TopFace[] inside(BlockAppearance.TopFace[] faces) {
        return clip(faces, 0.0f, 0.0f, 1.0f, 1.0f);
    }

    /**
     * Faces with their corners pulled inside {@code [x0, x1] × [z0, z1]} (in block units, from the
     * block's north-west corner), their UVs following the corners like {@link #inside}.
     */
    private static BlockAppearance.TopFace[] clip(
            BlockAppearance.TopFace[] faces, float x0, float z0, float x1, float z1) {
        BlockAppearance.TopFace[] out = faces;
        for (int f = 0; f < faces.length; f++) {
            float[] c = faces[f].corners();
            boolean outside = false;
            for (int v = 0; v < 4 && !outside; v++) {
                outside = c[v * 4] < x0 || c[v * 4] > x1 || c[v * 4 + 1] < z0 || c[v * 4 + 1] > z1;
            }
            if (!outside) continue;
            if (out == faces) out = faces.clone();
            // A model's quad seen from above is a parallelogram whose UVs vary linearly across it:
            // from corner 0 along its edges to corners 1 and 3.
            float e1x = c[4] - c[0], e1z = c[5] - c[1];
            float e3x = c[12] - c[0], e3z = c[13] - c[1];
            float det = e1x * e3z - e1z * e3x;
            float[] clamped = c.clone();
            for (int v = 0; v < 4; v++) {
                float x = Math.clamp(c[v * 4], x0, x1);
                float z = Math.clamp(c[v * 4 + 1], z0, z1);
                clamped[v * 4] = x;
                clamped[v * 4 + 1] = z;
                // Seen edge-on, it shows no texture to keep in place.
                if (Math.abs(det) < 1e-6f) continue;
                float dx = x - c[0], dz = z - c[1];
                float a = (dx * e3z - dz * e3x) / det;
                float b = (e1x * dz - e1z * dx) / det;
                for (int t = 2; t < 4; t++) {
                    clamped[v * 4 + t] = c[t] + a * (c[4 + t] - c[t]) + b * (c[12 + t] - c[t]);
                }
            }
            BlockAppearance.TopFace face = faces[f];
            out[f] =
                    new BlockAppearance.TopFace(
                            clamped, face.tintIndex(), face.height(), face.sprite());
        }
        return out;
    }
}
