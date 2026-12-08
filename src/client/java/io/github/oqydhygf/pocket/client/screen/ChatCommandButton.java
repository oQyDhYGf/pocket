package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.input.InputQuirks;
import org.lwjgl.glfw.GLFW;

/** Offers the command editor while a command is typed in chat; Ctrl/Cmd+E opens it anytime. */
public final class ChatCommandButton {
    private ChatCommandButton() {}

    public static String shortcut() {
        return InputQuirks.REPLACE_CTRL_KEY_WITH_CMD_KEY ? "Cmd+E" : "Ctrl+E";
    }

    public static void attach(Minecraft client, ChatScreen screen, int width, int height) {
        EditBox input =
                screen.children().stream()
                        .filter(EditBox.class::isInstance)
                        .map(EditBox.class::cast)
                        .findFirst()
                        .orElse(null);
        if (input == null) return;
        var label = UiText.component("Command editor");
        int buttonWidth = client.font.width(label) + 12;
        // Mouse only: chat keeps the keyboard. Arrow keys must keep walking the history and Enter
        // must send, so the button never takes focus (its shortcut is Ctrl/Cmd+E).
        Button button =
                new PocketButton(
                        width - 2 - buttonWidth,
                        height - 32,
                        buttonWidth,
                        16,
                        label,
                        ignored -> CommandEditorScreen.openFromChat(client, input.getValue()),
                        narration -> narration.get()) {
                    @Override
                    public ComponentPath nextFocusPath(FocusNavigationEvent event) {
                        return null;
                    }

                    @Override
                    public void setFocused(boolean focused) {
                        super.setFocused(false);
                    }
                };
        button.setTooltip(
                Tooltip.create(
                        UiText.component(
                                "Edit this command with pickers for targets, items and data (%s).",
                                shortcut())));
        button.visible = input.getValue().startsWith("/");
        Screens.getWidgets(screen).add(button);
        ScreenEvents.afterTick(screen)
                .register(ignored -> button.visible = input.getValue().startsWith("/"));
        ScreenKeyboardEvents.allowKeyPress(screen)
                .register(
                        (ignored, event) -> {
                            if (event.key() != GLFW.GLFW_KEY_E
                                    || !event.hasControlDownWithQuirk()
                                    || event.hasShiftDown()
                                    || event.hasAltDown()) return true;
                            CommandEditorScreen.openFromChat(client, input.getValue());
                            return false;
                        });
    }
}
