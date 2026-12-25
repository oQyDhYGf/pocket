package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Asks before something that cannot be undone, over the screen that asked, in the mod's own panel
 * style: what will happen, then Cancel and a red button that does it.
 */
final class ConfirmPopupScreen extends InfoPopupScreen {
    private final Component confirm;
    private final Runnable action;

    ConfirmPopupScreen(
            Screen parent, Component title, Component message, Component confirm, Runnable action) {
        super(parent, title, message);
        this.confirm = confirm;
        this.action = action;
    }

    @Override
    protected void addButtons(int right, int y) {
        int buttonWidth = Math.max(70, font.width(confirm) + 16);
        addRenderableWidget(
                PocketStyle.button(UiText.component("Cancel"), button -> onClose())
                        .bounds(right - buttonWidth - 4 - 70, y, 70, PocketStyle.CONTROL_HEIGHT)
                        .build());
        addRenderableWidget(
                PocketStyle.button(
                                confirm,
                                button -> {
                                    onClose();
                                    action.run();
                                })
                        .danger()
                        .bounds(right - buttonWidth, y, buttonWidth, PocketStyle.CONTROL_HEIGHT)
                        .build());
    }

    @Override
    protected void setInitialFocus() {
        // Cancel, so Enter never confirms by accident.
        setInitialFocus(children().get(children().size() - 2));
    }
}
