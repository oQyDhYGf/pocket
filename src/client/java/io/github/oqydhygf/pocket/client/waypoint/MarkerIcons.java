package io.github.oqydhygf.pocket.client.waypoint;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;

/**
 * Waypoint markers and the player arrow, drawn in the same pixel style as the rest of the mod.
 *
 * <p>A waypoint marker is a small flat tile in the waypoint's color, its corners cut by a pixel
 * like the mod's other plates, with the waypoint's letter in bold, exactly centered: the tile is
 * three pixels wider than the letter on each side and three pixels taller above and below. The
 * player arrow is a broad, notched chevron in white with a dark outline, set on a soft dark halo so
 * it stands out on any terrain and never reads as the mouse pointer. Both are drawn pixel by pixel
 * on the interface's grid.
 */
public final class MarkerIcons {
    private MarkerIcons() {}

    /** Space around the letter on every side of a tile. */
    private static final int PAD = 3;

    /** A tile's height: the letter's 7-pixel capitals and the space above and below. */
    public static final int TILE_HEIGHT = 7 + 2 * PAD;

    /** How far a lifted tile (in the world) floats above its spot. */
    public static final int LIFT = 2;

    /** Space between a tile and the text beside it. */
    public static final int TEXT_GAP = 4;

    private static final int OUTLINE_HOVER_RGB = 0xF2F2F3;
    private static final int OUTLINE_DARK_RGB = 0x141518;
    private static final int DARK_TEXT_RGB = 0x1A1B1E;

    private static final int ARROW_FACE = 0xFFF6F6F7;
    private static final int ARROW_OUTLINE = 0xFF141518;
    private static final int ARROW_HALO = 0x5A141518;

    /** Radius of the halo behind the arrow. */
    private static final float HALO_RADIUS = 8.6F;

    private static final int DIRECTIONS = 32;

    /** Each direction's arrow, as horizontal runs {@code {x0, x1, y, color}}. */
    private static final int[][][] ARROWS = new int[DIRECTIONS][][];

    private static Component bold(String symbol) {
        return Component.literal(symbol).withStyle(ChatFormatting.BOLD);
    }

    /** A tile's width for a symbol: the bold letter with its space either side. */
    public static int tileWidth(Font font, String symbol) {
        return font.width(bold(symbol)) - 1 + 2 * PAD;
    }

    /**
     * A tile's top-left corner relative to its anchor, in GUI pixels: centered on it, or {@code
     * lifted} to float just above it.
     */
    public static int[] tileOrigin(Font font, String symbol, boolean lifted) {
        int w = tileWidth(font, symbol);
        return new int[] {-w / 2, lifted ? -LIFT - TILE_HEIGHT : -(TILE_HEIGHT - 1) / 2};
    }

    /**
     * A tile around its anchor, in GUI pixels: {@code {dy, halfWidth, halfHeight}}, where {@code
     * dy} is how far its center is above the anchor.
     */
    public static float[] badgeBounds(Font font, String symbol, boolean lifted) {
        int[] origin = tileOrigin(font, symbol, lifted);
        return new float[] {
            -(origin[1] + TILE_HEIGHT * 0.5F), tileWidth(font, symbol) * 0.5F, TILE_HEIGHT * 0.5F
        };
    }

    /**
     * Draws a waypoint's tile at ({@code x}, {@code y}) in the current pose: centered there, or
     * {@code lifted} just above it. {@code hover} rings it in white.
     */
    public static void drawWaypoint(
            GuiGraphicsExtractor graphics,
            Font font,
            String symbol,
            int rgb,
            float x,
            float y,
            boolean lifted,
            boolean hover,
            float alpha) {
        int a = Math.round(255 * Math.clamp(alpha, 0.0F, 1.0F));
        if (a < 4) return;
        int w = tileWidth(font, symbol);
        int[] origin = tileOrigin(font, symbol, lifted);
        int left = origin[0];
        int top = origin[1];
        int right = left + w;
        int bottom = top + TILE_HEIGHT;
        var pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(x, y);
        if (hover) {
            // White ring inside a dark one, so it shows on light and dark ground alike.
            int edge = ARGB.color(a, OUTLINE_DARK_RGB);
            sides(graphics, left, top, right, bottom, 2, edge);
            // The dark ring's corners round off the white one's.
            for (int cx : new int[] {left - 1, right}) {
                for (int cy : new int[] {top - 1, bottom})
                    graphics.fill(cx, cy, cx + 1, cy + 1, edge);
            }
            sides(graphics, left, top, right, bottom, 1, ARGB.color(a, OUTLINE_HOVER_RGB));
        }
        cutBox(graphics, left, top, right, bottom, ARGB.color(a, rgb));
        graphics.text(
                font, bold(symbol), left + PAD, top + PAD, ARGB.color(a, textColor(rgb)), false);
        pose.popMatrix();
    }

    /** A box with its corners cut by a pixel, like the mod's other plates. */
    public static void cutBox(
            GuiGraphicsExtractor graphics, int left, int top, int right, int bottom, int color) {
        graphics.fill(left + 1, top, right - 1, top + 1, color);
        graphics.fill(left, top + 1, right, bottom - 1, color);
        graphics.fill(left + 1, bottom - 1, right - 1, bottom, color);
    }

