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
 * and see-through pixels (glass, panes, leaves); glass lies over it as a level pane, blurring its
 * relief. Each column is lit by its block light, from day to night, like the map image under it
 * ({@link MapLighting}).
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
    private final int[] glassCorners = new int[4];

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
                int[] floors = tile.floorsArray();
                System.arraycopy(colors, off, packed, 0, SurfaceData.COLUMNS);
                tile.reliefWindows(localIdx, loadedTiles, surface, floor);
                SurfaceData.relief(surface, shade);
                SurfaceData.relief(floor, floorShade);
                SurfaceData.reliefCorners(surface, corners);
                SurfaceData.levelGlass(surface, blocks, off, shade, corners);
                SurfaceData.reliefCorners(floor, floorCorners);
                colorizer.resolve(
                        packed, blocks, floors, off, shade, floorShade, cx << 4, cz << 4, cols);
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
                            SurfaceData.floorLight(floors[off + i]));
                    int corner = i * 4;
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
                        // that block first, showing through the gaps and see-through pixels. Under
                        // a top of opaque pixels throughout (slabs, stairs) nothing shows.
                        boolean glass = look.isGlass(surface);
                        boolean hidden = look.coverage(surface) >= 1.0f && !glass;
                        int[] under = floorCorners;
                        int underOff = corner;
                        if (glass) {
                            // Glass blurs the relief of what lies under it.
                            for (int k = 0; k < 4; k++) {
                                glassCorners[k] =
                                        TexturedColorizer.throughGlass(
                                                floorCorners[corner + k], colShade & 0xFF);
                            }
                            under = glassCorners;
                            underOff = 0;
                        }
                        if (!hidden) {
                            cell.faces(
                                    look.topFaces(cols.floor[i], bx, bz),
                                    cols.floorTint[i],
                                    under,
                                    underOff);
                        }
                        if (!hidden && floorPlant != 0) {
                            cell.decoration(
                                    floorPlant,
                                    cols.floorTopTint[i],
                                    cols.floorShade[i],
                                    under,
                                    underOff);
                        }
                        cell.faces(
                                look.topFaces(surface, bx, bz),
                                cols.surfaceTint[i],
                                corners,
                                corner);
                        continue;
                    }
                    if (cover > 0.0f) {
                        // Water over a known floor: the floor's texture, under the water's color.
                        cell.faces(
                                look.topFaces(cols.floor[i], bx, bz),
                                cols.floorTint[i],
                                floorCorners,
                                corner);
                        int water =
                                TexturedColorizer.multiply(
                                        look.topColor(ground),
                                        TexturedColorizer.multiply(cols.groundTint[i], colShade));
                        if (floorPlant != 0) {
                            // Kelp, seagrass: the water between them and the seabed, then the
                            // plant seen from above.
                            cell.fill(water, cols.seabedCover[i]);
                            cell.submerged(
                                    floorPlant,
                                    cols.floorTopTint[i],
                                    cols.floorShade[i],
                                    floorCorners,
                                    corner);
                        }
                        cell.fill(water, cover);
                    } else if (ground != 0) {
                        // Water darkens evenly with its depth; everything else shades by corner.
                        boolean water =
                                (packed[i] & 0xFF) >> 2 == MapColor.WATER.id
                                        && SurfaceData.floorDepth(floors[off + i]) > 0;
                        if (water) Arrays.fill(flatCorners, colShade & 0xFF);
                        // The ground under a decoration is its recorded floor when known.
                        boolean onFloor = !water && ground == cols.floor[i];
                        cell.faces(
                                look.topFaces(ground, bx, bz),
                                cols.groundTint[i],
                                water ? flatCorners : onFloor ? floorCorners : corners,
                                water ? 0 : corner);
                    }
                    int deco = cols.top[i];
                    if (deco != 0)
                        cell.decoration(deco, cols.topTint[i], colShade, corners, corner);
                }
            }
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
