package io.github.oqydhygf.pocket.client.screen;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * Centered modal panel drawn over a parent screen with a dim backdrop and click-outside dismiss.
 */
abstract class ModalOverlayScreen extends Screen implements OverlayScreen {
    protected final Screen parent;
    protected int panelX, panelY, panelWidth, panelHeight;

    protected ModalOverlayScreen(Screen parent, Component title) {
        super(title);
        this.parent = parent;
    }

    @Override
    public Screen underlay() {
        return parent;
    }

    /** Matches the parent viewport size and centers a panel of the requested dimensions. */
    protected void layoutPanel(int panelWidth, int panelHeight) {
        if (parent.width != width || parent.height != height) parent.resize(width, height);
        this.panelWidth = panelWidth;
        this.panelHeight = panelHeight;
        this.panelX = (width - panelWidth) / 2;
        this.panelY = Math.max(6, (height - panelHeight) / 2);
    }

    /** Called when the user clicks outside the modal panel; defaults to closing. */
    protected void onOutsideClick() {
        onClose();
    }

    /** Draws the panel header (title + divider). Subclasses may override to add a leading icon. */
    protected void drawPanelHeader(GuiGraphicsExtractor graphics) {
        PocketStyle.title(graphics, font, title, panelX + 4, panelY, panelWidth - 8);
        graphics.fill(
                panelX + 1, panelY + 22, panelX + panelWidth - 1, panelY + 23, PocketStyle.LINE);
    }

    /** Draws the dim, the panel and its header over the parent, before the content. */
    protected void drawPanel(GuiGraphicsExtractor graphics) {
        graphics.fill(0, 0, width, height, 0x88000000);
        PocketStyle.panel(graphics, panelX, panelY, panelWidth, panelHeight);
        drawPanelHeader(graphics);
    }

    /** Draws content inside the panel, before widgets. */
    protected void drawPanelContent(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {}

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        boolean inside =
                event.x() >= panelX
                        && event.x() < panelX + panelWidth
                        && event.y() >= panelY
                        && event.y() < panelY + panelHeight;
        if (!inside) {
            onOutsideClick();
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public void extractBackground(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        parent.extractBackground(graphics, mouseX, mouseY, delta);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        parent.extractRenderState(graphics, -1, -1, delta);
        drawPanel(graphics);
        drawPanelContent(graphics, mouseX, mouseY, delta);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
    }

    @Override
    public boolean isPauseScreen() {
        return parent.isPauseScreen();
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }

    @Override
    public void removed() {
        if (OverlayScreen.root(this) instanceof MapScreen map) map.coverRemoved();
        super.removed();
    }
}
