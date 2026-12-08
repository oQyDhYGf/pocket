package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.config.Setting;
import java.util.function.IntSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/** A native button with a live color sample and an optional hex label. */
final class ColorSwatchButton extends PocketButton {
    private final IntSupplier color;
    private final boolean showHex;

    ColorSwatchButton(
            Component label, IntSupplier color, int width, boolean showHex, OnPress press) {
        super(0, 0, width, PocketStyle.CONTROL_HEIGHT, label, press, DEFAULT_NARRATION);
        this.color = color;
        this.showHex = showHex;
    }

    @Override
    protected void extractContents(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        extractButtonBackground(graphics);
        int size = Math.min(14, getHeight() - 6);
        int x = showHex ? getX() + 4 : getX() + (getWidth() - size) / 2;
        int y = getY() + (getHeight() - size) / 2;
        graphics.fill(x, y, x + size, y + size, PocketStyle.LINE);
        PocketStyle.colorSample(graphics, x + 1, y + 1, size - 2, size - 2, color.getAsInt());
        if (showHex)
            graphics.text(
                    Minecraft.getInstance().font,
                    Setting.colorHex(color.getAsInt()),
                    x + size + 5,
                    getY() + (getHeight() - 8) / 2,
                    active ? PocketStyle.TEXT : PocketStyle.MUTED);
    }
}
