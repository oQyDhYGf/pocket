package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * An on/off control drawn as a switch. Its message stays the readable state (such as "On"), so
 * narration and tooltips still say it; an optional caption is drawn to the switch's left.
 */
final class SwitchButton extends PocketButton {
    private final BooleanSupplier on;
    private final Component caption;
    private Component name;
    private BooleanSupplier dimmed = () -> false;

    SwitchButton(Component message, Component caption, BooleanSupplier on, OnPress press) {
        super(0, 0, 0, PocketStyle.CONTROL_HEIGHT, message, press, DEFAULT_NARRATION);
        this.on = on;
        this.caption = caption;
        var font = Minecraft.getInstance().font;
        setWidth(
                caption == null
                        ? PocketStyle.SWITCH_WIDTH + 8
                        : font.width(caption) + PocketStyle.SWITCH_WIDTH + 14);
    }

    /**
     * The setting this switch controls, said before its state when the switch has no visible
     * caption, so narration does not depend on a tooltip repeating the row's label.
     */
    SwitchButton named(Component name) {
        this.name = name;
        return this;
    }

    /**
     * Draws the switch in its disabled look while {@code dimmed} holds, for a setting that waits on
     * another one. It stays clickable, so its value can be prepared in advance.
     */
    SwitchButton dimmedWhen(BooleanSupplier dimmed) {
        this.dimmed = dimmed;
        return this;
    }

    @Override
    protected MutableComponent createNarrationMessage() {
        var state = super.createNarrationMessage();
        return name == null ? state : UiText.component("%s, %s", name, state);
    }

    @Override
    protected void extractContents(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        var font = Minecraft.getInstance().font;
        boolean hover = active && (isHovered() || keyboardFocused());
        if (hover) graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.HOVER_WASH);
        if (keyboardFocused())
            graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
        int switchX = getRight() - 4 - PocketStyle.SWITCH_WIDTH;
        boolean live = active && !dimmed.getAsBoolean();
        if (caption != null)
            graphics.text(
                    font,
                    PocketStyle.fit(font, caption.getString(), switchX - getX() - 8),
                    getX() + 4,
                    getY() + (getHeight() - 8) / 2,
                    live ? PocketStyle.TEXT : PocketStyle.FAINT,
                    false);
        PocketStyle.switchTrack(
                graphics,
                switchX,
                getY() + (getHeight() - PocketStyle.SWITCH_HEIGHT) / 2,
                on.getAsBoolean(),
                live,
                hover);
    }
}
