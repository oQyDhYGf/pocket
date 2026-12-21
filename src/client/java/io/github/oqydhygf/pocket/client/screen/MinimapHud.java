package io.github.oqydhygf.pocket.client.screen;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.map.MapClientService;
import io.github.oqydhygf.pocket.client.map.MapLighting;
import io.github.oqydhygf.pocket.client.map.MapTileTextures;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.client.waypoint.MarkerIcons;
import io.github.oqydhygf.pocket.client.waypoint.Waypoint;
import io.github.oqydhygf.pocket.client.waypoint.WaypointStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import java.util.List;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;

/**
 * Local-only north-up HUD minimap reusing the 2D tile texture cache and {@link MapLighting}. Reads
 * only live-recorded and disk-cached tiles and never sends server fill or refresh requests.
 */
public final class MinimapHud {
    static final int MARGIN = 8;
    static final int BORDER = 1;
    static final float PLAYER_ARROW_SCALE = 0.65F;
    static final float WAYPOINT_SCALE = 0.75F;
    static final double WAYPOINT_EDGE_INSET = 6.0;
    private static final long LOD_NUDGE_NANOS = 1_000_000_000L;
    private static final int LOD_NUDGE_TILES = 8;

    private static int shownLevel;
    private static long lastLodNudgeNanos;

    private MinimapHud() {}

    /** Inner map area on screen in GUI pixels (border sits {@value #BORDER} px outside it). */
    record Rect(int x, int y, int size) {
        int right() {
            return x + size;
        }

        int bottom() {
            return y + size;
        }

        double centerX() {
            return x + size * 0.5;
        }

        double centerY() {
            return y + size * 0.5;
        }
    }

    /** Projected GUI coordinate on the minimap and whether it was clamped to the frame edge. */
    record Point(double x, double y, boolean clamped) {}

    /**
     * Computes the minimap inner rectangle for the chosen corner, keeping its outer border inside
     * {@value #MARGIN} px of the screen edges. Top right drops below {@code topRightOffset} when
     * positive (status effects, scan progress, or map sync).
     */
    static Rect bounds(
            int guiWidth, int guiHeight, int requestedSize, String corner, int topRightOffset) {
        int maxSize = Math.max(1, Math.min(guiWidth, guiHeight) - 2 * (MARGIN + BORDER));
        int size = Math.clamp(requestedSize, 1, maxSize);
        int left = MARGIN + BORDER;
        int right = Math.max(left, guiWidth - MARGIN - BORDER - size);
        int top = MARGIN + BORDER;
        int bottom = Math.max(top, guiHeight - MARGIN - BORDER - size);
        if (PocketSettings.MINIMAP_TOP_RIGHT.equals(corner)) {
            int y = topRightOffset > 0 ? Math.max(top, topRightOffset + 6 + BORDER) : top;
            return new Rect(right, Math.min(y, bottom), size);
        }
        if (PocketSettings.MINIMAP_BOTTOM_LEFT.equals(corner)) {
            return new Rect(left, bottom, size);
        }
        if (PocketSettings.MINIMAP_BOTTOM_RIGHT.equals(corner)) {
            return new Rect(right, bottom, size);
        }
        return new Rect(left, top, size);
    }

    /** Blocks covered by one real screen pixel at the given GUI-pixel zoom and GUI scale. */
    static double blocksPerScreenPixel(double blocksPerGuiPixel, double guiScale) {
        return blocksPerGuiPixel / Math.max(1.0, guiScale);
    }

    /** Selects the pyramid LOD level matching {@link MapLevels} for the minimap scale. */
    static int selectLod(double blocksPerGuiPixel, double guiScale, int currentLod) {
        return MapLevels.level(blocksPerScreenPixel(blocksPerGuiPixel, guiScale), currentLod);
    }

    /** Projects a world column onto GUI coordinates inside the north-up minimap frame. */
    static Point project(
            double worldX,
            double worldZ,
            double centerX,
            double centerZ,
            double blocksPerGuiPixel,
            Rect frame) {
        double ppb = 1.0 / blocksPerGuiPixel;
        return new Point(
                frame.centerX() + (worldX - centerX) * ppb,
                frame.centerY() + (worldZ - centerZ) * ppb,
                false);
    }

