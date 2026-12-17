package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.text.UiText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * One property in play. A filled chip is a column and an outlined one is not; an amber edge means
 * it filters. Clicking it edits all of that, and its × takes the property out.
 */
final class PropertyChip extends Button {
    private static final int REMOVE_WIDTH = 14;
    private final EncyclopediaScreen<?> screen;
    private final EncyclopediaProperty<?> property;
    private boolean removing;

    PropertyChip(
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
                narration -> UiText.component("%s. Press to edit.", label));
        this.screen = screen;
        this.property = property;
        boolean column = screen.isColumn(property);
        boolean filtering = screen.filter(property).active();
        String state =
                column && filtering
                        ? UiText.mark("A column and a filter.")
                        : column
                                ? UiText.mark("A column.")
                                : filtering
                                        ? UiText.mark("A filter without a column.")
                                        : UiText.mark("Neither a column nor a filter yet.");
        setTooltip(
                Tooltip.create(
                        UiText.component(
                                "%s\n%s\nClick to change it; × removes it.",
                                label, UiText.text(state))));
    }

    EncyclopediaProperty<?> property() {
        return property;
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        removing = event.x() >= getRight() - REMOVE_WIDTH;
        super.onClick(event, doubleClick);
    }

    @Override
    public void onPress(InputWithModifiers input) {
        if (removing) screen.removeProperty(property);
        else screen.editProperty(property);
        removing = false;
    }

    @Override
    protected void extractContents(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        var font = Minecraft.getInstance().font;
        boolean column = screen.isColumn(property);
        boolean filtering = screen.filter(property).active();
        boolean overRemove = isHovered() && mouseX >= getRight() - REMOVE_WIDTH;
        if (column) graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.RAISED);
        else graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.LINE_STRONG);
        if (isHovered() && !overRemove)
            graphics.fill(
                    getX(), getY(), getRight() - REMOVE_WIDTH, getBottom(), PocketStyle.HOVER_WASH);
        if (filtering) graphics.fill(getX(), getY(), getX() + 2, getBottom(), PocketStyle.AMBER);
        if (isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard())
            graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
        graphics.text(
                font,
                PocketStyle.fit(font, getMessage().getString(), getWidth() - REMOVE_WIDTH - 8),
                getX() + 6,
                getY() + 5,
                column ? PocketStyle.TEXT : PocketStyle.TEXT_OFF,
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
