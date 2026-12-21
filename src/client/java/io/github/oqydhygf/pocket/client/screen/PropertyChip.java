package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.text.UiText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * One property chip in play, split into two keyboard-focusable buttons: clicking the label edits
 * the filter and column settings, and the companion × button removes the property.
 */
final class PropertyChip extends Button {
    static final int REMOVE_WIDTH = 16;
    private final EncyclopediaScreen<?> screen;
    private final EncyclopediaProperty<?> property;
    private final RemoveButton removeButton;

    PropertyChip(
            EncyclopediaScreen<?> screen,
            EncyclopediaProperty<?> property,
            String label,
            int x,
            int y,
            int totalWidth) {
        super(
                x,
                y,
                Math.max(20, totalWidth - REMOVE_WIDTH),
                PocketStyle.CONTROL_HEIGHT,
                Component.literal(label),
                ignored -> screen.editProperty(property),
                narration -> UiText.component("%s. Press to edit.", label));
        this.screen = screen;
        this.property = property;
        var edit = UiText.component("Edit filter or column");
        setTooltip(
                Tooltip.create(
                        Minecraft.getInstance().font.width(label) <= getWidth() - 8
                                ? edit
                                : Component.literal(label + "\n").append(edit)));
        this.removeButton =
                new RemoveButton(screen, property, label, getRight(), y, REMOVE_WIDTH, getHeight());
    }

    EncyclopediaProperty<?> property() {
        return property;
    }

    Button removeButton() {
        return removeButton;
    }

    @Override
    protected void extractContents(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        var font = Minecraft.getInstance().font;
        boolean column = screen.isColumn(property);
        boolean filtering = screen.filter(property).active();
        boolean focused = isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard();
        if (column) graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.RAISED);
        else {
            // Draw top, left and bottom edges so the companion × finishes the frame seamlessly.
            graphics.fill(getX(), getY(), getRight(), getY() + 1, PocketStyle.LINE_STRONG);
            graphics.fill(
                    getX(), getBottom() - 1, getRight(), getBottom(), PocketStyle.LINE_STRONG);
            graphics.fill(getX(), getY(), getX() + 1, getBottom(), PocketStyle.LINE_STRONG);
        }
        if (isHovered() || focused)
            graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.HOVER_WASH);
        if (filtering) graphics.fill(getX(), getY(), getX() + 2, getBottom(), PocketStyle.AMBER);
        if (focused) graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
        // Keep active filters bright even when hidden from the table columns.
        int textColor = column || filtering ? PocketStyle.TEXT : PocketStyle.TEXT_OFF;
        graphics.text(
                font,
                PocketStyle.fit(font, getMessage().getString(), getWidth() - 8),
                getX() + 6,
                getY() + 5,
                textColor,
                false);
    }

    /** Companion focusable × button beside a {@link PropertyChip}. */
    static final class RemoveButton extends Button {
        private final EncyclopediaScreen<?> screen;
        private final EncyclopediaProperty<?> property;

        RemoveButton(
                EncyclopediaScreen<?> screen,
                EncyclopediaProperty<?> property,
                String label,
                int x,
                int y,
                int width,
                int height) {
            super(
                    x,
                    y,
                    width,
                    height,
                    Component.literal("×"),
                    ignored -> screen.removeProperty(property),
                    narration -> UiText.component("Remove %s", label));
            this.screen = screen;
            this.property = property;
            setTooltip(Tooltip.create(UiText.component("Remove")));
        }

        EncyclopediaProperty<?> property() {
            return property;
        }

        @Override
        protected void extractContents(
                GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            var font = Minecraft.getInstance().font;
            boolean column = screen.isColumn(property);
            boolean focused =
                    isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard();
            if (column) graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.RAISED);
            else {
                graphics.fill(getX(), getY(), getRight(), getY() + 1, PocketStyle.LINE_STRONG);
                graphics.fill(
                        getX(), getBottom() - 1, getRight(), getBottom(), PocketStyle.LINE_STRONG);
                graphics.fill(
                        getRight() - 1, getY(), getRight(), getBottom(), PocketStyle.LINE_STRONG);
            }
            if (isHovered() || focused) {
                graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.HOVER_WASH);
                graphics.fill(getX(), getY() + 2, getX() + 1, getBottom() - 2, PocketStyle.LINE);
            }
            if (focused)
                graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
            graphics.text(
                    font,
                    "×",
                    getX() + (getWidth() - font.width("×")) / 2,
                    getY() + 5,
                    isHovered() || focused ? PocketStyle.RED_HOVER : PocketStyle.MUTED,
                    false);
        }
    }
}
