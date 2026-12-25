package io.github.oqydhygf.pocket.client.screen;

import java.util.AbstractList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;

/** Keeps nested widgets positioned before rendering, input, and keyboard navigation. */
abstract class WidgetRow<E extends WidgetRow<E>> extends ContainerObjectSelectionList.Entry<E> {
    protected abstract void position();

    protected abstract List<? extends AbstractWidget> widgets();

    @Override
    public void extractContent(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
        position();
        for (var widget : widgets()) widget.extractRenderState(graphics, mouseX, mouseY, delta);
    }

    @Override
    public final void setX(int x) {
        super.setX(x);
        position();
    }

    @Override
    public final void setY(int y) {
        super.setY(y);
        position();
    }

    @Override
    public final void setWidth(int width) {
        super.setWidth(width);
        position();
    }

    @Override
    public final void setHeight(int height) {
        super.setHeight(height);
        position();
    }

    /**
     * Vanilla focus code asks {@code children().indexOf(getFocused())}, which is null while the row
     * holds list focus with none of its controls focused. Rows build their controls with {@code
     * List.of}, which throws on a null query, so this view answers -1 the way vanilla's lists do.
     */
    @Override
    public final List<? extends GuiEventListener> children() {
        List<? extends AbstractWidget> widgets = widgets();
        return new AbstractList<AbstractWidget>() {
            @Override
            public AbstractWidget get(int index) {
                return widgets.get(index);
            }

            @Override
            public int size() {
                return widgets.size();
            }
        };
    }

    @Override
    public final List<? extends NarratableEntry> narratables() {
        return widgets();
    }

    @Override
    public final void visitWidgets(Consumer<AbstractWidget> visitor) {
        widgets().forEach(visitor);
    }
}
