package io.github.oqydhygf.pocket.client.screen;

import net.minecraft.client.Minecraft;
import net.minecraft.client.NarratorStatus;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Information drawn by its containing row. It never reacts to clicks; keyboard focus only stops
 * here while the narrator is on, so sighted players are not walked through plain labels.
 */
class ReadableText extends AbstractWidget {
    private boolean alert;

    ReadableText(Component text) {
        super(0, 0, 1, 1, text);
    }

    /** Errors the player must notice, such as a failed save, always accept keyboard focus. */
    ReadableText alert() {
        alert = true;
        return this;
    }

    static boolean narratorOn() {
        Minecraft client = Minecraft.getInstance();
        return client != null && client.options.narrator().get() != NarratorStatus.OFF;
    }

    /** Whether Tab navigation should stop here. */
    protected boolean takesKeyboardFocus() {
        return alert || narratorOn();
    }

    @Override
    public @Nullable ComponentPath nextFocusPath(FocusNavigationEvent event) {
        return takesKeyboardFocus() ? super.nextFocusPath(event) : null;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        return false;
    }

    @Override
    protected void extractWidgetRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard())
            graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.LINE_STRONG);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, getMessage());
    }

    @Override
    public void playDownSound(SoundManager sounds) {}
}
