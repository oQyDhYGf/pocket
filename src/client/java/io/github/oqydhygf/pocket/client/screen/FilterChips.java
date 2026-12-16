package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.encyclopedia.BlockMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.MetricValue;
import io.github.oqydhygf.pocket.client.encyclopedia.PropertyFilter;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;

/** Wrapped active filters in a bounded scroll panel so even many filters remain reachable. */
final class FilterChips extends StyledList<FilterChips.Row> {
    FilterChips(
            Minecraft client,
            int x,
            int width,
            int maxHeight,
            Map<BlockMetric, PropertyFilter> filters,
            Consumer<BlockMetric> remove) {
        super(client, width, 24, 64, 24);
        List<Row> rows = new ArrayList<>();
        List<Button> buttons = new ArrayList<>();
        int used = 0;
        for (var entry : filters.entrySet()) {
            if (!entry.getValue().active()) continue;
            BlockMetric metric = entry.getKey();
            String value = value(entry.getValue());
            String label = UiText.format("%s: %s ×", metric.label(), value);
            int buttonWidth = Math.min(width - 16, client.font.width(label) + 16);
            if (used > 0 && used + buttonWidth > width - 16) {
                rows.add(new Row(buttons));
                buttons = new ArrayList<>();
                used = 0;
            }
            Button button =
                    PocketStyle.button(
                                    UiText.component("%s: %s ×", metric.label(), value),
                                    ignored -> remove.accept(metric))
                            .bounds(0, 0, buttonWidth, PocketStyle.CONTROL_HEIGHT)
                            .tooltip(
                                    Tooltip.create(
                                            UiText.component(
                                                    "Remove %s filter: %s", metric.label(), value)))
                            .build();
            buttons.add(button);
            used += buttonWidth + 4;
        }
        if (!buttons.isEmpty()) rows.add(new Row(buttons));
        updateSizeAndPosition(
                width, Math.min(maxHeight, Math.max(32, rows.size() * 24 + 8)), x, 58);
        rows.forEach(this::addEntry);
    }

    private static String value(PropertyFilter filter) {
        if (filter.flag() != null) return UiText.text(filter.flag() ? "Yes" : "No");
        if (filter.min() == null) return "≤ " + MetricValue.format(filter.max());
        if (filter.max() == null) return "≥ " + MetricValue.format(filter.min());
        return filter.min().equals(filter.max())
                ? MetricValue.format(filter.min())
                : MetricValue.format(filter.min()) + "–" + MetricValue.format(filter.max());
    }

    @Override
    public int getRowLeft() {
        return getX() + 4;
    }

    @Override
    public int getRowWidth() {
        return getWidth() - 16;
    }

    @Override
    protected int scrollBarX() {
        return getRight() - 6;
    }

    static final class Row extends WidgetRow<Row> {
        private final List<Button> buttons;

        Row(List<Button> buttons) {
            this.buttons = List.copyOf(buttons);
        }

        @Override
        protected void position() {
            if (buttons == null) return;
            int x = getContentX();
            for (Button button : buttons) {
                button.setX(x);
                button.setY(getContentY() + 2);
                x += button.getWidth() + 4;
            }
        }

        @Override
        public void extractContent(
                GuiGraphicsExtractor graphics,
                int mouseX,
                int mouseY,
                boolean hovered,
                float delta) {
            position();
            buttons.forEach(button -> button.extractRenderState(graphics, mouseX, mouseY, delta));
        }

        @Override
        protected List<Button> widgets() {
            return buttons;
        }
    }
}
