package io.github.oqydhygf.pocket.client.screen;

import com.mojang.blaze3d.textures.GpuTextureView;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.map.BlockAppearance;
import io.github.oqydhygf.pocket.client.map.MapClientService;
import io.github.oqydhygf.pocket.client.map.TexturedColorizer;
import io.github.oqydhygf.pocket.client.mixin.GuiGraphicsExtractorAccessor;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.data.AtlasIds;
import net.minecraft.world.level.material.MapColor;

/**
 * Close-up block texture layer for the 2D map. Zoomed in far enough, draws each column from above
 * with its real textures (tinted and slope-shaded), fading in over the map image. Blocks use the
 * game's per-position model variants, flowers draw as petal spots on the ground, cross-shaped
 * plants as a tint, and partial blocks (torches, fences...) as their top faces. Anything that is
 * not a full opaque cube is drawn over the block recorded under it, which shows through its gaps
 * and see-through pixels (glass, panes, leaves).
 */
final class MapDetailLayer {
    /** Real block textures fade in over the map image from this zoom (2^3 = 8 px/block)... */
    private static final double DETAIL_FADE_START = 3.0;

    /** ...and fully cover it from here (2^3.6 ≈ 12 px/block). */
    private static final double DETAIL_FADE_END = 3.6;

    /** Block textures show fully while at most this many columns are on screen... */
    private static final int FULL_DETAIL_COLUMNS = 40_000;

    /** ...and fade out up to this many, so big screens fade them in instead of popping. */
    private static final int MAX_DETAIL_COLUMNS = 52_000;

    private final MapDetailBatch[] batches = {new MapDetailBatch(), new MapDetailBatch()};
    private int batchIndex;
    private View currentView;
    private MapTile[] tiles = new MapTile[0];
    private int[] versions = new int[0];
    private final TexturedColorizer.Columns columns = new TexturedColorizer.Columns();
    private final byte[] packed = new byte[SurfaceData.COLUMNS];
    private final short[] surface = new short[SurfaceData.WINDOW_CELLS];
    private final short[] floor = new short[SurfaceData.WINDOW_CELLS];
    private final int[] shade = new int[SurfaceData.COLUMNS];
    private final int[] floorShade = new int[SurfaceData.COLUMNS];
    private final int[] corners = new int[SurfaceData.COLUMNS * 4];
    private final int[] floorCorners = new int[SurfaceData.COLUMNS * 4];
    private final int[] flatCorners = new int[4];

