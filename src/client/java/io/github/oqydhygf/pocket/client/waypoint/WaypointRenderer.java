package io.github.oqydhygf.pocket.client.waypoint;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.oqydhygf.pocket.client.mixin.GameRendererBobInvoker;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.text.UiText;
import io.github.oqydhygf.pocket.waypoint.Waypoint;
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
 * Draws visible waypoints of the current dimension in the world: a faint on-screen marker with the
 * waypoint's symbol that turns solid and names itself (with its distance) when you look toward it,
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
    private static final double FOCUS_RADIUS = 0.1;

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
            float focus = (float) Math.clamp((1.0 - fromCenter / focusRadius) * 1.6, 0.0, 1.0);
            labels.add(new Label(waypoint, distance, sx, sy, focus));
        }
        // Nearer labels draw last, on top of farther ones.
        labels.sort(Comparator.comparingDouble(Label::distance).reversed());
        Font font = client.font;
        long now = System.nanoTime();
        float step =
                lastHudNanos == 0L
                        ? 1.0F
                        : Math.min(1.0F, (now - lastHudNanos) / 1e9F / FOCUS_FADE_SECONDS);
        lastHudNanos = now;
        focusShown.keySet().retainAll(labels.stream().map(l -> l.waypoint.id()).toList());
        // Each marker and tag over the farther ones, their text included: labels apart share a
        // layer, and one over a farther label's spot starts the next.
        List<int[]> layer = new ArrayList<>();
        for (Label label : labels) {
            String distance = distanceText(label.distance);
            int[] box = labelBounds(font, label, distance);
            if (overlapsAny(layer, box)) {
                graphics.nextStratum();
                layer.clear();
            }
            drawLabel(graphics, font, label, distance, width, step);
            layer.add(box);
        }
        // What the HUD draws next goes over the labels.
        if (!labels.isEmpty()) graphics.nextStratum();
    }

    /**
     * A box around all a label may draw, in GUI pixels ({@code x0, y0, x1, y1}): its tile, and its
     * tag on whichever side of it it goes.
     */
    private static int[] labelBounds(Font font, Label label, String distance) {
        Waypoint waypoint = label.waypoint;
        int[] origin = MarkerIcons.tileOrigin(font, waypoint.symbol(), true);
        int tile = MarkerIcons.tileWidth(font, waypoint.symbol());
        // As drawWaypoint places the tag, plus room for shadows and whole pixels.
        int tag =
                MarkerIcons.TEXT_GAP
                        + font.width(waypoint.name())
                        + 6
                        + font.width(distance)
                        + PLATE_PAD
                        + 2;
        int x = (int) Math.floor(label.x);
        int y = (int) Math.floor(label.y);
        return new int[] {
            x + origin[0] - tag,
            y + origin[1] - 3,
            x + origin[0] + tile + tag + 1,
            y + origin[1] + Math.max(MarkerIcons.TILE_HEIGHT, 14) + 3
        };
    }

    private static boolean overlapsAny(List<int[]> boxes, int[] box) {
        for (int[] other : boxes) {
            if (box[0] < other[2] && other[0] < box[2] && box[1] < other[3] && other[1] < box[3]) {
                return true;
            }
        }
        return false;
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
     * The waypoint's tile, faint at rest so it is easy to find but stays out of the way, and while
     * looked at solid, with its name and distance beside it.
     */
    private void drawLabel(
            GuiGraphicsExtractor graphics,
            Font font,
            Label label,
            String distance,
            int screenWidth,
            float step) {
        Waypoint waypoint = label.waypoint;
        // In focus or not, switched with a short fade so a glance past it does not flicker.
        float target = label.focus >= 0.5F ? 1.0F : 0.0F;
        float shown = focusShown.getOrDefault(waypoint.id(), target);
        shown = target > shown ? Math.min(target, shown + step) : Math.max(target, shown - step);
        focusShown.put(waypoint.id(), shown);
        float ease = smooth(shown);
        drawWaypoint(
                graphics,
                font,
                waypoint,
                new Tag(waypoint.name(), distance, false, ease),
                label.x,
                label.y,
                1.0F,
                RESTING_ALPHA + (1.0F - RESTING_ALPHA) * ease,
                true,
                false,
                screenWidth - label.x);
    }

    /** How opaque a tile in the world is at rest (in focus it is solid). */
    private static final float RESTING_ALPHA = 0.35F;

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
     * beside it, in the game's shadowed text on a dark plate docked to the tile: to the right, or
     * to the left when fewer than {@code room} GUI pixels are free on the right. All drawn at
     * {@code scale}; {@code hover} rings the tile in white.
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
            // Clear of the hover ring, which reaches two pixels past the tile.
            int clearance = hover ? 3 : 1;
            int gap = MarkerIcons.TEXT_GAP + clearance - 1;
            boolean left =
                    (tileRight + gap + textWidth + PLATE_PAD) * scale > room - 2
                            && (gap + textWidth + PLATE_PAD - origin[0]) * scale < x - 2;
            int tx = left ? origin[0] - gap - textWidth : tileRight + gap;
            // One line level with the letter; two lines centered on the tile.
            int ty = origin[1] + (tag.position ? -2 : 3);
            // The plate starts a pixel off the tile, so the tile still reads as its own chip.
            int plateLeft = left ? tx - PLATE_PAD : tileRight + clearance;
            int plateRight = left ? origin[0] - clearance : tx + textWidth + PLATE_PAD;
            int plateTop = ty - 3;
            int plateBottom = ty + (tag.position ? TAG_LINE : 0) + 10;
            int plate = ARGB.color(Math.round(PLATE_ALPHA * a / 255.0F), PLATE_RGB);
            MarkerIcons.cutBox(graphics, plateLeft, plateTop, plateRight, plateBottom, plate);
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

    // The text beside tiles reads like the map's coordinate readout (see PocketStyle).
    private static final int TEXT_RGB = 0xF2F2F3;
    private static final int QUIET_RGB = 0xB0B1B7;
    private static final int AXIS_RGB = 0x8E8E94;

    // The plate behind a tag: the map's glass panels, a touch denser so text reads on snow too.
    private static final int PLATE_RGB = 0x141416;
    private static final int PLATE_ALPHA = 0xD0;

    /** Space after a tag's text inside its plate. */
    private static final int PLATE_PAD = 4;

    /** Height of each further line of a tag. */
    private static final int TAG_LINE = 11;

    private static float smooth(float t) {
        return t * t * (3 - 2 * t);
    }

    private static int waypointColor(Waypoint waypoint) {
        return waypoint.color() & 0xFFFFFF;
    }
}
