package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.text.UiText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** An active filter: clicking edits it, and its × removes it. */
final class FilterChip extends Button {
    private static final int REMOVE_WIDTH = 14;
    private final EncyclopediaScreen<?> screen;
    private final EncyclopediaProperty<?> property;
    private boolean removing;

    FilterChip(
            EncyclopediaScreen<?> screen,
            EncyclopediaProperty<?> property,
            String label,
            int x,
            int y,
            int width) {
        super(
                x,
                y,
                width,
                PocketStyle.CONTROL_HEIGHT,
                Component.literal(label),
                ignored -> {},
                narration -> UiText.component("Filter %s. Press to edit.", label));
        this.screen = screen;
        this.property = property;
        setTooltip(
                Tooltip.create(
                        UiText.component("%s\nClick to edit; × removes the filter.", label)));
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        removing = event.x() >= getRight() - REMOVE_WIDTH;
        super.onClick(event, doubleClick);
    }

    @Override
    public void onPress(net.minecraft.client.input.InputWithModifiers input) {
        if (removing) screen.removeFilter(property);
        else screen.editFilter(property);
        removing = false;
    }

    @Override
    protected void extractContents(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        var font = Minecraft.getInstance().font;
        boolean overRemove = isHovered() && mouseX >= getRight() - REMOVE_WIDTH;
        graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.RAISED);
        if (isHovered() && !overRemove)
            graphics.fill(
                    getX(), getY(), getRight() - REMOVE_WIDTH, getBottom(), PocketStyle.HOVER_WASH);
        graphics.fill(getX(), getY(), getX() + 2, getBottom(), PocketStyle.AMBER);
        if (isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard())
            graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
        graphics.text(
                font,
                PocketStyle.fit(font, getMessage().getString(), getWidth() - REMOVE_WIDTH - 8),
                getX() + 6,
                getY() + 5,
                PocketStyle.TEXT,
                false);
        graphics.text(
                font,
                "×",
                getRight() - REMOVE_WIDTH + 4,
                getY() + 5,
                overRemove ? PocketStyle.RED : PocketStyle.MUTED,
                false);
    }
}
