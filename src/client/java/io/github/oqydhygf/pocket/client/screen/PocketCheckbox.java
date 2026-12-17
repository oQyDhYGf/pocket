package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * A box and its label, for choosing what to include, such as which properties are columns. On/off
 * settings use {@link SwitchButton} instead.
 */
final class PocketCheckbox extends PocketButton {
    private final BooleanSupplier checked;

    PocketCheckbox(Component label, BooleanSupplier checked, OnPress press) {
        super(
                0,
                0,
                Minecraft.getInstance().font.width(label) + 22,
                PocketStyle.CONTROL_HEIGHT,
                label,
                press,
                DEFAULT_NARRATION);
        this.checked = checked;
    }

    @Override
    protected MutableComponent createNarrationMessage() {
        return UiText.component(
                checked.getAsBoolean() ? "%s, checked" : "%s, not checked", getMessage());
    }

    @Override
    protected void extractContents(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        var font = Minecraft.getInstance().font;
        boolean hover = active && (isHovered() || keyboardFocused());
        if (hover) graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.HOVER_WASH);
        if (keyboardFocused())
            graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
        PocketStyle.checkbox(graphics, getX() + 4, getY() + 4, checked.getAsBoolean());
        graphics.text(
                font,
                getMessage().getString(),
                getX() + 18,
                getY() + 5,
                active ? PocketStyle.TEXT : PocketStyle.FAINT,
                false);
    }
}
