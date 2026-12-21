package io.github.oqydhygf.pocket.client.screen;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.map.MapClientService;
import io.github.oqydhygf.pocket.client.map.MapLighting;
import io.github.oqydhygf.pocket.client.map.MapTileTextures;
import io.github.oqydhygf.pocket.client.mixin.GuiGraphicsExtractorAccessor;
import io.github.oqydhygf.pocket.client.render.MinimapRenderState;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.client.waypoint.MarkerIcons;
import io.github.oqydhygf.pocket.client.waypoint.Waypoint;
import io.github.oqydhygf.pocket.client.waypoint.WaypointStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;

/**
 * Local-only HUD minimap reusing the 2D tile texture cache and {@link MapLighting}. Supports
 * north-up and player-up rotation as well as square and anti-aliased circular frames. Reads only
 * live-recorded and disk-cached tiles and never sends server fill or refresh requests.
 */
public final class MinimapHud {
    static final int MARGIN = 8;
    static final int BORDER = 1;
    static final float PLAYER_ARROW_SCALE = 0.65F;
    static final float WAYPOINT_SCALE = 0.75F;
    static final float NORTH_SCALE = 0.7F;
    private static final double SQRT2 = Math.sqrt(2.0);
    private static final long LOD_NUDGE_NANOS = 1_000_000_000L;
    private static final int LOD_NUDGE_TILES = 8;

