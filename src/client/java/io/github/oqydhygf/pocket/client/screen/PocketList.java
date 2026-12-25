package io.github.oqydhygf.pocket.client.screen;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** Scrollable, keyboard-accessible list of rows shared across the mod's screens. */
final class PocketList extends StyledList<PocketList.Row> {
    /** Row insets include space for the scrollbar on the right. */
    static final int ROW_INSETS = 17;

    private boolean framed = true;

    /** For lists that sit inside a panel the screen already draws. */
    PocketList unframed() {
        framed = false;
        return this;
    }

    @Override
    protected void extractListBackground(GuiGraphicsExtractor graphics) {
        if (framed) PocketStyle.panel(graphics, getX(), getY(), getWidth(), getHeight());
    }

    /** Rows scrolled half out stay inside the frame instead of drawing over its edge. */
    @Override
    protected void enableScissor(GuiGraphicsExtractor graphics) {
        if (!framed) {
            super.enableScissor(graphics);
            return;
        }
        graphics.enableScissor(
                Math.clamp(getX() + 1, 0, graphics.guiWidth()),
                Math.clamp(getY() + 1, 0, graphics.guiHeight()),
                Math.clamp(getRight() - 1, 0, graphics.guiWidth()),
                Math.clamp(getBottom() - 1, 0, graphics.guiHeight()));
    }

    PocketList(Minecraft client, int x, int y, int width, int height) {
        super(client, width, height, y, 28);
        updateSizeAndPosition(width, height, x, y);
    }

    void populate(List<Row> rows) {
        var focus = new ListFocus<>(this, Row::focusKey);
        clearEntries();
        rows.forEach(row -> addEntry(row, row.rowHeight));
        focus.restore(this, Row::focusKey);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        boolean handled = super.mouseClicked(event, doubleClick);
        ListFocus.repair(this, Row::focusKey);
        return handled;
    }

    @Override
    public int getRowLeft() {
        return getX() + 5;
    }

    @Override
    public int getRowWidth() {
        return getWidth() - ROW_INSETS;
    }

    @Override
    protected int scrollBarX() {
        return getRight() - 6;
    }

    /** Read-only wrapped paragraph row with narration. */
    static Row text(Font font, int width, Component text, int color) {
        var lines = font.split(text, Math.max(20, width));
        return new Row(
                        lines.size() * 11 + 6,
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {
                            for (int i = 0; i < lines.size(); i++)
                                graphics.text(
                                        font,
                                        lines.get(i),
                                        row.getX(),
                                        row.getY() + 3 + i * 11,
                                        color,
                                        false);
                        })
                .withNarration(text);
    }

    /** A section header row with a horizontal divider and narration. */
    static Row section(Font font, Component title) {
        return new Row(
                        20,
                        (row, graphics, mouseX, mouseY, hovered, delta) ->
                                PocketStyle.section(
                                        graphics,
                                        font,
                                        title.getString(),
                                        row.getX(),
                                        row.getY() + 7,
                                        row.getWidth()))
                .withNarration(title);
    }

    @FunctionalInterface
    interface Draw {
        void draw(
                Row row,
                GuiGraphicsExtractor graphics,
                int mouseX,
                int mouseY,
                boolean hovered,
                float delta);
    }

    @FunctionalInterface
    interface Layout {
        void position(Row row);
    }

    static final class Row extends WidgetRow<Row> {
        private final int rowHeight;
        private List<? extends AbstractWidget> widgets;
        private ReadableText reading;
        private final Draw draw;
        private final Layout layout;
        private Object stableKey;

        Row(int height, List<? extends AbstractWidget> widgets, Layout layout, Draw draw) {
            rowHeight = height;
            this.widgets = widgets;
            this.layout = layout;
            this.draw = draw;
        }

        Row(int height, List<? extends AbstractWidget> widgets, Layout layout) {
            this(height, widgets, layout, (row, graphics, mouseX, mouseY, hovered, delta) -> {});
        }

        Row(int height, Draw draw) {
            this(height, List.of(), row -> {}, draw);
        }

        Row withFocusKey(Object key) {
            stableKey = key;
            return this;
        }

        Row withNarration(Component text) {
            if (!widgets.isEmpty())
                throw new IllegalStateException("Reading rows must not contain controls");
            reading = new ReadableText(text);
            widgets = List.of(reading);
            stableKey = text.getString();
            return this;
        }

        Object focusKey() {
            return stableKey;
        }

        int height() {
            return rowHeight;
        }

        @Override
        protected void position() {
            layout.position(this);
            if (reading != null)
                reading.setRectangle(
                        getContentWidth(), getContentHeight(), getContentX(), getContentY());
        }

        @Override
        public void extractContent(
                GuiGraphicsExtractor graphics,
                int mouseX,
                int mouseY,
                boolean hovered,
                float delta) {
            position();
            draw.draw(this, graphics, mouseX, mouseY, hovered, delta);
            widgets.forEach(widget -> widget.extractRenderState(graphics, mouseX, mouseY, delta));
        }

        @Override
        protected List<? extends AbstractWidget> widgets() {
            return widgets;
        }
    }
}
