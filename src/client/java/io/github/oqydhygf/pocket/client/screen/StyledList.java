package io.github.oqydhygf.pocket.client.screen;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;

/**
 * Base scrollable list with the mod's flat background, no vanilla separators, and thin scrollbar.
 */
abstract class StyledList<E extends ContainerObjectSelectionList.Entry<E>>
        extends ContainerObjectSelectionList<E> {
    StyledList(Minecraft client, int width, int height, int y, int itemHeight) {
        super(client, width, height, y, itemHeight);
        centerListVertically = false;
    }

    @Override
    protected void extractListBackground(GuiGraphicsExtractor graphics) {}

    @Override
    protected void extractListSeparators(GuiGraphicsExtractor graphics) {}

    @Override
    protected void extractScrollbar(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (!scrollable()) return;
        PocketStyle.scrollbar(
                graphics,
                scrollBarX(),
                getY(),
                getHeight(),
                scrollBarY(),
                scrollerHeight(),
                isOverScrollbar(mouseX, mouseY));
    }
}
