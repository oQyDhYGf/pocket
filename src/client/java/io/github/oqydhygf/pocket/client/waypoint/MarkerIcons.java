package io.github.oqydhygf.pocket.client.waypoint;

import io.github.oqydhygf.pocket.Pocket;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;

/**
 * Waypoint markers and the player arrow.
 *
 * <p>A waypoint marker is a small flat tile in the waypoint's color, its corners cut by a pixel
 * like the mod's other plates, with the waypoint's letter in bold, exactly centered: the tile is
 * three pixels wider than the letter on each side and three pixels taller above and below. The
 * player arrow rotates independently of the pixel grid to follow the exact heading.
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

    private static final Identifier PLAYER_ARROW = Pocket.id("textures/gui/player.png");
    private static final int ARROW_SIZE = 20;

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
        int a = Math.round(255 * Math.clamp(alpha, 0.0F, 1.0F));
        var pose = graphics.pose();
        pose.pushMatrix();
        // The texture points north. Minecraft yaw starts at south and increases clockwise.
        pose.translate(x, y).rotate((float) Math.toRadians(yawDegrees + 180.0));
        graphics.blit(
                RenderPipelines.GUI_TEXTURED,
                PLAYER_ARROW,
                -ARROW_SIZE / 2,
                -ARROW_SIZE / 2,
                0,
                0,
                ARROW_SIZE,
                ARROW_SIZE,
                ARROW_SIZE,
                ARROW_SIZE,
                ARGB.color(a, 0xFFFFFF));
        pose.popMatrix();
    }
}
