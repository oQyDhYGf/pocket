package io.github.oqydhygf.pocket.client.screen;

import java.util.function.BooleanSupplier;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * The mod's visual language: neutral gray surfaces over the world, one light gray signal color for
 * selection, focus and the main action, green and red for whether a switch or toggle is on or off,
 * amber for things that need attention and red for errors and destructive actions. Controls are
 * flat, 18 pixels tall, with 1-pixel edges.
 */
final class PocketStyle {
    static final int CONTROL_HEIGHT = 18;

    /** Space between related controls, and between groups. */
    static final int GAP = 4, GROUP = 8;

    /** Height of the shared tab bar, and where screen content starts below it. */
    static final int BAR = 26, CONTENT_TOP = BAR + 6;

    // ---- Surfaces: neutral grays, so the world and item colors read true against them ----
    static final int SURFACE = 0xF21C1C1E;
    static final int WELL = 0xFF121213;
    static final int RAISED = 0xFF2A2A2D;
    static final int RAISED_HOVER = 0xFF363639;
    static final int DISABLED_FILL = 0xFF1F1F21;
    static final int LINE = 0xFF37373A;
    static final int LINE_STRONG = 0xFF64646A;

    // ---- Text: three clearly separate steps, so the main text always leads ----
    /** Names, values and anything the eye should land on first. */
    static final int TEXT = 0xFFF2F2F3;

    /** Secondary text, such as summaries and IDs: still easy to read, but plainly quieter. */
    static final int MUTED = 0xFF9D9DA5;

    /**
     * Disabled controls only: about 3.4:1 on {@link #SURFACE}, too faint for text people need to
     * read, which uses {@link #MUTED}.
     */
    static final int FAINT = 0xFF6F6F74;

    /**
     * The name of a switch that is off: a step below {@link #TEXT}, so on rows stand out, yet well
     * above {@link #FAINT}, so off never looks disabled.
     */
    static final int TEXT_OFF = 0xFFB2B2B8;

    // ---- Meaning: one light gray for focus, "on" and the main action ----
    static final int SIGNAL = 0xFFD9D9DC;
    static final int SIGNAL_HOVER = 0xFFF0F0F2;
    static final int SIGNAL_TINT = 0xFF38383C;
    static final int SIGNAL_DEEP = 0xFF8C8C92;

    /** The wash under a hovered row or quiet control. */
    static final int HOVER_WASH = 0x16FFFFFF;

    /** Text drawn on a solid signal or red fill. */
    static final int ON_FILL = 0xFF18181A;

    static final int AMBER = 0xFFEBB352;
    static final int RED = 0xFFE5686B;
    static final int RED_HOVER = 0xFFEF8183;
    static final int GREEN = 0xFF7DD08F;

    // ---- On/off: a green fill for on, a red fill for off, for switches and toggle buttons ----
    static final int ON_FILL_GREEN = 0xFF2E6B3E;
    static final int ON_FILL_GREEN_HOVER = 0xFF367A48;
    static final int ON_EDGE = 0xFF5FAE72;
    static final int OFF_FILL_RED = 0xFF5A2629;
    static final int OFF_FILL_RED_HOVER = 0xFF6A2D31;
    static final int OFF_EDGE = 0xFF9A4448;

    /** The same fills, faded, for a switch that is disabled or waits on another setting. */
    static final int ON_FILL_DIM = 0xFF223529, ON_EDGE_DIM = 0xFF365442;

    static final int OFF_FILL_DIM = 0xFF2F2022, OFF_EDGE_DIM = 0xFF4E3033;

    private PocketStyle() {}

    static Button disclosureButton(
            Font font, Component label, BooleanSupplier expanded, Button.OnPress action) {
        return new Button(0, 0, 100, CONTROL_HEIGHT, label, action, narration -> narration.get()) {
            @Override
            protected void extractContents(
                    GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                if (isHoveredOrFocused())
                    graphics.fill(getX(), getY(), getRight(), getBottom(), HOVER_WASH);
                chevron(
                        graphics,
                        getX() + 6,
                        getY() + getHeight() / 2,
                        expanded.getAsBoolean(),
                        MUTED);
                graphics.text(
                        font,
                        fit(font, getMessage().getString(), getWidth() - 22),
                        getX() + 14,
                        getY() + (getHeight() - 8) / 2,
                        TEXT,
                        false);
            }
        };
    }

