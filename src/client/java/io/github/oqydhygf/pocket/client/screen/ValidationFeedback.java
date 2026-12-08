package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Bounded, scrollable validation text; narration always receives the complete explanation. */
final class ValidationFeedback extends ReadableText {
    private final Font font;
    private int firstLine;
    private boolean scrollHint;

    ValidationFeedback(Font font) {
        super(Component.empty());
        this.font = font;
    }

    @Override
    public void setMessage(Component message) {
        if (!getMessage().equals(message)) firstLine = 0;
        super.setMessage(message);
    }

    /** Long explanations scroll with the arrow keys, so they stay reachable by Tab. */
    @Override
    protected boolean takesKeyboardFocus() {
        return narratorOn() || lastStart() > 0;
    }

    private int visibleLines() {
        return Math.max(1, (getHeight() - 8) / 9);
    }

    private int lastStart() {
        return Math.max(0, font.split(getMessage(), getWidth() - 12).size() - visibleLines());
    }

    @Override
    protected void extractWidgetRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        var lines = font.split(getMessage(), getWidth() - 12);
        boolean overflow = lines.size() > visibleLines();
        if (scrollHint != overflow) {
            setTooltip(
                    overflow
                            ? Tooltip.create(
                                    UiText.component(
                                            "Scroll or use the arrow keys to read the full error."))
                            : null);
            scrollHint = overflow;
        }
        firstLine = Math.clamp(firstLine, 0, lastStart());
        PocketStyle.panel(graphics, getX(), getY(), getWidth(), getHeight());
        graphics.enableScissor(getX() + 3, getY() + 3, getRight() - 3, getBottom() - 3);
        for (int i = firstLine; i < Math.min(lines.size(), firstLine + visibleLines()); i++)
            graphics.text(
                    font,
                    lines.get(i),
                    getX() + 4,
                    getY() + 4 + (i - firstLine) * 9,
                    PocketStyle.RED);
        graphics.disableScissor();
        if (lastStart() > 0) {
            int thumbY = getY() + 3 + (getHeight() - 12) * firstLine / lastStart();
            graphics.fill(getRight() - 4, thumbY, getRight() - 2, thumbY + 6, PocketStyle.MUTED);
        }
        super.extractWidgetRenderState(graphics, mouseX, mouseY, delta);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (!isMouseOver(x, y)) return false;
        firstLine = Math.clamp(firstLine - (int) Math.signum(vertical), 0, lastStart());
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!isFocused()) return false;
        switch (event.key()) {
            case GLFW.GLFW_KEY_DOWN -> firstLine++;
            case GLFW.GLFW_KEY_UP -> firstLine--;
            case GLFW.GLFW_KEY_PAGE_DOWN -> firstLine += visibleLines();
            case GLFW.GLFW_KEY_PAGE_UP -> firstLine -= visibleLines();
            case GLFW.GLFW_KEY_HOME -> firstLine = 0;
            case GLFW.GLFW_KEY_END -> firstLine = lastStart();
            default -> {
                return super.keyPressed(event);
            }
        }
        firstLine = Math.clamp(firstLine, 0, lastStart());
        return true;
    }
}