    /** The four sides, without corners, of a one-pixel ring {@code out} pixels around a box. */
    private static void sides(
            GuiGraphicsExtractor graphics,
            int left,
            int top,
            int right,
            int bottom,
            int out,
            int color) {
        graphics.fill(left, top - out, right, top - out + 1, color);
        graphics.fill(left, bottom + out - 1, right, bottom + out, color);
        graphics.fill(left - out, top, left - out + 1, bottom, color);
        graphics.fill(right + out - 1, top, right + out, bottom, color);
    }

    /** Dark or white text, whichever stands out more on this color. */
    static int textColor(int rgb) {
        double luminance =
                0.2126 * linear((rgb >> 16) & 0xFF)
                        + 0.7152 * linear((rgb >> 8) & 0xFF)
                        + 0.0722 * linear(rgb & 0xFF);
        double onWhite = 1.05 / (luminance + 0.05);
        double onDark = (luminance + 0.05) / 0.06;
        return onDark >= onWhite ? DARK_TEXT_RGB : 0xFFFFFF;
    }

    private static double linear(int channel) {
        double c = channel / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /**
     * Draws the player's arrow centered on ({@code x}, {@code y}) in the current pose, pointing
     * where a player with this yaw looks on a north-up map.
     */
    public static void drawPlayerArrow(
            GuiGraphicsExtractor graphics, float x, float y, float yawDegrees, float alpha) {
        int direction = Math.floorMod(Math.round(yawDegrees / (360.0F / DIRECTIONS)), DIRECTIONS);
        int[][] runs = ARROWS[direction];
        if (runs == null) {
            runs = rasterizeArrow(Math.toRadians(direction * (360.0 / DIRECTIONS)));
            ARROWS[direction] = runs;
        }
        int a = Math.round(255 * Math.clamp(alpha, 0.0F, 1.0F));
        var pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(x, y);
        for (int[] run : runs) {
            int color = run[3];
            int runAlpha = a * (color >>> 24) / 255;
            graphics.fill(run[0], run[2], run[1], run[2] + 1, ARGB.color(runAlpha, color));
        }
        pose.popMatrix();
    }

    /**
     * A broad chevron with a notched back around the origin, in a one-pixel dark outline over a
     * round see-through halo: every pixel whose center is inside (or just past the edge) is filled,
     * those a pixel further out are the outline, and the rest within the halo's radius the halo.
     */
    static int[][] rasterizeArrow(double yaw) {
        // Yaw 0 looks south (+Z, down the map), 90 west, 180 north, 270 east.
        float fx = (float) -Math.sin(yaw);
        float fy = (float) Math.cos(yaw);
        float[] dart = {0.0F, -7.2F, 5.4F, 5.6F, 0.0F, 2.4F, -5.4F, 5.6F};
        List<int[]> runs = new ArrayList<>();
        int reach = 10;
        for (int py = -reach; py < reach; py++) {
            int runStart = 0;
            int runColor = 0;
            for (int px = -reach; px <= reach; px++) {
                int color = 0;
                if (px < reach) {
                    float x = px + 0.5F;
                    float y = py + 0.5F;
                    // Into the arrow's own frame, pointing up.
                    float lx = x * -fy + y * fx;
                    float ly = -(x * fx + y * fy);
                    float d = polygon(dart, lx, ly);
                    // Slightly past the edge still counts as inside, so the tip stays filled.
                    if (d <= 0.2F) {
                        color = ARROW_FACE;
                    } else if (d <= 1.2F) {
                        color = ARROW_OUTLINE;
                    } else if (x * x + y * y <= HALO_RADIUS * HALO_RADIUS) {
                        color = ARROW_HALO;
                    }
                }
                if (color != runColor) {
                    if (runColor != 0) runs.add(new int[] {runStart, px, py, runColor});
                    runStart = px;
                    runColor = color;
                }
            }
        }
        return runs.toArray(new int[0][]);
    }

    /**
     * Signed distance from a point to a polygon given as {@code x0, y0, x1, y1, ...}: negative
     * inside.
     */
    static float polygon(float[] v, float px, float py) {
        int n = v.length / 2;
        float best = (px - v[0]) * (px - v[0]) + (py - v[1]) * (py - v[1]);
        float sign = 1;
        for (int i = 0, j = n - 1; i < n; j = i, i++) {
            float ix = v[i * 2], iy = v[i * 2 + 1];
            float ex = v[j * 2] - ix, ey = v[j * 2 + 1] - iy;
            float wx = px - ix, wy = py - iy;
            float t = Math.clamp((wx * ex + wy * ey) / (ex * ex + ey * ey), 0.0F, 1.0F);
            float bx = wx - ex * t, by = wy - ey * t;
            best = Math.min(best, bx * bx + by * by);
            boolean a = py >= iy, b = py < v[j * 2 + 1], c = ex * wy > ey * wx;
            if ((a && b && c) || (!a && !b && !c)) sign = -sign;
        }
        return sign * (float) Math.sqrt(best);
    }
}
