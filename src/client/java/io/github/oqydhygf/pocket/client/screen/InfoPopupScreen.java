package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** A short explanation over the screen that asked for it, in the mod's own panel style. */
public class InfoPopupScreen extends ModalOverlayScreen {
    private final Component message;
    private List<FormattedCharSequence> lines = List.of();

    InfoPopupScreen(Screen parent, Component title, Component message) {
        super(parent, title);
        this.message = message;
    }

    static void open(Screen parent, String title, String message) {
        Minecraft.getInstance()
                .gui
                .setScreen(
                        new InfoPopupScreen(
                                parent, UiText.component(title), UiText.component(message)));
    }

    @Override
    protected void init() {
        int panelWidth = Math.min(width - 20, 280);
        lines = font.split(message, panelWidth - 24);
        layoutPanel(panelWidth, 28 + lines.size() * 10 + 10 + PocketStyle.CONTROL_HEIGHT + 10);
        ReadableText text = addRenderableWidget(new ReadableText(message));
        text.setRectangle(this.panelWidth - 24, lines.size() * 10, panelX + 12, panelY + 28);
        addButtons(
                panelX + this.panelWidth - 12,
                panelY + panelHeight - PocketStyle.CONTROL_HEIGHT - 10);
    }

    /** Adds the buttons under the message, ending at {@code right}. */
    protected void addButtons(int right, int y) {
        addRenderableWidget(
                PocketStyle.button(UiText.component("Done"), button -> onClose())
                        .primary()
                        .bounds(right - 70, y, 70, PocketStyle.CONTROL_HEIGHT)
                        .build());
    }

    @Override
    protected void setInitialFocus() {
        setInitialFocus(children().getLast());
    }

    @Override
    protected void drawPanelContent(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        for (int i = 0; i < lines.size(); i++)
            graphics.text(font, lines.get(i), panelX + 12, panelY + 30 + i * 10, PocketStyle.MUTED);
    }

    @Override
    public Component getNarrationMessage() {
        return CommonComponents.joinForNarration(title, message);
    }
}