    private static int topRightBottom;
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
     * positive (status effects).
     */
    static Rect bounds(
            int guiWidth, int guiHeight, int requestedSize, String corner, int topRightOffset) {
        int maxSize = Math.max(1, Math.min(guiWidth, guiHeight) - 2 * (MARGIN + BORDER));
        int top = MARGIN + BORDER;
        if (PocketSettings.MINIMAP_TOP_RIGHT.equals(corner) && topRightOffset > 0) {
            top =
                    Math.clamp(
                            topRightOffset + 6 + BORDER,
                            top,
                            Math.max(top, guiHeight - MARGIN - BORDER - 1));
            maxSize = Math.max(1, Math.min(maxSize, guiHeight - MARGIN - BORDER - top));
        }
        int size = Math.clamp(requestedSize, 1, maxSize);
        int left = MARGIN + BORDER;
        int right = Math.max(left, guiWidth - MARGIN - BORDER - size);
        int bottom = Math.max(top, guiHeight - MARGIN - BORDER - size);
        if (PocketSettings.MINIMAP_TOP_RIGHT.equals(corner)) {
            return new Rect(right, top, size);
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

    /**
     * Map rotation angle in radians around the minimap center. In north-up mode it is 0; in
     * player-up mode it rotates the terrain so the player's facing yaw points straight up.
     */
    static double mapAngleRadians(float yawDegrees, boolean playerUp) {
        if (!playerUp) return 0.0;
        // Minecraft yaw 0 faces south (+Z), 180 faces north (-Z), increasing clockwise.
        return -Math.toRadians(yawDegrees + 180.0);
    }

    /** Rotates a 2D screen-space offset around the origin by {@code angleRad}. */
    static double[] rotate(double dx, double dy, double angleRad) {
        if (angleRad == 0.0) return new double[] {dx, dy};
        double cos = Math.cos(angleRad);
        double sin = Math.sin(angleRad);
        return new double[] {dx * cos - dy * sin, dx * sin + dy * cos};
    }

    /**
     * Half-span in GUI pixels that tiles must cover around the center. A rotated square reaches up
     * to {@code sqrt(2)} times its half-side at 45 degrees; circles always stay within radius.
     */
    static double halfExtent(int size, boolean playerUp, boolean circular) {
        return size * 0.5 * (playerUp && !circular ? SQRT2 : 1.0);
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

    /** Projects a world column onto the north-up square minimap with radial edge clamping. */
    static Point projectClamped(
            double worldX,
            double worldZ,
            double centerX,
            double centerZ,
            double blocksPerGuiPixel,
            Rect frame,
            double inset) {
        return projectClamped(
                worldX, worldZ, centerX, centerZ, blocksPerGuiPixel, frame, inset, 0.0, false);
    }

    /**
     * Projects a world column onto the minimap with rotation, radially clamping out-of-frame points
     * onto either the square or circular boundary inset by {@code inset} GUI pixels so bearings
     * remain accurate.
     */
    static Point projectClamped(
            double worldX,
            double worldZ,
            double centerX,
            double centerZ,
            double blocksPerGuiPixel,
            Rect frame,
            double inset,
            double mapAngleRad,
            boolean circular) {
        double ppb = 1.0 / blocksPerGuiPixel;
        double[] rotated = rotate((worldX - centerX) * ppb, (worldZ - centerZ) * ppb, mapAngleRad);
        double dx = rotated[0];
        double dy = rotated[1];
        double limit = Math.max(0.0, frame.size * 0.5 - inset);
        double distance = circular ? Math.hypot(dx, dy) : Math.max(Math.abs(dx), Math.abs(dy));
        if (distance <= limit || distance == 0.0) {
            return new Point(frame.centerX() + dx, frame.centerY() + dy, false);
        }
        double scale = limit / distance;
        return new Point(frame.centerX() + dx * scale, frame.centerY() + dy * scale, true);
    }

    /** Position on the minimap border ring pointing toward north under {@code mapAngleRad}. */
    static Point northIndicator(Rect frame, double mapAngleRad, boolean circular) {
        double nx = Math.sin(mapAngleRad);
        double ny = -Math.cos(mapAngleRad);
        double radius = frame.size * 0.5 + BORDER * 0.5;
        if (circular) {
            return new Point(frame.centerX() + nx * radius, frame.centerY() + ny * radius, true);
        }
        double maxAbs = Math.max(Math.abs(nx), Math.abs(ny));
        double scale = radius / maxAbs;
        return new Point(frame.centerX() + nx * scale, frame.centerY() + ny * scale, true);
    }

    /** Returns {@code {minTx, maxTx, minTz, maxTz}} covering a north-up square minimap. */
    static int[] tileRange(
            double centerX, double centerZ, double blocksPerGuiPixel, int size, int lod) {
        return tileRange(centerX, centerZ, blocksPerGuiPixel, size, lod, false, false);
    }

    /** Returns {@code {minTx, maxTx, minTz, maxTz}} covering the minimap at {@code lod}. */
    static int[] tileRange(
            double centerX,
            double centerZ,
            double blocksPerGuiPixel,
            int size,
            int lod,
            boolean playerUp,
            boolean circular) {
        double half = halfExtent(size, playerUp, circular) * blocksPerGuiPixel;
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
        return viewport(surfaceKey, centerX, centerZ, blocksPerGuiPixel, size, lod, false, false);
    }

    /** Builds a local disk-priority viewport sized for the minimap shape and rotation. */
    static MapTileStore.Viewport viewport(
            String surfaceKey,
            double centerX,
            double centerZ,
            double blocksPerGuiPixel,
            int size,
            int lod,
            boolean playerUp,
            boolean circular) {
        double half = halfExtent(size, playerUp, circular) * blocksPerGuiPixel;
        return new MapTileStore.Viewport(
                surfaceKey, centerX, centerZ, half, half, centerX, centerZ, half, half, lod);
    }

    /**
     * Bottom of the top-right minimap, or just the effect rows when no map occupies that corner.
     */
    public static int progressTop(Minecraft client) {
        return topRightBottom > 0 ? topRightBottom : BlockScanner.effectRowsBottom(client);
    }

    public static void extractHud(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        topRightBottom = 0;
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
        boolean topRight = PocketSettings.MINIMAP_TOP_RIGHT.equals(corner);
        Rect frame =
                bounds(
                        graphics.guiWidth(),
                        graphics.guiHeight(),
                        settings.minimapSize.get().intValue(),
                        corner,
                        topRight ? BlockScanner.effectRowsBottom(client) : 0);
        if (topRight) topRightBottom = frame.bottom() + BORDER;

        boolean playerUp = PocketSettings.MINIMAP_PLAYER_UP.equals(settings.minimapRotation.get());
        boolean circular = PocketSettings.MINIMAP_CIRCLE.equals(settings.minimapShape.get());
        float yaw = client.player.getYRot(delta.getGameTimeDeltaPartialTick(false));
        double mapAngleRad = mapAngleRadians(yaw, playerUp);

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
                viewport(
                        surfaceKey,
                        centerX,
                        centerZ,
                        blocksPerGuiPixel,
                        frame.size,
                        desiredLod,
                        playerUp,
                        circular),
                false);

        long nowNanos = System.nanoTime();
        if (desiredLod > 0
                && nowNanos - lastLodNudgeNanos >= LOD_NUDGE_NANOS
                && store.hasPendingLodWork()) {
            lastLodNudgeNanos = nowNanos;
            store.rebuildLodsSoon(LOD_NUDGE_TILES);
        }

        float darkness =
                MapLighting.stage(
                        (float)
                                Map2DTiles.targetDarkness(
                                        client.level, dim, settings.mapTime.get()));
        GpuSampler sampler =
                RenderSystem.getSamplerCache()
                        .getClampToEdge(bpsp > 1.0 ? FilterMode.LINEAR : FilterMode.NEAREST);
        GpuSampler linearSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);

        int[] range =
                tileRange(
                        centerX,
                        centerZ,
                        blocksPerGuiPixel,
                        frame.size,
                        desiredLod,
                        playerUp,
                        circular);
        int tileBlocks = MapTile.TILE_PIXELS << desiredLod;
        double cullExtent = halfExtent(frame.size, playerUp, circular);
        double cxScreen = frame.centerX();
        double cyScreen = frame.centerY();

        if (circular) {
            renderCircularTerrain(
                    graphics,
                    store,
                    textures,
                    surfaceKey,
                    desiredLod,
                    tileBlocks,
                    range,
                    centerX,
                    centerZ,
                    ppb,
                    cullExtent,
                    frame,
                    mapAngleRad,
                    darkness,
                    sampler,
                    linearSampler);
            // Draw markers on the next stratum so they always sit above the PiP blit.
            graphics.nextStratum();
            graphics.enableScissor(frame.x, frame.y, frame.right(), frame.bottom());
        } else {
            graphics.fill(frame.x, frame.y, frame.right(), frame.bottom(), Map2DTiles.CANVAS_BG);
            graphics.outline(
                    frame.x - BORDER,
                    frame.y - BORDER,
                    frame.size + 2 * BORDER,
                    frame.size + 2 * BORDER,
                    PocketStyle.LINE);
            ScreenRectangle scissor = new ScreenRectangle(frame.x, frame.y, frame.size, frame.size);
            graphics.enableScissor(frame.x, frame.y, frame.right(), frame.bottom());
            var pose = graphics.pose();
            pose.pushMatrix();
            pose.translate((float) cxScreen, (float) cyScreen);
            if (mapAngleRad != 0.0) pose.rotate((float) mapAngleRad);
            renderSquareTiles(
                    graphics,
                    store,
                    textures,
                    surfaceKey,
                    desiredLod,
                    tileBlocks,
                    range,
                    centerX,
                    centerZ,
                    ppb,
                    cullExtent,
                    darkness,
                    scissor,
                    sampler,
                    linearSampler);
            pose.popMatrix();
        }

        if (settings.minimapWaypoints.get()) {
            renderWaypoints(
                    graphics,
                    client,
                    dim,
                    centerX,
                    centerZ,
                    blocksPerGuiPixel,
                    guiScale,
                    frame,
                    mapAngleRad,
                    circular);
        }

        float arrowX = (float) Map2DTiles.onScreenPixel(cxScreen, guiScale);
        float arrowY = (float) Map2DTiles.onScreenPixel(cyScreen, guiScale);
        var pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(arrowX, arrowY);
        pose.scale(PLAYER_ARROW_SCALE, PLAYER_ARROW_SCALE);
        MarkerIcons.drawPlayerArrow(graphics, 0.0F, 0.0F, playerUp ? 180.0F : yaw, 1.0F);
        pose.popMatrix();
        graphics.disableScissor();

        if (playerUp) {
            renderNorthIndicator(graphics, client.font, frame, mapAngleRad, circular, guiScale);
        }
    }

    private static void renderSquareTiles(
            GuiGraphicsExtractor graphics,
            MapTileStore store,
            MapTileTextures textures,
            String surfaceKey,
            int desiredLod,
            int tileBlocks,
            int[] range,
            double centerX,
            double centerZ,
            double ppb,
            double cullExtent,
            float darkness,
            ScreenRectangle scissor,
            GpuSampler sampler,
            GpuSampler linearSampler) {
        for (int tz = range[2]; tz <= range[3]; tz++) {
            for (int tx = range[0]; tx <= range[1]; tx++) {
                double wx0 = (double) tx * tileBlocks;
                double wz0 = (double) tz * tileBlocks;
                float lx0 = (float) ((wx0 - centerX) * ppb);
                float ly0 = (float) ((wz0 - centerZ) * ppb);
                float lx1 = (float) ((wx0 + tileBlocks - centerX) * ppb);
                float ly1 = (float) ((wz0 + tileBlocks - centerZ) * ppb);
                if (lx1 <= -cullExtent
                        || lx0 >= cullExtent
                        || ly1 <= -cullExtent
                        || ly0 >= cullExtent) {
                    continue;
                }
                GpuTextureView view =
                        Map2DTiles.resolveTileTexture(
                                store, textures, surfaceKey, desiredLod, tx, tz, false, true);
                if (view != null) {
                    Map2DTiles.blitMap(
                            graphics, view, sampler, lx0, ly0, lx1, ly1, 0.0F, 1.0F, 0.0F, 1.0F,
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
                            lx0,
                            ly0,
                            lx1,
                            ly1,
                            1.0F,
                            darkness,
                            scissor,
                            true);
                }
            }
        }
    }

    private static void renderCircularTerrain(
            GuiGraphicsExtractor graphics,
            MapTileStore store,
            MapTileTextures textures,
            String surfaceKey,
            int desiredLod,
            int tileBlocks,
            int[] range,
            double centerX,
            double centerZ,
            double ppb,
            double cullExtent,
            Rect frame,
            double mapAngleRad,
            float darkness,
            GpuSampler sampler,
            GpuSampler linearSampler) {
        List<MinimapRenderState.TileQuad> quads = new ArrayList<>();
        for (int tz = range[2]; tz <= range[3]; tz++) {
            for (int tx = range[0]; tx <= range[1]; tx++) {
                double wx0 = (double) tx * tileBlocks;
                double wz0 = (double) tz * tileBlocks;
                float lx0 = (float) ((wx0 - centerX) * ppb);
                float ly0 = (float) ((wz0 - centerZ) * ppb);
                float lx1 = (float) ((wx0 + tileBlocks - centerX) * ppb);
                float ly1 = (float) ((wz0 + tileBlocks - centerZ) * ppb);
                if (lx1 <= -cullExtent
                        || lx0 >= cullExtent
                        || ly1 <= -cullExtent
                        || ly0 >= cullExtent) {
                    continue;
                }
                GpuTextureView view =
                        Map2DTiles.resolveTileTexture(
                                store, textures, surfaceKey, desiredLod, tx, tz, false, true);
                if (view != null) {
                    quads.add(
                            new MinimapRenderState.TileQuad(
                                    view, sampler, lx0, ly0, lx1, ly1, 0.0F, 1.0F, 0.0F, 1.0F));
                } else if (!(desiredLod == 0 && store.isKnownMissing(surfaceKey, 0, tx, tz))) {
                    Map2DTiles.CoarseTile coarse =
                            Map2DTiles.findCoarseFallback(
                                    store, textures, surfaceKey, desiredLod, tx, tz, true);
                    if (coarse != null) {
                        quads.add(
                                new MinimapRenderState.TileQuad(
                                        coarse.view(),
                                        linearSampler,
                                        lx0,
                                        ly0,
                                        lx1,
                                        ly1,
                                        coarse.u0(),
                                        coarse.u1(),
                                        coarse.v0(),
                                        coarse.v1()));
                    }
                }
            }
        }
        int x0 = frame.x - BORDER;
        int y0 = frame.y - BORDER;
        int x1 = frame.right() + BORDER;
        int y1 = frame.bottom() + BORDER;
        ScreenRectangle scissor = new ScreenRectangle(x0, y0, x1 - x0, y1 - y0);
        ((GuiGraphicsExtractorAccessor) graphics)
                .pocket$guiRenderState()
                .addPicturesInPictureState(
                        new MinimapRenderState(
                                quads,
                                frame.size + 2 * BORDER,
                                (float) mapAngleRad,
                                darkness,
                                x0,
                                y0,
                                x1,
                                y1,
                                scissor));
    }

    // Include the furthest badge corner and up to half a screen pixel of snapping on each axis.
    static double waypointInset(int width, double guiScale, boolean circular) {
        double snap = 0.5 / guiScale;
        double x = ((width + 1) / 2) * WAYPOINT_SCALE + snap;
        double y = ((MarkerIcons.TILE_HEIGHT + 1) / 2) * WAYPOINT_SCALE + snap;
        return circular ? Math.hypot(x, y) : Math.max(x, y);
    }

    private static void renderWaypoints(
            GuiGraphicsExtractor graphics,
            Minecraft client,
            String dimension,
            double centerX,
            double centerZ,
            double blocksPerGuiPixel,
            double guiScale,
            Rect frame,
            double mapAngleRad,
            boolean circular) {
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
                            waypointInset(
                                    MarkerIcons.tileWidth(client.font, waypoint.symbol()),
                                    guiScale,
                                    circular),
                            mapAngleRad,
                            circular);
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

    private static void renderNorthIndicator(
            GuiGraphicsExtractor graphics,
            Font font,
            Rect frame,
            double mapAngleRad,
            boolean circular,
            double guiScale) {
        Point pos = northIndicator(frame, mapAngleRad, circular);
        float x = (float) Map2DTiles.onScreenPixel(pos.x, guiScale);
        float y = (float) Map2DTiles.onScreenPixel(pos.y, guiScale);
        int half = 5;
        var pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(x, y);
        pose.scale(NORTH_SCALE, NORTH_SCALE);
        MarkerIcons.cutBox(graphics, -half, -half, half, half, PocketStyle.SURFACE);
        int textX = -font.width("N") / 2;
        graphics.text(font, "N", textX, -3, PocketStyle.TEXT, false);
        pose.popMatrix();
    }
}