    /**
     * Projects a world column onto the minimap, radially clamping out-of-frame points onto the
     * square boundary inset by {@code inset} GUI pixels so their bearing remains accurate.
     */
    static Point projectClamped(
            double worldX,
            double worldZ,
            double centerX,
            double centerZ,
            double blocksPerGuiPixel,
            Rect frame,
            double inset) {
        double ppb = 1.0 / blocksPerGuiPixel;
        double dx = (worldX - centerX) * ppb;
        double dy = (worldZ - centerZ) * ppb;
        double half = Math.max(0.0, frame.size * 0.5 - inset);
        double maxAbs = Math.max(Math.abs(dx), Math.abs(dy));
        if (maxAbs <= half || maxAbs == 0.0) {
            return new Point(frame.centerX() + dx, frame.centerY() + dy, false);
        }
        double scale = half / maxAbs;
        return new Point(frame.centerX() + dx * scale, frame.centerY() + dy * scale, true);
    }

    /** Returns {@code {minTx, maxTx, minTz, maxTz}} covering the minimap at {@code lod}. */
    static int[] tileRange(
            double centerX, double centerZ, double blocksPerGuiPixel, int size, int lod) {
        double half = size * 0.5 * blocksPerGuiPixel;
        int tileBlocks = MapTile.TILE_PIXELS << lod;
        return new int[] {
            Math.floorDiv((int) Math.floor(centerX - half), tileBlocks),
            Math.floorDiv((int) Math.floor(centerX + half), tileBlocks),
            Math.floorDiv((int) Math.floor(centerZ - half), tileBlocks),
            Math.floorDiv((int) Math.floor(centerZ + half), tileBlocks)
        };
    }

    /** Builds a local disk-priority viewport centered on the player at {@code lod}. */
    static MapTileStore.Viewport viewport(
            String surfaceKey,
            double centerX,
            double centerZ,
            double blocksPerGuiPixel,
            int size,
            int lod) {
        double half = size * 0.5 * blocksPerGuiPixel;
        return new MapTileStore.Viewport(
                surfaceKey, centerX, centerZ, half, half, centerX, centerZ, half, half, lod);
    }