    static PocketButton.Builder button(Component label, Button.OnPress action) {
        return new PocketButton.Builder(label, action);
    }

    static void selected(Button button, BooleanSupplier selected) {
        ((PocketButton) button).setSelected(selected);
    }

    /** The width a button needs for its label, never smaller than a comfortable target. */
    static int buttonWidth(Font font, Component label) {
        return Math.max(40, font.width(label) + 16);
    }

    /**
     * A field-like control with a chevron: it opens a list of choices. The current one may show an
     * item icon before its name.
     */
    static void dropdown(
            GuiGraphicsExtractor graphics,
            Font font,
            Component label,
            net.minecraft.world.item.@Nullable ItemStack icon,
            int x,
            int y,
            int width,
            int height,
            boolean open,
            boolean highlighted,
            boolean active) {
        graphics.fill(x, y, x + width, y + height, highlighted ? RAISED : WELL);
        graphics.outline(x, y, width, height, open ? SIGNAL : highlighted ? LINE_STRONG : LINE);
        int textX = x + 6;
        if (icon != null && !icon.isEmpty()) {
            graphics.item(icon, x + 2, y + (height - 16) / 2);
            textX = x + 21;
        }
        graphics.text(
                font,
                fit(font, label.getString(), x + width - 14 - textX),
                textX,
                y + (height - 8) / 2,
                active ? TEXT : FAINT,
                false);
        chevron(graphics, x + width - 9, y + height / 2, !open, active ? MUTED : FAINT);
    }

    /** A 10-pixel box, amber with a check mark when checked. */
    static void checkbox(GuiGraphicsExtractor graphics, int x, int y, boolean checked) {
        if (!checked) {
            graphics.outline(x, y, 10, 10, LINE_STRONG);
            return;
        }
        graphics.fill(x, y, x + 10, y + 10, AMBER);
        // The short stroke down to the corner, then the long one up to the right.
        for (int i = 0; i < 2; i++)
            graphics.fill(x + 2 + i, y + 5 + i, x + 4 + i, y + 6 + i, ON_FILL);
        for (int i = 0; i < 4; i++)
            graphics.fill(x + 4 + i, y + 6 - i, x + 6 + i, y + 7 - i, ON_FILL);
    }

    /** A small V (or caret) pointing down when {@code down}, else right. */
    static void chevron(GuiGraphicsExtractor graphics, int cx, int cy, boolean down, int color) {
        for (int i = 0; i < 3; i++) {
            if (down) {
                graphics.fill(cx - 3 + i, cy - 1 + i, cx - 2 + i, cy + i, color);
                graphics.fill(cx + 2 - i, cy - 1 + i, cx + 3 - i, cy + i, color);
            } else {
                graphics.fill(cx - 1 + i, cy - 3 + i, cx + i, cy - 2 + i, color);
                graphics.fill(cx - 1 + i, cy + 2 - i, cx + i, cy + 3 - i, color);
            }
        }
    }

    static void title(
            GuiGraphicsExtractor graphics, Font font, Component title, int x, int y, int width) {
        graphics.text(
                font,
                fit(font, title.getString(), Math.max(8, width - 16)),
                x + 8,
                y + 9,
                TEXT,
                false);
    }

    /**
     * A quiet see-through backing for read-only overlays on the map (coordinates, scale, legend),
     * with its corners cut by a pixel; controls keep the solid {@link #panel}.
     */
    static void glass(GuiGraphicsExtractor graphics, int x, int y, int width, int height) {
        int c = 0xC4141416;
        graphics.fill(x + 1, y, x + width - 1, y + 1, c);
        graphics.fill(x, y + 1, x + width, y + height - 1, c);
        graphics.fill(x + 1, y + height - 1, x + width - 1, y + height, c);
    }

    static void panel(GuiGraphicsExtractor graphics, int x, int y, int width, int height) {
        graphics.fill(x, y, x + width, y + height, SURFACE);
        graphics.outline(x, y, width, height, LINE);
    }

    /** A recessed area for inputs, slots and previews. */
    static void well(GuiGraphicsExtractor graphics, int x, int y, int width, int height) {
        graphics.fill(x, y, x + width, y + height, WELL);
        graphics.outline(x, y, width, height, LINE);
    }

