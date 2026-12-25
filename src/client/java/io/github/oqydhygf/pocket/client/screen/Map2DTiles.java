package io.github.oqydhygf.pocket.client.screen;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import io.github.oqydhygf.pocket.client.map.MapLighting;
import io.github.oqydhygf.pocket.client.map.MapTileTextures;
import io.github.oqydhygf.pocket.client.mixin.GuiGraphicsExtractorAccessor;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import org.joml.Matrix3x2f;
import org.jspecify.annotations.Nullable;

/** Shared 2D map tile rendering, lighting, and coordinate helpers for {@link MapScreen} and HUD. */
final class Map2DTiles {
    static final int CANVAS_BG = 0xFF101215;

    private Map2DTiles() {}

    /** Store key of the map shown: the dimension's caverns when enabled on a ceiling dimension. */
    static String surfaceKey(String dimension, boolean caverns) {
        return caverns ? MapTileStore.cavesKey(dimension) : dimension;
    }

    /**
     * Target darkness for the 2D map, 0 (day) to 1 (night), from {@code mapTime} and the player's
     * current dimension when it matches {@code dimension}.
     */
    static double targetDarkness(
            @Nullable ClientLevel level, @Nullable String dimension, String timeSetting) {
        if (PocketSettings.MAP_TIME_NIGHT.equals(timeSetting)) return 1.0;
        if (PocketSettings.MAP_TIME_DAY.equals(timeSetting)) return 0.0;
        if (level == null || !level.dimension().identifier().toString().equals(dimension)) {
            return 0.0;
        }
        return MapLighting.worldDarkness(level);
    }

    /** A GUI coordinate snapped to the nearest whole screen pixel for crisp marker alignment. */
    static double onScreenPixel(double coordinate, double guiScale) {
        double scale = Math.max(1.0, guiScale);
        return Math.round(coordinate * scale) / scale;
    }

    /**
     * Draws a map image over an exact (unrounded) screen rectangle, lit by the block light encoded
     * in its alpha channel through {@link MapLighting#PIPELINE}.
     */
    static void blitMap(
            GuiGraphicsExtractor graphics,
            GpuTextureView view,
            GpuSampler sampler,
            float x0,
            float y0,
            float x1,
            float y1,
            float u0,
            float u1,
            float v0,
            float v1,
            float alpha,
            float darkness,
            ScreenRectangle scissor) {
        blitImage(
                graphics,
                MapLighting.PIPELINE,
                MapLighting.vertexColor(alpha, darkness),
                view,
                sampler,
                x0,
                y0,
                x1,
                y1,
                u0,
                u1,
                v0,
                v1,
                scissor);
    }

    /**
     * Draws an image over an exact (unrounded) screen rectangle clipped to {@code scissor}. Placed
     * through the pose because vanilla GUI blit methods snap coordinates to whole GUI pixels.
     */
    static void blitImage(
            GuiGraphicsExtractor graphics,
            RenderPipeline pipeline,
            int color,
            GpuTextureView view,
            GpuSampler sampler,
            float x0,
            float y0,
            float x1,
            float y1,
            float u0,
            float u1,
            float v0,
            float v1,
            ScreenRectangle scissor) {
        Matrix3x2f pose = new Matrix3x2f(graphics.pose()).translate(x0, y0).scale(x1 - x0, y1 - y0);
        ((GuiGraphicsExtractorAccessor) graphics)
                .pocket$guiRenderState()
                .addGuiElement(
                        new BlitRenderState(
                                pipeline,
                                TextureSetup.singleTexture(view, sampler),
                                pose,
                                0,
                                0,
                                1,
                                1,
                                u0,
                                u1,
                                v0,
                                v1,
                                color,
                                scissor));
    }

    /** While zoomed out, pending changes reach the downsampled levels at most this often. */
    private static final long LOD_NUDGE_NANOS = 1_000_000_000L;

    /**
     * Brings up to {@code tiles} changed tiles into the downsampled levels while one of them is
     * shown. Returns when that last happened, {@code lastNanos} if not now.
     */
    static long nudgeLods(MapTileStore store, int level, long lastNanos, int tiles) {
        long now = System.nanoTime();
        if (level <= 0 || now - lastNanos < LOD_NUDGE_NANOS || !store.hasPendingLodWork())
            return lastNanos;
        store.rebuildLodsSoon(tiles);
        return now;
    }