    public static void extractHud(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        Minecraft client = Minecraft.getInstance();
        MapClientService map = PocketClient.map();
        PocketSettings settings = PocketClient.settings();
        if (map == null || settings == null) return;
        Screen screen = client.gui.screen();
        boolean mapScreenOpen = screen != null && OverlayScreen.root(screen) instanceof MapScreen;
        MapTileStore store = map.store();
        if (!map.isMinimapVisible(client) || store == null) {
            if (!mapScreenOpen) map.setMinimapViewport(null, false);
            return;
        }

        String corner = settings.minimapCorner.get();
        int topRightOffset = 0;
        if (PocketSettings.MINIMAP_TOP_RIGHT.equals(corner)) {
            topRightOffset = BlockScanner.effectRowsBottom(client);
            BlockScanner scans = PocketClient.scans();
            if (scans != null) topRightOffset = Math.max(topRightOffset, scans.hudBottom());
            topRightOffset = Math.max(topRightOffset, MapSyncHud.hudBottom());
        }
        Rect frame =
                bounds(
                        graphics.guiWidth(),
                        graphics.guiHeight(),
                        settings.minimapSize.get().intValue(),
                        corner,
                        topRightOffset);

        // Pin tiles for this rendered frame (only reached when no screen, including MapScreen, is
        // open).
        store.advanceEpoch();
        store.drainCompleted();
        MapTileTextures textures = map.textures();
        textures.beginFrame();

        double blocksPerGuiPixel = settings.minimapZoom.get();
        double ppb = 1.0 / blocksPerGuiPixel;
        double guiScale = client.getWindow().getGuiScale();
        double bpsp = blocksPerScreenPixel(blocksPerGuiPixel, guiScale);
        int desiredLod = selectLod(blocksPerGuiPixel, guiScale, shownLevel);
        shownLevel = desiredLod;

        String dim = client.level.dimension().identifier().toString();
        boolean caverns = settings.mapCaverns.get() && client.level.dimensionType().hasCeiling();
        String surfaceKey = Map2DTiles.surfaceKey(dim, caverns);
        double centerX = client.player.getX();
        double centerZ = client.player.getZ();
        map.setMinimapViewport(
                viewport(surfaceKey, centerX, centerZ, blocksPerGuiPixel, frame.size, desiredLod),
                false);

        long nowNanos = System.nanoTime();
        if (desiredLod > 0
                && nowNanos - lastLodNudgeNanos >= LOD_NUDGE_NANOS
                && store.hasPendingLodWork()) {
            lastLodNudgeNanos = nowNanos;
            store.rebuildLodsSoon(LOD_NUDGE_TILES);
        }

        graphics.fill(frame.x, frame.y, frame.right(), frame.bottom(), Map2DTiles.CANVAS_BG);
        graphics.outline(
                frame.x - BORDER,
                frame.y - BORDER,
                frame.size + 2 * BORDER,
                frame.size + 2 * BORDER,
                PocketStyle.LINE);

        float darkness =
                MapLighting.stage(
                        (float)
                                Map2DTiles.targetDarkness(
                                        client.level, dim, settings.mapTime.get()));
        GpuSampler sampler =
                RenderSystem.getSamplerCache()
                        .getClampToEdge(bpsp > 1.0 ? FilterMode.LINEAR : FilterMode.NEAREST);
        GpuSampler linearSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        ScreenRectangle scissor = new ScreenRectangle(frame.x, frame.y, frame.size, frame.size);

        graphics.enableScissor(frame.x, frame.y, frame.right(), frame.bottom());
        int[] range = tileRange(centerX, centerZ, blocksPerGuiPixel, frame.size, desiredLod);
        int tileBlocks = MapTile.TILE_PIXELS << desiredLod;
        double cxScreen = frame.centerX();
        double cyScreen = frame.centerY();
        for (int tz = range[2]; tz <= range[3]; tz++) {
            for (int tx = range[0]; tx <= range[1]; tx++) {
                double wx0 = (double) tx * tileBlocks;
                double wz0 = (double) tz * tileBlocks;
                float sx0 = (float) (cxScreen + (wx0 - centerX) * ppb);
                float sy0 = (float) (cyScreen + (wz0 - centerZ) * ppb);
                float sx1 = (float) (cxScreen + (wx0 + tileBlocks - centerX) * ppb);
                float sy1 = (float) (cyScreen + (wz0 + tileBlocks - centerZ) * ppb);
                if (sx1 <= frame.x
                        || sx0 >= frame.right()
                        || sy1 <= frame.y
                        || sy0 >= frame.bottom()) {
                    continue;
                }
                GpuTextureView view =
                        Map2DTiles.resolveTileTexture(
                                store, textures, surfaceKey, desiredLod, tx, tz, false, true);
                if (view != null) {
                    Map2DTiles.blitMap(
                            graphics, view, sampler, sx0, sy0, sx1, sy1, 0.0F, 1.0F, 0.0F, 1.0F,
                            1.0F, darkness, scissor);
                } else if (!(desiredLod == 0 && store.isKnownMissing(surfaceKey, 0, tx, tz))) {
                    Map2DTiles.drawCoarseFallback(
                            graphics,
                            store,
                            textures,
                            surfaceKey,
                            linearSampler,
                            desiredLod,
                            tx,
                            tz,
                            sx0,
                            sy0,
                            sx1,
                            sy1,
                            1.0F,
                            darkness,
                            scissor,
                            true);
                }
            }
        }

        if (settings.minimapWaypoints.get()) {
            renderWaypoints(
                    graphics, client, dim, centerX, centerZ, blocksPerGuiPixel, guiScale, frame);
        }

        float arrowX = (float) Map2DTiles.onScreenPixel(cxScreen, guiScale);
        float arrowY = (float) Map2DTiles.onScreenPixel(cyScreen, guiScale);
        var pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(arrowX, arrowY);
        pose.scale(PLAYER_ARROW_SCALE, PLAYER_ARROW_SCALE);
        MarkerIcons.drawPlayerArrow(graphics, 0.0F, 0.0F, client.player.getYRot(), 1.0F);
        pose.popMatrix();
        graphics.disableScissor();
    }

    private static void renderWaypoints(
            GuiGraphicsExtractor graphics,
            Minecraft client,
            String dimension,
            double centerX,
            double centerZ,
            double blocksPerGuiPixel,
            double guiScale,
            Rect frame) {
        WaypointStore waypoints = PocketClient.waypoints();
        if (waypoints == null) return;
        List<Waypoint> here = waypoints.inDimension(dimension);
        for (Waypoint waypoint : here) {
            Point point =
                    projectClamped(
                            waypoint.x() + 0.5,
                            waypoint.z() + 0.5,
                            centerX,
                            centerZ,
                            blocksPerGuiPixel,
                            frame,
                            WAYPOINT_EDGE_INSET);
            float alpha = (point.clamped ? 0.75F : 0.9F) * (waypoint.visible() ? 1.0F : 0.55F);
            float x = (float) Map2DTiles.onScreenPixel(point.x, guiScale);
            float y = (float) Map2DTiles.onScreenPixel(point.y, guiScale);
            var pose = graphics.pose();
            pose.pushMatrix();
            pose.translate(x, y);
            pose.scale(WAYPOINT_SCALE, WAYPOINT_SCALE);
            MarkerIcons.drawWaypoint(
                    graphics,
                    client.font,
                    waypoint.symbol(),
                    waypoint.color() & 0xFFFFFF,
                    0.0F,
                    0.0F,
                    false,
                    false,
                    alpha);
            pose.popMatrix();
            graphics.nextStratum();
        }
    }
}
