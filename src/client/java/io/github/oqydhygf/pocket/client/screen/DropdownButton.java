package io.github.oqydhygf.pocket.client.screen;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/** A button that opens a list of choices, drawn like a field with a chevron so it reads as one. */
class DropdownButton extends PocketButton {
    DropdownButton(Component label, OnPress press) {
        super(0, 0, 100, PocketStyle.CONTROL_HEIGHT, label, press, DEFAULT_NARRATION);
    }

    @Override
    protected void extractContents(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        PocketStyle.dropdown(
                graphics,
                Minecraft.getInstance().font,
                getMessage(),
                null,
                getX(),
                getY(),
                getWidth(),
                getHeight(),
                false,
                active && (isHovered() || keyboardFocused()),
                active);
        if (keyboardFocused())
            graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
    }
}
