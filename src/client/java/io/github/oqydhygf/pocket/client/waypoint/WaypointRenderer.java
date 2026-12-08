package io.github.oqydhygf.pocket.client.waypoint;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.oqydhygf.pocket.client.mixin.GameRendererBobInvoker;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/**
 * Draws visible waypoints of the current dimension in the world: a small on-screen marker with the
 * waypoint's symbol that names itself (with its distance) when you look toward it or stand close,
 * and optionally a thin beam visible through walls (pulled inside render distance for far
 * waypoints, so it still points the way).
 *
 * <p>Markers are projected with the same view bobbing and hurt tilt as the world and placed on
 * whole screen pixels rather than whole GUI pixels, so they stay pinned to their spot while walking
 * or turning.
 */
public final class WaypointRenderer {
    private static final float BEAM_WIDTH = 2.0F;

    /** Within this share of the screen's smaller side from the crosshair, a marker names itself. */
    private static final double FOCUS_RADIUS = 0.08;

    /** Closer than this, a marker always shows its name. */
    private static final double NEAR_DISTANCE = 12.0;

    private final PocketSettings settings;
    private final WaypointStore store;

    /** How far each drawn waypoint has switched into focus (0 at rest, 1 in focus). */
    private final Map<String, Float> focusShown = new HashMap<>();

    private long lastHudNanos;
    private final SimpleGizmoCollector collector = new SimpleGizmoCollector();

    public WaypointRenderer(PocketSettings settings, WaypointStore store) {
        this.settings = settings;
        this.store = store;
    }

    private boolean active() {
        return settings.waypointsInGame.get();
    }

    public void extract(LevelExtractionContext context) {
        if (!active() || !settings.waypointBeams.get()) return;
        Minecraft client = Minecraft.getInstance();
        ClientLevel level = context.level();
        if (level == null) return;
        List<Waypoint> here = store.inDimension(level.dimension().identifier().toString());
        if (here.isEmpty()) return;
        Vec3 camera = context.camera().position();
        double reach = Math.max(32.0, client.options.getEffectiveRenderDistance() * 16.0 - 24.0);
        double bottom = level.getMinY();
        double top = level.getMaxY() + 1.0;
        try (var ignored = Gizmos.withCollector(collector)) {
            for (Waypoint waypoint : here) {
                if (!waypoint.visible()) continue;
                double wx = waypoint.x() + 0.5;
                double wz = waypoint.z() + 0.5;
                double dx = wx - camera.x;
                double dz = wz - camera.z;
                double horizontal = Math.sqrt(dx * dx + dz * dz);
                if (horizontal > reach) {
                    wx = camera.x + dx / horizontal * reach;
                    wz = camera.z + dz / horizontal * reach;
                }
                int color = ARGB.color(120, waypoint.color());
                Gizmos.line(new Vec3(wx, bottom, wz), new Vec3(wx, top, wz), color, BEAM_WIDTH)
                        .setAlwaysOnTop();
            }
        }
        client.levelRenderer.addMainThreadGizmos(collector.drainGizmos());
    }

    private record Label(Waypoint waypoint, double distance, float x, float y, float focus) {}

