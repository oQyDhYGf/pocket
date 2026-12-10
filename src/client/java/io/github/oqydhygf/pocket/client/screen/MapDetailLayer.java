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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.data.AtlasIds;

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
 * its base) is drawn after every column, so it lies over them whichever side it hangs over.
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
    private final int[] glassCorners = new int[4];
    private final List<Overhang> overhangs = new ArrayList<>();

    /**
     * The top faces of a column's top block, some hanging over the blocks beside it, to be drawn
     * after every column: where {@link Cell#at} put that column, and its corner brightnesses.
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

    /** What a detail batch was built for; any change means building it again. */
    private record View(
            String surfaceKey,
            double centerX,
            double centerZ,
            double ppb,
            int width,
            int height,
            int alpha,
            float darkness,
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
                        darkness,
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
                    darkness,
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
            float darkness,
            int minBx,
            int maxBx,
            int minBz,
            int maxBz) {
        BlockAppearance look = colorizer.appearance();
        batch.begin(atlas, new ScreenRectangle(0, top, width, Math.max(1, height - top)));
        Cell cell = new Cell(batch, look, ppb, alpha, darkness);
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
                int[] columnWords = tile.columnsArray();
                int[] layers = tile.layersOf(localIdx);
                System.arraycopy(colors, off, packed, 0, SurfaceData.COLUMNS);
                tile.reliefWindows(localIdx, loadedTiles, surface, floor);
                SurfaceData.relief(surface, shade);
                SurfaceData.relief(floor, floorShade);
                SurfaceData.reliefCorners(surface, corners);
                SurfaceData.levelGlass(surface, blocks, off, shade, corners);
                SurfaceData.reliefCorners(floor, floorCorners);
                colorizer.resolve(
                        packed,
                        blocks,
                        columnWords,
                        layers,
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
                    cell.at(
                            bx,
                            bz,
                            cxScreen + (bx - viewCenterX) * ppb,
                            cyScreen + (bz - viewCenterZ) * ppb,
                            SurfaceData.columnLight(columnWords[off + i]));
                    drawColumn(cell, look, cols, i, packed[i]);
                }
            }
        }
        for (Overhang o : overhangs) {
            cell.at(o.bx(), o.bz(), o.ox(), o.oy(), o.light());
            cell.faces(o.faces(), o.tint(), o.corners(), 0);
        }
        overhangs.clear();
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
                                        faces,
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
        private final MapDetailBatch batch;
        private final BlockAppearance look;
        private final float[] plain;
        private final double ppb;
        private final int alpha;
        private final float darkness;
        private final int[] levels = new int[4];
        private int bx;
        private int bz;
        private double ox;
        private double oy;
        private int light;

        Cell(MapDetailBatch batch, BlockAppearance look, double ppb, int alpha, float darkness) {
            this.batch = batch;
            this.look = look;
            this.plain = look.plainUv();
            this.ppb = ppb;
            this.alpha = alpha;
            this.darkness = darkness;
        }

        /**
         * Moves to block column {@code (bx, bz)}, whose north-west corner is on screen at (ox, oy),
         * lit by block light {@code light}.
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
        BlockAppearance.TopFace[] out = faces;
        for (int f = 0; f < faces.length; f++) {
            float[] c = faces[f].corners();
            boolean outside = false;
            for (int v = 0; v < 4 && !outside; v++) {
                outside = c[v * 4] < 0 || c[v * 4] > 1 || c[v * 4 + 1] < 0 || c[v * 4 + 1] > 1;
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
                float x = Math.clamp(c[v * 4], 0.0f, 1.0f);
                float z = Math.clamp(c[v * 4 + 1], 0.0f, 1.0f);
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
