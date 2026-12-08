package io.github.oqydhygf.pocket.client.screen;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * A flat text field: a recessed well with a 1-pixel edge that turns signal-colored while typing.
 * Vanilla draws the text flush left when unbordered, so it is shifted by the padding for both
 * drawing and clicks.
 */
class PocketEditBox extends EditBox {
    private static final int PAD = 5;
    private boolean shifted;

    PocketEditBox(Font font, int x, int y, int width, int height, Component message) {
        super(font, x, y, width, height, message);
        setBordered(false);
        setTextColor(PocketStyle.TEXT);
        setTextColorUneditable(PocketStyle.FAINT);
    }

    /** Hints read as placeholders, quieter than typed text. */
    @Override
    public void setHint(Component hint) {
        super.setHint(hint.copy().withStyle(style -> style.withColor(PocketStyle.MUTED)));
    }

    @Override
    public int getInnerWidth() {
        return shifted ? getWidth() : getWidth() - PAD * 2;
    }

    @Override
    public void extractWidgetRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (!isVisible()) return;
        boolean focused = isFocused();
        graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.WELL);
        graphics.outline(
                getX(),
                getY(),
                getWidth(),
                getHeight(),
                !isActive()
                        ? PocketStyle.LINE
                        : focused
                                ? PocketStyle.SIGNAL
                                : isHovered() ? PocketStyle.LINE_STRONG : PocketStyle.LINE);
        withShiftedTextArea(() -> super.extractWidgetRenderState(graphics, mouseX, mouseY, delta));
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        withShiftedTextArea(() -> super.onClick(event, doubleClick));
    }

    @Override
    protected void onDrag(MouseButtonEvent event, double dx, double dy) {
        withShiftedTextArea(() -> super.onDrag(event, dx, dy));
    }

    private void withShiftedTextArea(Runnable action) {
        int x = getX(), y = getY(), width = getWidth(), height = getHeight();
        shift(x + PAD, y + (height - 8) / 2, width - PAD * 2, 9);
        try {
            action.run();
        } finally {
            shift(x, y, width, height);
        }
    }

    /** Moves the text area without notifying layout code. */
    private void shift(int x, int y, int width, int height) {
        shifted = !shifted;
        super.setX(x);
        super.setY(y);
        super.setWidth(width);
        super.setHeight(height);
    }
}