    /**
     * Returns the GPU texture for a tile at ({@code lod}, {@code tx}, {@code tz}), scheduling a
     * local disk load when {@code read} is true and the tile is not yet resident.
     */
    static @Nullable GpuTextureView resolveTileTexture(
            MapTileStore store,
            MapTileTextures textures,
            String surfaceKey,
            int lod,
            int tx,
            int tz,
            boolean closeUp,
            boolean read) {
        MapTileStore.TileKey key = new MapTileStore.TileKey(surfaceKey, lod, tx, tz);
        // Already drawn from what the tile holds: drawn as it is, the tile neither read nor drawn
        // again. Up close, the block textures drawn over it need the tile itself.
        GpuTextureView clean = textures.cleanView(store, key);
        if (clean != null) {
            if (closeUp && read && store.getLoadedTile(surfaceKey, tx, tz) == null) {
                store.requestViewTileAsync(surfaceKey, 0, tx, tz);
            }
            return clean;
        }
        if (lod == 0) {
            MapTile tile = store.getLoadedTile(surfaceKey, tx, tz);
            if (tile == null) {
                // Tile is reloading from disk: its last uploaded image is still correct.
                if (read) store.requestViewTileAsync(surfaceKey, 0, tx, tz);
                return textures.peekTextureView(key);
            }
            GpuTextureView view = textures.textureForLevel0(store, key, tile);
            return view != null ? view : textures.peekTextureView(key);
        }
        MapTileStore.LodTile lodTile = store.getLoadedLod(surfaceKey, lod, tx, tz);
        if (lodTile == null) {
            if (read) store.requestViewTileAsync(surfaceKey, lod, tx, tz);
            return textures.peekTextureView(key);
        }
        GpuTextureView view = textures.textureForLod(store, key, lodTile);
        return view != null ? view : textures.peekTextureView(key);
    }

    /** A resolved coarser LOD placeholder tile with its texture sub-rectangle. */
    record CoarseTile(GpuTextureView view, float u0, float u1, float v0, float v1) {}

    /**
     * Finds an already-resident or GPU-cached coarser LOD tile as a placeholder while the target
     * tile loads from disk. Never triggers extra disk loads for coarser levels when viewing LOD 0.
     */
    static @Nullable CoarseTile findCoarseFallback(
            MapTileStore store,
            MapTileTextures textures,
            String surfaceKey,
            int targetLod,
            int tx,
            int tz,
            boolean read) {
        for (int coarse = targetLod + 1; coarse <= MapTileStore.MAX_LOD; coarse++) {
            int shift = coarse - targetLod;
            int ctx = tx >> shift;
            int ctz = tz >> shift;
            MapTileStore.TileKey cKey = new MapTileStore.TileKey(surfaceKey, coarse, ctx, ctz);
            GpuTextureView view = textures.peekTextureView(cKey);
            if (view == null) {
                MapTileStore.LodTile lodTile = store.getLoadedLod(surfaceKey, coarse, ctx, ctz);
                if (lodTile != null) {
                    view = textures.textureForLod(store, cKey, lodTile);
                } else if (read && targetLod > 0 && coarse == targetLod + 1) {
                    store.requestViewTileAsync(surfaceKey, coarse, ctx, ctz);
                }
            }
            if (view != null) {
                int span = 1 << shift;
                int subX = tx - (ctx << shift);
                int subZ = tz - (ctz << shift);
                return new CoarseTile(
                        view,
                        subX / (float) span,
                        (subX + 1) / (float) span,
                        subZ / (float) span,
                        (subZ + 1) / (float) span);
            }
        }
        return null;
    }

    /**
     * Draws an already-resident or GPU-cached coarser LOD tile as a placeholder while the target
     * tile loads from disk. Never triggers extra disk loads for coarser levels when viewing LOD 0.
     */
    static void drawCoarseFallback(
            GuiGraphicsExtractor graphics,
            MapTileStore store,
            MapTileTextures textures,
            String surfaceKey,
            GpuSampler sampler,
            int targetLod,
            int tx,
            int tz,
            float sx0,
            float sy0,
            float sx1,
            float sy1,
            float alpha,
            float darkness,
            ScreenRectangle scissor,
            boolean read) {
        CoarseTile coarse =
                findCoarseFallback(store, textures, surfaceKey, targetLod, tx, tz, read);
        if (coarse != null) {
            blitMap(
                    graphics,
                    coarse.view(),
                    sampler,
                    sx0,
                    sy0,
                    sx1,
                    sy1,
                    coarse.u0(),
                    coarse.u1(),
                    coarse.v0(),
                    coarse.v1(),
                    alpha,
                    darkness,
                    scissor);
        }
    }
}