    /** What a detail batch was built for; any change means building it again. */
    private record View(
            String surfaceKey,
            double centerX,
            double centerZ,
            double ppb,
            int width,
            int height,
            int alpha,
            TexturedColorizer colorizer,
            BlockAppearance look,
            GpuTextureView atlas) {}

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
            float mapAlpha) {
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
        // Resolving every column is costly at this zoom, so a still view (the usual case) reuses
        // the last batch; it is rebuilt when the view, the fade or a visible tile changes.
        boolean tilesChanged =
                tilesChanged(
                        store,
                        surfaceKey,
                        MapTile.tileCoord(minBx >> 4),
                        MapTile.tileCoord(maxBx >> 4),
                        MapTile.tileCoord(minBz >> 4),
                        MapTile.tileCoord(maxBz >> 4));
        View view =
                new View(
                        surfaceKey,
                        viewCenterX,
                        viewCenterZ,
                        ppb,
                        width,
                        height - top,
                        alpha,
                        colorizer,
                        look,
                        atlas);
        if (tilesChanged || !view.equals(currentView)) {
            currentView = view;
            // Built into the other batch: the one drawn last frame is left untouched.
            batchIndex ^= 1;
            build(
                    batches[batchIndex],
                    store,
                    surfaceKey,
                    loadedTiles,
                    colorizer,
                    atlas,
                    width,
                    height,
                    top,
                    viewCenterX,
                    viewCenterZ,
                    cxScreen,
                    cyScreen,
                    ppb,
                    alpha,
                    minBx,
                    maxBx,
                    minBz,
                    maxBz);
        }
        MapDetailBatch batch = batches[batchIndex];
        if (!batch.isEmpty()) {
            ((GuiGraphicsExtractorAccessor) graphics).pocket$guiRenderState().addGuiElement(batch);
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

    /** Drops the close-up layer while it is not drawn, so its arrays do not stay at their peak. */
    void release() {
        if (currentView == null) return;
        currentView = null;
        tiles = new MapTile[0];
        versions = new int[0];
        for (MapDetailBatch batch : batches) batch.release();
    }

    /** Records the visible tiles and their versions; true when any differs from last time. */
    private boolean tilesChanged(
            MapTileStore store, String surfaceKey, int minTx, int maxTx, int minTz, int maxTz) {
        int count = (maxTx - minTx + 1) * (maxTz - minTz + 1);
        boolean changed = count != tiles.length;
        if (changed) {
            tiles = new MapTile[count];
            versions = new int[count];
        }
        int i = 0;
        for (int tz = minTz; tz <= maxTz; tz++) {
            for (int tx = minTx; tx <= maxTx; tx++, i++) {
                MapTile tile = store.peekLoadedTile(surfaceKey, tx, tz);
                int version = tile == null ? 0 : tile.version();
                if (tile != tiles[i] || version != versions[i]) {
                    tiles[i] = tile;
                    versions[i] = version;
                    changed = true;
                }
            }
        }
        return changed;
    }

    private void build(
            MapDetailBatch batch,
            MapTileStore store,
            String surfaceKey,
            MapTile.Tiles loadedTiles,
            TexturedColorizer colorizer,
            GpuTextureView atlas,
            int width,
            int height,
            int top,
            double viewCenterX,
            double viewCenterZ,
            double cxScreen,
            double cyScreen,
            double ppb,
            int alpha,
            int minBx,
            int maxBx,
            int minBz,
            int maxBz) {
        BlockAppearance look = colorizer.appearance();
        batch.begin(atlas, new ScreenRectangle(0, top, width, Math.max(1, height - top)));
        float[] plain = look.plainUv();
        TexturedColorizer.Columns cols = this.columns;
        for (int cz = minBz >> 4; cz <= maxBz >> 4; cz++) {
            for (int cx = minBx >> 4; cx <= maxBx >> 4; cx++) {
                MapTile tile =
                        store.peekLoadedTile(
                                surfaceKey, MapTile.tileCoord(cx), MapTile.tileCoord(cz));
                if (tile == null) continue;
                int localIdx = MapTile.localIndex(cx, cz);
                int off = tile.chunkDataOffset(localIdx);
                if (off < 0) continue;
                byte[] colors = tile.colorsArray();
                int[] blocks = tile.blocksArray();
                if (blocks == null) continue;
                System.arraycopy(colors, off, packed, 0, SurfaceData.COLUMNS);
                tile.reliefWindows(localIdx, loadedTiles, surface, floor);
                SurfaceData.relief(surface, shade);
                SurfaceData.relief(floor, floorShade);
                SurfaceData.reliefCorners(surface, corners);
                SurfaceData.reliefCorners(floor, floorCorners);
                colorizer.resolve(
                        packed,
                        blocks,
                        tile.floorsArray(),
                        off,
                        shade,
                        floorShade,
                        cx << 4,
                        cz << 4,
                        cols);
                for (int i = 0; i < SurfaceData.COLUMNS; i++) {
                    if (packed[i] == 0) continue;
                    int bx = (cx << 4) | (i & 15);
                    int bz = (cz << 4) | (i >>> 4);
                    if (bx < minBx || bx > maxBx || bz < minBz || bz > maxBz) continue;
                    double ox = cxScreen + (bx - viewCenterX) * ppb;
                    double oy = cyScreen + (bz - viewCenterZ) * ppb;
                    int colShade = cols.shade[i];
                    int ground = cols.ground[i];
                    int surface = cols.surface[i];
                    int floorPlant = cols.floorTop[i];
                    float cover = cols.waterCover[i];
                    if (cover == 0.0f
                            && cols.floor[i] != 0
                            && surface != 0
                            && !look.onGround(surface)) {
                        // A see-through block over the block under it (glass, a pane, leaves...):
                        // that block first, showing through the gaps and see-through pixels.
                        addFaces(
                                batch,
                                look.topFaces(cols.floor[i], bx, bz),
                                ox,
                                oy,
                                ppb,
                                alpha,
                                cols.floorTint[i],
                                floorCorners,
                                i * 4);
                        if (floorPlant != 0) {
                            addPlant(
                                    batch,
                                    look,
                                    floorPlant,
                                    false,
                                    bx,
                                    bz,
                                    ox,
                                    oy,
                                    ppb,
                                    alpha,
                                    cols.floorTopTint[i],
                                    cols.floorShade[i],
                                    floorCorners,
                                    i * 4,
                                    plain);
                        }
                        addFaces(
                                batch,
                                look.topFaces(surface, bx, bz),
                                ox,
                                oy,
                                ppb,
                                alpha,
                                cols.surfaceTint[i],
                                corners,
                                i * 4);
                        continue;
                    }
                    if (cover > 0.0f) {
                        // Water over a known floor: the floor's texture, under the water's color.
                        addFaces(
                                batch,
                                look.topFaces(cols.floor[i], bx, bz),
                                ox,
                                oy,
                                ppb,
                                alpha,
                                cols.floorTint[i],
                                floorCorners,
                                i * 4);
                        int water =
                                TexturedColorizer.multiply(
                                        look.topColor(ground),
                                        TexturedColorizer.multiply(cols.groundTint[i], colShade));
                        if (floorPlant != 0) {
                            // Kelp, seagrass: the water between them and the seabed, then the
                            // plant seen from above.
                            int sa = Math.round(alpha * cols.seabedCover[i]);
                            batch.rect(
                                    (float) ox,
                                    (float) oy,
                                    (float) (ox + ppb),
                                    (float) (oy + ppb),
                                    plain[0],
                                    plain[1],
                                    plain[2],
                                    plain[3],
                                    (sa << 24) | (water & 0xFFFFFF));
                            addPlant(
                                    batch,
                                    look,
                                    floorPlant,
                                    true,
                                    bx,
                                    bz,
                                    ox,
                                    oy,
                                    ppb,
                                    alpha,
                                    cols.floorTopTint[i],
                                    cols.floorShade[i],
                                    floorCorners,
                                    i * 4,
                                    plain);
                        }
                        int a = Math.round(alpha * cover);
                        batch.rect(
                                (float) ox,
                                (float) oy,
                                (float) (ox + ppb),
                                (float) (oy + ppb),
                                plain[0],
                                plain[1],
                                plain[2],
                                plain[3],
                                (a << 24) | (water & 0xFFFFFF));
                    } else if (ground != 0) {
                        // Water darkens evenly with its depth; everything else shades by corner.
                        boolean water =
                                (packed[i] & 0xFF) >> 2 == MapColor.WATER.id
                                        && SurfaceData.floorDepth(tile.floorsArray()[off + i]) > 0;
                        if (water) Arrays.fill(flatCorners, colShade & 0xFF);
                        // The ground under a decoration is its recorded floor when known.
                        boolean onFloor = !water && ground == cols.floor[i];
                        addFaces(
                                batch,
                                look.topFaces(ground, bx, bz),
                                ox,
                                oy,
                                ppb,
                                alpha,
                                cols.groundTint[i],
                                water ? flatCorners : onFloor ? floorCorners : corners,
                                water ? 0 : i * 4);
                    }
                    int deco = cols.top[i];
                    if (deco != 0) {
                        addPlant(
                                batch,
                                look,
                                deco,
                                false,
                                bx,
                                bz,
                                ox,
                                oy,
                                ppb,
                                alpha,
                                cols.topTint[i],
                                colShade,
                                corners,
                                i * 4,
                                plain);
                    }
                }
            }
        }
    }

    /**
     * Adds a decoration (or a plant recorded as a floor) over what is already drawn: flowers as a
     * spot of their petal color, other plants of upright planes as a tint of their color (or, when
     * {@code tilted}, as their leaves seen from above and a little to the south: kelp, seagrass),
     * and anything else as its top faces. {@code shade} is an opaque gray multiplier.
     */
    private static void addPlant(
            MapDetailBatch batch,
            BlockAppearance look,
            int plant,
            boolean tilted,
            int bx,
            int bz,
            double ox,
            double oy,
            double ppb,
            int alpha,
            int tint,
            int shade,
            int[] corners,
            int cornerOff,
            float[] plain) {
        if (look.petals(plant)) {
            addPetals(batch, look, plant, bx, bz, ox, oy, ppb, alpha, shade, plain);
        } else if (look.coverage(plant) == 0.0f && tilted) {
            addFaces(batch, look.tiltedFaces(plant), ox, oy, ppb, alpha, tint, corners, cornerOff);
        } else if (tilted) {
            // Under water, kept inside its block: what hangs over the water around it would be
            // drawn over that water rather than under it (coral fans).
            addFaces(
                    batch,
                    inside(look.topFaces(plant, bx, bz)),
                    ox,
                    oy,
                    ppb,
                    alpha,
                    tint,
                    corners,
                    cornerOff);
        } else if (look.coverage(plant) == 0.0f) {
            // Grass, crops and other cross-shaped plants: a tint over the ground.
            int color =
                    TexturedColorizer.multiply(
                            look.accentColor(plant), TexturedColorizer.multiply(tint, shade));
            int a = Math.round(alpha * look.decorationWeight(plant));
            batch.rect(
                    (float) ox,
                    (float) oy,
                    (float) (ox + ppb),
                    (float) (oy + ppb),
                    plain[0],
                    plain[1],
                    plain[2],
                    plain[3],
                    (a << 24) | (color & 0xFFFFFF));
        } else {
            addFaces(
                    batch,
                    look.topFaces(plant, bx, bz),
                    ox,
                    oy,
                    ppb,
                    alpha,
                    tint,
                    corners,
                    cornerOff);
        }
    }

    /** Faces with their corners pulled inside their block. */
    private static BlockAppearance.TopFace[] inside(BlockAppearance.TopFace[] faces) {
        BlockAppearance.TopFace[] out = faces;
        for (int f = 0; f < faces.length; f++) {
            float[] c = faces[f].corners();
            boolean outside = false;
            for (int v = 0; v < 4 && !outside; v++) {
                outside = c[v * 4] < 0 || c[v * 4] > 1 || c[v * 4 + 1] < 0 || c[v * 4 + 1] > 1;
            }
            if (!outside) continue;
            if (out == faces) out = faces.clone();
            float[] clamped = c.clone();
            for (int v = 0; v < 4; v++) {
                clamped[v * 4] = Math.clamp(c[v * 4], 0.0f, 1.0f);
                clamped[v * 4 + 1] = Math.clamp(c[v * 4 + 1], 0.0f, 1.0f);
            }
            BlockAppearance.TopFace face = faces[f];
            out[f] =
                    new BlockAppearance.TopFace(
                            clamped, face.tintIndex(), face.height(), face.sprite());
        }
        return out;
    }

    /**
     * Adds a block's top faces, shaded per vertex between the column's corner brightnesses ({@link
     * SurfaceData#reliefCorners}, from {@code corners[cornerOff]}) so steps shade like smooth
     * lighting.
     */
    private static void addFaces(
            MapDetailBatch batch,
            BlockAppearance.TopFace[] faces,
            double ox,
            double oy,
            double ppb,
            int alpha,
            int tint,
            int[] corners,
            int cornerOff) {
        float nw = corners[cornerOff];
        float ne = corners[cornerOff + 1];
        float sw = corners[cornerOff + 2];
        float se = corners[cornerOff + 3];
        int[] levels = new int[4];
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
                int color = tinted ? TexturedColorizer.multiply(tint, shade) : shade;
                batch.vertex(
                        (float) (ox + c[v * 4] * ppb),
                        (float) (oy + c[v * 4 + 1] * ppb),
                        c[v * 4 + 2],
                        c[v * 4 + 3],
                        (alpha << 24) | (color & 0xFFFFFF));
            }
        }
    }

    /** A flower seen from above: a small rounded spot of its petal color, nudged per position. */
    private static void addPetals(
            MapDetailBatch batch,
            BlockAppearance look,
            int state,
            int bx,
            int bz,
            double ox,
            double oy,
            double ppb,
            int alpha,
            int shade,
            float[] plain) {
        int hash = bx * 73_856_093 ^ bz * 19_349_663;
        double dx = (((hash >>> 4) & 7) - 3.5) / 16.0 * 0.8;
        double dz = (((hash >>> 8) & 7) - 3.5) / 16.0 * 0.8;
        int color =
                (alpha << 24)
                        | (TexturedColorizer.multiply(look.accentColor(state), shade) & 0xFFFFFF);
        double px = 1.0 / 16.0;
        double x0 = ox + (0.5 + dx) * ppb;
        double y0 = oy + (0.5 + dz) * ppb;
        // A plus of two rectangles reads as a round blossom at any size.
        batch.rect(
                (float) (x0 - 3 * px * ppb),
                (float) (y0 - 2 * px * ppb),
                (float) (x0 + 3 * px * ppb),
                (float) (y0 + 2 * px * ppb),
                plain[0],
                plain[1],
                plain[2],
                plain[3],
                color);
        batch.rect(
                (float) (x0 - 2 * px * ppb),
                (float) (y0 - 3 * px * ppb),
                (float) (x0 + 2 * px * ppb),
                (float) (y0 - 2 * px * ppb),
                plain[0],
                plain[1],
                plain[2],
                plain[3],
                color);
        batch.rect(
                (float) (x0 - 2 * px * ppb),
                (float) (y0 + 2 * px * ppb),
                (float) (x0 + 2 * px * ppb),
                (float) (y0 + 3 * px * ppb),
                plain[0],
                plain[1],
                plain[2],
                plain[3],
                color);
    }
}