    static void colorSample(
            GuiGraphicsExtractor graphics, int x, int y, int width, int height, int color) {
        // The checkerboard only shows through a see-through color.
        if (color >>> 24 != 0xFF)
            for (int row = 0; row < height; row += 4)
                for (int column = 0; column < width; column += 4)
                    graphics.fill(
                            x + column,
                            y + row,
                            x + Math.min(column + 4, width),
                            y + Math.min(row + 4, height),
                            ((row + column) / 4 & 1) == 0 ? 0xFFB0B0B0 : 0xFF606060);
        graphics.fill(x, y, x + width, y + height, color);
    }

    /** The wash and keyboard outline of a borderless widget. */
    static void hoverFrame(
            GuiGraphicsExtractor graphics,
            AbstractWidget widget,
            boolean hover,
            boolean keyboardFocused) {
        int x = widget.getX(), y = widget.getY();
        if (hover) graphics.fill(x, y, widget.getRight(), widget.getBottom(), HOVER_WASH);
        if (keyboardFocused) graphics.outline(x, y, widget.getWidth(), widget.getHeight(), SIGNAL);
    }

    /** A list row: a wash on hover, a signal tint when selected. */
    static void row(
            GuiGraphicsExtractor graphics,
            int x,
            int y,
            int width,
            int height,
            boolean hovered,
            boolean selected) {
        if (selected) {
            graphics.fill(x, y, x + width, y + height, SIGNAL_TINT);
            graphics.outline(x, y, width, height, hovered ? SIGNAL : SIGNAL_DEEP);
        } else if (hovered) {
            graphics.fill(x, y, x + width, y + height, HOVER_WASH);
        }
    }

    static void section(
            GuiGraphicsExtractor graphics, Font font, String title, int x, int y, int width) {
        title = fit(font, title, width);
        graphics.text(font, title, x, y, TEXT, false);
        int lineX = x + font.width(title) + 6;
        if (lineX < x + width) graphics.fill(lineX, y + 4, x + width, y + 5, LINE);
    }

    /** A thin scrollbar thumb on a faint track, drawn by every list. */
    static void scrollbar(
            GuiGraphicsExtractor graphics,
            int x,
            int y,
            int height,
            int thumbY,
            int thumbHeight,
            boolean active) {
        graphics.fill(x + 1, y, x + 3, y + height, 0x40000000);
        graphics.fill(x + 1, thumbY, x + 3, thumbY + thumbHeight, active ? MUTED : LINE_STRONG);
    }

    static final int SWITCH_WIDTH = 22, SWITCH_HEIGHT = 12;

    /**
     * An on/off switch: a green track with the knob right when on, a red track with the knob left
     * when off. A disabled switch keeps faded versions of both, so its state still reads.
     */
    static void switchTrack(
            GuiGraphicsExtractor graphics,
            int x,
            int y,
            boolean on,
            boolean active,
            boolean hover) {
        int track =
                on
                        ? !active ? ON_FILL_DIM : hover ? ON_FILL_GREEN_HOVER : ON_FILL_GREEN
                        : !active ? OFF_FILL_DIM : hover ? OFF_FILL_RED_HOVER : OFF_FILL_RED;
        int edge =
                on
                        ? !active ? ON_EDGE_DIM : hover ? GREEN : ON_EDGE
                        : !active ? OFF_EDGE_DIM : hover ? RED : OFF_EDGE;
        graphics.fill(x, y, x + SWITCH_WIDTH, y + SWITCH_HEIGHT, track);
        graphics.outline(x, y, SWITCH_WIDTH, SWITCH_HEIGHT, edge);
        int knob = SWITCH_HEIGHT - 4;
        int kx = on ? x + SWITCH_WIDTH - 2 - knob : x + 2;
        graphics.fill(
                kx, y + 2, kx + knob, y + 2 + knob, !active ? FAINT : on ? 0xFFFFFFFF : 0xFFC4C4C8);
    }

    static String fit(Font font, String text, int width) {
        return font.width(text) <= width
                ? text
                : font.plainSubstrByWidth(text, Math.max(0, width - font.width("…"))) + "…";
    }
}