    public void extractHud(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        if (!active() || !settings.waypointLabels.get()) return;
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.player == null) return;
        List<Waypoint> here = store.inDimension(client.level.dimension().identifier().toString());
        if (here.isEmpty()) return;
        CameraRenderState camera =
                client.gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
        if (!camera.initialized) return;
        Matrix4f projection = worldProjection(client, camera);
        Vec3 eye = camera.pos;
        int width = graphics.guiWidth();
        int height = graphics.guiHeight();
        double scale = client.getWindow().getGuiScale();
        double focusRadius = Math.min(width, height) * FOCUS_RADIUS;
        Vector4f clip = new Vector4f();
        List<Label> labels = new ArrayList<>();
        for (Waypoint waypoint : here) {
            if (!waypoint.visible()) continue;
            double tx = waypoint.x() + 0.5 - eye.x;
            double ty = waypoint.y() + 1.0 - eye.y;
            double tz = waypoint.z() + 0.5 - eye.z;
            projection.transform(clip.set((float) tx, (float) ty, (float) tz, 1.0F));
            if (clip.w <= 0.05F) continue;
            double nx = clip.x / clip.w;
            double ny = clip.y / clip.w;
            // Whole screen pixels: steady at any GUI scale, no one-GUI-pixel jumps.
            float sx = (float) (Math.round((nx + 1.0) * 0.5 * width * scale) / scale);
            float sy = (float) (Math.round((1.0 - ny) * 0.5 * height * scale) / scale);
            if (sx < -64 || sx > width + 64 || sy < -32 || sy > height + 32) continue;
            double distance = Math.sqrt(tx * tx + ty * ty + tz * tz);
            double fromCenter = Math.hypot(sx - width * 0.5, sy - height * 0.5);
            double aimed = 1.0 - fromCenter / focusRadius;
            double near = (NEAR_DISTANCE * 1.5 - distance) / (NEAR_DISTANCE * 0.5);
            float focus = (float) Math.clamp(Math.max(aimed * 1.6, near), 0.0, 1.0);
            labels.add(new Label(waypoint, distance, sx, sy, focus));
        }
        // Nearer labels draw last, on top of farther ones.
        labels.sort(Comparator.comparingDouble(Label::distance).reversed());
        Font font = client.font;
        float tagScale = tagScale(scale);
        float crossX = width * 0.5F;
        float crossY = height * 0.5F;
        long now = System.nanoTime();
        float step =
                lastHudNanos == 0L
                        ? 1.0F
                        : Math.min(1.0F, (now - lastHudNanos) / 1e9F / FOCUS_FADE_SECONDS);
        lastHudNanos = now;
        focusShown.keySet().retainAll(labels.stream().map(l -> l.waypoint.id()).toList());
        for (Label label : labels) {
            drawLabel(graphics, font, label, tagScale, width, crossX, crossY, step);
            // Each marker and tag over the farther ones, their text included.
            graphics.nextStratum();
        }
    }

    /**
     * Scale of in-game tags: a screen pixel less per text pixel than the GUI from GUI scale 3 up,
     * so they stay small over the world while their text stays on whole screen pixels.
     */
    private static float tagScale(double guiScale) {
        int pixel = (int) Math.round(guiScale);
        return pixel >= 3 ? (float) ((pixel - 1) / guiScale) : 1.0F;
    }

    /** Projection of the world as drawn this frame, camera shake included. */
    private static Matrix4f worldProjection(Minecraft client, CameraRenderState camera) {
        PoseStack shake = new PoseStack();
        GameRendererBobInvoker renderer = (GameRendererBobInvoker) client.gameRenderer;
        renderer.pocket$bobHurt(camera, shake);
        if (client.gameRenderer.gameRenderState().optionsRenderState.bobView) {
            renderer.pocket$bobView(camera, shake);
        }
        return new Matrix4f(camera.projectionMatrix)
                .mul(shake.last().pose())
                .mul(camera.viewRotationMatrix);
    }

    /** A distance as tags show it: meters, or kilometers from 1,000 blocks. */
    public static String distanceText(double blocks) {
        return blocks >= 10_000
                ? UiText.format("%s km", Math.round(blocks / 1000.0))
                : blocks >= 1000
                        ? UiText.format(
                                "%s km", String.format(Locale.ROOT, "%.1f", blocks / 1000.0))
                        : UiText.format("%s m", (int) Math.round(blocks));
    }

    /**
     * The waypoint's tile, see-through at rest so it is easy to find but stays out of the way, and
     * while in focus (looked at or close by) solid, with its name and distance beside it. Both step
     * back to let the crosshair through where they cover it.
     */
    private void drawLabel(
            GuiGraphicsExtractor graphics,
            Font font,
            Label label,
            float scale,
            int screenWidth,
            float crossX,
            float crossY,
            float step) {
        Waypoint waypoint = label.waypoint;
        // In focus or not, switched with a short fade so a glance past it does not flicker.
        float target = label.focus >= 0.5F ? 1.0F : 0.0F;
        float shown = focusShown.getOrDefault(waypoint.id(), target);
        shown = target > shown ? Math.min(target, shown + step) : Math.max(target, shown - step);
        focusShown.put(waypoint.id(), shown);
        float ease = smooth(shown);
        Tag tag = new Tag(waypoint.name(), distanceText(label.distance), false, ease);
        float[] box = footprint(font, waypoint, ease > 0.04F ? tag : null, true);
        double dx =
                Math.max(
                        0.0,
                        Math.max(
                                label.x + box[0] * scale - crossX,
                                crossX - (label.x + box[2] * scale)));
        double dy =
                Math.max(
                        0.0,
                        Math.max(
                                label.y + box[1] * scale - crossY,
                                crossY - (label.y + box[3] * scale)));
        float clear =
                0.35F + 0.65F * smooth((float) Math.clamp(Math.hypot(dx, dy) / 3.0, 0.0, 1.0));
        drawWaypoint(
                graphics,
                font,
                waypoint,
                new Tag(tag.name, tag.detail, false, ease * clear),
                label.x,
                label.y,
                scale,
                (RESTING_ALPHA + (1.0F - RESTING_ALPHA) * ease) * clear,
                true,
                false,
                screenWidth - label.x);
    }

    /** How opaque a tile in the world is at rest (in focus it is solid). */
    private static final float RESTING_ALPHA = 0.55F;

    /** How long a tile takes to switch between rest and focus, in seconds. */
    private static final float FOCUS_FADE_SECONDS = 0.12F;

    /**
     * The text beside a waypoint's tile: its name, a quieter {@code detail} after it (such as the
     * distance), and with {@code position} a second line with its coordinates; faded to {@code
     * alpha}.
     */
    public record Tag(String name, @Nullable String detail, boolean position, float alpha) {}

    /**
     * A waypoint as it is drawn everywhere: its tile at ({@code x}, {@code y}) (centered there, or
     * {@code lifted} to float just above it, best on whole screen pixels) and its {@code tag}
     * beside it, in the game's shadowed text with no plate: to the right, or to the left when fewer
     * than {@code room} GUI pixels are free on the right. All drawn at {@code scale}; {@code hover}
     * rings the tile in white.
     */
    public static void drawWaypoint(
            GuiGraphicsExtractor graphics,
            Font font,
            Waypoint waypoint,
            Tag tag,
            float x,
            float y,
            float scale,
            float markerAlpha,
            boolean lifted,
            boolean hover,
            float room) {
        int rgb = waypointColor(waypoint);
        String symbol = waypoint.symbol();
        var pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(x, y);
        pose.scale(scale, scale);
        MarkerIcons.drawWaypoint(graphics, font, symbol, rgb, 0, 0, lifted, hover, markerAlpha);
        int a = Math.round(255 * Math.clamp(tag.alpha, 0.0F, 1.0F));
        if (a >= 10) {
            int[] origin = MarkerIcons.tileOrigin(font, symbol, lifted);
            int tileRight = origin[0] + MarkerIcons.tileWidth(font, symbol);
            int textWidth = tagWidth(font, tag, waypoint);
            boolean left =
                    (tileRight + MarkerIcons.TEXT_GAP + textWidth) * scale > room - 2
                            && (MarkerIcons.TEXT_GAP + textWidth - origin[0]) * scale < x - 2;
            int tx =
                    left
                            ? origin[0] - MarkerIcons.TEXT_GAP - textWidth
                            : tileRight + MarkerIcons.TEXT_GAP;
            // One line level with the letter; two lines centered on the tile.
            int ty = origin[1] + (tag.position ? -2 : 3);
            graphics.text(font, tag.name, tx, ty, ARGB.color(a, TEXT_RGB), true);
            if (tag.detail != null) {
                graphics.text(
                        font,
                        tag.detail,
                        tx + font.width(tag.name) + 6,
                        ty,
                        ARGB.color(a, QUIET_RGB),
                        true);
            }
            if (tag.position) {
                String[] parts = positionParts(waypoint);
                int lx = tx;
                for (int i = 0; i < parts.length; i++) {
                    boolean axis = i % 2 == 0;
                    graphics.text(
                            font,
                            parts[i],
                            lx,
                            ty + TAG_LINE,
                            ARGB.color(a, axis ? AXIS_RGB : TEXT_RGB),
                            true);
                    lx += font.width(parts[i]) + (axis ? 3 : 7);
                }
            }
        }
        pose.popMatrix();
    }

    private static String[] positionParts(Waypoint waypoint) {
        return new String[] {
            "X",
            Integer.toString(waypoint.x()),
            "Y",
            Integer.toString(waypoint.y()),
            "Z",
            Integer.toString(waypoint.z())
        };
    }

    private static int tagWidth(Font font, Tag tag, Waypoint waypoint) {
        int width = font.width(tag.name) + (tag.detail == null ? 0 : 6 + font.width(tag.detail));
        if (tag.position) {
            int second = -7;
            String[] parts = positionParts(waypoint);
            for (int i = 0; i < parts.length; i++) {
                second += font.width(parts[i]) + (i % 2 == 0 ? 3 : 7);
            }
            width = Math.max(width, second);
        }
        return width;
    }

    /**
     * The box a waypoint covers around its anchor, in its own (unscaled) pixels: {@code {x0, y0,
     * x1, y1}}, its tile alone or, with a {@code tag}, the text beside it too (on the right).
     */
    static float[] footprint(Font font, Waypoint waypoint, @Nullable Tag tag, boolean lifted) {
        String symbol = waypoint.symbol();
        int[] origin = MarkerIcons.tileOrigin(font, symbol, lifted);
        float x1 = origin[0] + MarkerIcons.tileWidth(font, symbol);
        if (tag != null) x1 += MarkerIcons.TEXT_GAP + tagWidth(font, tag, waypoint);
        return new float[] {origin[0], origin[1], x1, origin[1] + MarkerIcons.TILE_HEIGHT};
    }

    // The text beside tiles reads like the map's coordinate readout (see PocketStyle).
    private static final int TEXT_RGB = 0xF2F2F3;
    private static final int QUIET_RGB = 0xB0B1B7;
    private static final int AXIS_RGB = 0x8E8E94;

    /** Height of each further line of a tag. */
    private static final int TAG_LINE = 11;

    private static float smooth(float t) {
        return t * t * (3 - 2 * t);
    }

    private static int waypointColor(Waypoint waypoint) {
        return waypoint.color() & 0xFFFFFF;
    }
}
