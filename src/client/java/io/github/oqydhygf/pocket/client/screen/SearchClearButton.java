package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.client.input.MouseButtonEvent;
import org.jspecify.annotations.Nullable;

/**
 * A keyboard-accessible clear action that stays anchored beside its search box and enables itself
 * whenever the search box is non-empty.
 */
final class SearchClearButton extends PocketButton {
    private final EditBox search;

    SearchClearButton(EditBox search) {
        super(
                search.getRight() + 4,
                search.getY(),
                20,
                PocketStyle.CONTROL_HEIGHT,
                UiText.component("×"),
                button -> {
                    search.setValue("");
                    Minecraft client = Minecraft.getInstance();
                    var screen = client.gui.screen();
                    client.schedule(
                            () -> {
                                if (client.gui.screen() == screen) screen.setFocused(search);
                            });
                },
                narration -> UiText.component("Clear search"));
        this.search = search;
        kind(Kind.QUIET);
        setTooltip(Tooltip.create(UiText.component("Clear search")));
        sync();
    }

    // Derive the position from the search box so layout reads are correct even before the first
    // frame re-syncs after the box is resized.
    @Override
    public int getX() {
        return search.getRight() + 4;
    }

    @Override
    public int getY() {
        return search.getY();
    }

    private void sync() {
        setX(search.getRight() + 4);
        setY(search.getY());
        active = !search.getValue().isEmpty();
    }

    @Override
    public boolean isMouseOver(double mouseX, double mouseY) {
        sync();
        return super.isMouseOver(mouseX, mouseY);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        sync();
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public @Nullable ComponentPath nextFocusPath(FocusNavigationEvent event) {
        sync();
        return super.nextFocusPath(event);
    }

    @Override
    protected void extractContents(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        sync();
        super.extractContents(graphics, mouseX, mouseY, delta);
    }
}
