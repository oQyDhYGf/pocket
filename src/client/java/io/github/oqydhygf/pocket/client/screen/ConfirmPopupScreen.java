package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Asks before something that cannot be undone, over the screen that asked, in the mod's own panel
 * style: what will happen, then Cancel and a red button that does it.
 */
final class ConfirmPopupScreen extends ModalOverlayScreen {
    private final Component message;
    private final Component confirm;
    private final Runnable action;
    private List<FormattedCharSequence> lines = List.of();

    ConfirmPopupScreen(
            Screen parent, Component title, Component message, Component confirm, Runnable action) {
        super(parent, title);
        this.message = message;
        this.confirm = confirm;
        this.action = action;
    }

    @Override
    protected void init() {
        int panelWidth = Math.min(width - 20, 280);
        lines = font.split(message, panelWidth - 24);
        layoutPanel(panelWidth, 28 + lines.size() * 10 + 10 + PocketStyle.CONTROL_HEIGHT + 10);
        ReadableText text = addRenderableWidget(new ReadableText(message));
        text.setRectangle(this.panelWidth - 24, lines.size() * 10, panelX + 12, panelY + 28);
        int buttonY = panelY + panelHeight - PocketStyle.CONTROL_HEIGHT - 10;
        int buttonWidth = Math.max(70, font.width(confirm) + 16);
        int right = panelX + this.panelWidth - 12;
        addRenderableWidget(
                PocketStyle.button(UiText.component("Cancel"), button -> onClose())
                        .bounds(
                                right - buttonWidth - 4 - 70,
                                buttonY,
                                70,
                                PocketStyle.CONTROL_HEIGHT)
                        .build());
        addRenderableWidget(
                PocketStyle.button(
                                confirm,
                                button -> {
                                    onClose();
                                    action.run();
                                })
                        .danger()
                        .bounds(
                                right - buttonWidth,
                                buttonY,
                                buttonWidth,
                                PocketStyle.CONTROL_HEIGHT)
                        .build());
    }

    @Override
    protected void setInitialFocus() {
        // Cancel, so Enter never confirms by accident.
        setInitialFocus(children().get(children().size() - 2));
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
