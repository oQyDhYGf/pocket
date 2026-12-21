package io.github.oqydhygf.pocket.client.screen;

import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * A flat button. {@link Kind#PRIMARY} is the one action a screen exists for, {@link Kind#DANGER}
 * deletes or clears, {@link Kind#QUIET} is for navigation and inline actions that should not
 * compete with content, {@link Kind#TOGGLE} turns something on or off. A selected button (a chosen
 * tab or option) takes the signal tint; a selected toggle is on and turns green.
 */
class PocketButton extends Button {
    enum Kind {
        DEFAULT,
        PRIMARY,
        DANGER,
        QUIET,
        /** One option of a connected group: neighbours share an edge, the chosen one is lit. */
        SEGMENT,
        /** An on/off button: green while its selected state holds, red while it does not. */
        TOGGLE
    }

    private BooleanSupplier selected = () -> false;
    private Kind kind = Kind.DEFAULT;
    private BooleanSupplier armed = () -> false;

    PocketButton(
            int x,
            int y,
            int width,
            int height,
            Component label,
            OnPress press,
            CreateNarration narration) {
        super(x, y, width, height, label, press, narration);
        setOverrideRenderHighlightedSprite(() -> false);
    }

    void setSelected(BooleanSupplier selected) {
        this.selected = selected;
    }

    protected boolean isSelected() {
        return selected.getAsBoolean();
    }

    /** A danger button waiting for its confirming second click turns solid red. */
    PocketButton armed(BooleanSupplier armed) {
        this.armed = armed;
        return this;
    }

    protected boolean isArmed() {
        return armed.getAsBoolean();
    }

    PocketButton kind(Kind kind) {
        this.kind = kind;
        return this;
    }

    Kind kind() {
        return kind;
    }

    protected boolean keyboardFocused() {
        return isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard();
    }

    /** Fill and edge for the button's state; subclasses draw their own content on top. */
    protected void extractButtonBackground(GuiGraphicsExtractor graphics) {
        boolean hover = active && (isHovered() || keyboardFocused());
        boolean chosen = isSelected();
        int fill, edge;
        switch (kind) {
            case PRIMARY -> {
                fill =
                        !active
                                ? PocketStyle.DISABLED_FILL
                                : hover ? PocketStyle.SIGNAL_HOVER : PocketStyle.SIGNAL;
                edge = !active ? PocketStyle.LINE : 0;
            }
            case DANGER -> {
                if (!active) {
                    fill = PocketStyle.DISABLED_FILL;
                    edge = PocketStyle.LINE;
                } else if (isArmed()) {
                    fill = hover ? 0xFFEF8183 : PocketStyle.RED;
                    edge = 0;
                } else {
                    fill = hover ? 0xFF3A2224 : PocketStyle.RAISED;
                    edge = hover ? PocketStyle.RED : 0xFF6E3A3D;
                }
            }
            case QUIET -> {
                fill = chosen ? PocketStyle.SIGNAL_TINT : hover ? PocketStyle.HOVER_WASH : 0;
                edge = 0;
            }
            case SEGMENT -> {
                fill =
                        !active
                                ? PocketStyle.DISABLED_FILL
                                : chosen
                                        ? hover ? PocketStyle.LINE_STRONG : PocketStyle.RAISED_HOVER
                                        : hover ? PocketStyle.RAISED : PocketStyle.WELL;
                edge = hover ? PocketStyle.LINE_STRONG : PocketStyle.LINE;
            }
            case TOGGLE -> {
                if (!active) {
                    fill = chosen ? PocketStyle.ON_FILL_DIM : PocketStyle.OFF_FILL_DIM;
                    edge = chosen ? PocketStyle.ON_EDGE_DIM : PocketStyle.OFF_EDGE_DIM;
                } else if (chosen) {
                    fill = hover ? PocketStyle.ON_FILL_GREEN_HOVER : PocketStyle.ON_FILL_GREEN;
                    edge = hover ? PocketStyle.GREEN : PocketStyle.ON_EDGE;
                } else {
                    fill = hover ? PocketStyle.OFF_FILL_RED_HOVER : PocketStyle.OFF_FILL_RED;
                    edge = hover ? PocketStyle.RED : PocketStyle.OFF_EDGE;
                }
            }
            default -> {
                fill =
                        !active
                                ? PocketStyle.DISABLED_FILL
                                : chosen
                                        ? PocketStyle.SIGNAL_TINT
                                        : hover ? PocketStyle.RAISED_HOVER : PocketStyle.RAISED;
                edge =
                        chosen
                                ? PocketStyle.SIGNAL_DEEP
                                : hover ? PocketStyle.LINE_STRONG : PocketStyle.LINE;
            }
        }
        if (fill != 0) graphics.fill(getX(), getY(), getRight(), getBottom(), fill);
        if (edge != 0) graphics.outline(getX(), getY(), getWidth(), getHeight(), edge);
        if (kind == Kind.SEGMENT && chosen && active)
            graphics.fill(
                    getX() + 1,
                    getBottom() - 3,
                    getRight() - 1,
                    getBottom() - 1,
                    PocketStyle.SIGNAL);
        if (keyboardFocused())
            graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
    }

    protected int labelColor() {
        if (!active) return PocketStyle.FAINT;
        return switch (kind) {
            case PRIMARY -> PocketStyle.ON_FILL;
            case DANGER -> isArmed() ? PocketStyle.ON_FILL : 0xFFF2A3A5;
            case QUIET, SEGMENT ->
                    isSelected() || isHovered() || keyboardFocused()
                            ? PocketStyle.TEXT
                            : PocketStyle.MUTED;
            default -> PocketStyle.TEXT;
        };
    }

    @Override
    protected void extractContents(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        extractButtonBackground(graphics);
        var font = Minecraft.getInstance().font;
        Component message = getMessage();
        int room = getWidth() - 8;
        int y = getY() + (getHeight() - 8) / 2;
        if (font.width(message) <= room) {
            graphics.text(
                    font,
                    message,
                    getX() + (getWidth() - font.width(message)) / 2,
                    y,
                    labelColor(),
                    false);
        } else {
            String text = PocketStyle.fit(font, message.getString(), room);
            graphics.text(font, text, getX() + 4, y, labelColor(), false);
        }
    }

    static final class Builder {
        private final Component label;
        private final OnPress press;
        private int x, y;
        private int width = -1, height = PocketStyle.CONTROL_HEIGHT;
        private Tooltip tooltip;
        private CreateNarration narration = DEFAULT_NARRATION;
        private Kind kind = Kind.DEFAULT;
        private BooleanSupplier armed = () -> false;

        Builder(Component label, OnPress press) {
            this.label = label;
            this.press = press;
        }

        Builder bounds(int x, int y, int width, int height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            return this;
        }

        Builder tooltip(Tooltip tooltip) {
            this.tooltip = tooltip;
            return this;
        }

        Builder createNarration(CreateNarration narration) {
            this.narration = narration;
            return this;
        }

        Builder primary() {
            kind = Kind.PRIMARY;
            return this;
        }

        Builder danger() {
            kind = Kind.DANGER;
            return this;
        }

        Builder quiet() {
            kind = Kind.QUIET;
            return this;
        }

        Builder armed(BooleanSupplier armed) {
            this.armed = armed;
            return this;
        }

        Builder segment() {
            kind = Kind.SEGMENT;
            return this;
        }

        /** An on/off button; give it its state with {@link PocketStyle#selected}. */
        Builder toggle() {
            kind = Kind.TOGGLE;
            return this;
        }

        PocketButton build() {
            int w =
                    width >= 0
                            ? width
                            : PocketStyle.buttonWidth(Minecraft.getInstance().font, label);
            var button = new PocketButton(x, y, w, height, label, press, narration);
            button.kind(kind);
            button.armed(armed);
            button.setTooltip(tooltip);
            return button;
        }
    }
}
