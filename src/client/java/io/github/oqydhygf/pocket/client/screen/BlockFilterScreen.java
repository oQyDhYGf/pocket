package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.EncyclopediaStyle.GROUPS;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.AMBER;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.GREEN;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.RED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.encyclopedia.BlockMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.MetricValue;
import io.github.oqydhygf.pocket.client.encyclopedia.PropertyFilter;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Inline filters add columns as the available GUI width grows. */
public final class BlockFilterScreen extends Screen {
    private final BlockEncyclopediaScreen parent;
    private final EnumMap<BlockMetric, PropertyFilter> filters;
    private final Consumer<BlockMetric> sort;
    private final boolean sortOnly;
    private PocketList list;
    private String query = "";
    private final Map<BlockMetric, PropertyFilter> initialFilters;
    private double scroll;
    private String group = UiText.mark("All");
    private int left, panelWidth;
    private final Map<EditBox, Supplier<String>> errors = new LinkedHashMap<>();

    private record BoundKey(BlockMetric metric, boolean lower) {}

    private final Map<BoundKey, String> numberDrafts = new LinkedHashMap<>();
    private ReadableText feedback;
    private List<FormattedCharSequence> feedbackLines = List.of();

    BlockFilterScreen(
            BlockEncyclopediaScreen parent,
            EnumMap<BlockMetric, PropertyFilter> filters,
            Consumer<BlockMetric> sort) {
        this(parent, filters, sort, false);
    }

    BlockFilterScreen(
            BlockEncyclopediaScreen parent,
            EnumMap<BlockMetric, PropertyFilter> filters,
            Consumer<BlockMetric> sort,
            boolean sortOnly) {
        super(UiText.component(sortOnly ? "Sort blocks" : "Block filters"));
        this.parent = parent;
        this.filters = filters;
        this.sort = sort;
        this.sortOnly = sortOnly;
        initialFilters = Map.copyOf(filters);
    }

    @Override
    protected void init() {
        if (list != null) scroll = list.scrollAmount();
        panelWidth = Math.min(width - 20, 1100);
        left = (width - panelWidth) / 2;
        EditBox search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                left + 9,
                                38,
                                panelWidth - 150,
                                CONTROL_HEIGHT,
                                UiText.component("Search metrics")));
        search.setHint(UiText.component("Search metrics…"));
        search.setValue(query);
        search.setResponder(
                value -> {
                    query = value;
                    scroll = 0;
                    populate();
                });
        addRenderableWidget(new SearchClearButton(search));
        List<String> groups = new ArrayList<>(List.of("All"));
        groups.addAll(GROUPS);
        addRenderableWidget(
                CategoryDropdownScreen.button(
                        this,
                        "Metric category",
                        groups,
                        group,
                        value -> {
                            if (!group.equals(value)) {
                                group = value;
                                scroll = 0;
                                populate();
                            }
                        },
                        left + panelWidth - 111,
                        38,
                        103));
        list =
                addRenderableWidget(
                        new PocketList(
                                minecraft,
                                left + 8,
                                72,
                                panelWidth - 16,
                                Math.max(28, height - 109)));
        addRenderableWidget(
                PocketStyle.button(UiText.component("Done"), button -> onClose())
                        .bounds(left + panelWidth - 80, height - 31, 72, CONTROL_HEIGHT)
                        .build());
        addRenderableWidget(
                PocketStyle.button(
                                UiText.component(sortOnly ? "Name" : "Clear all"),
                                button -> {
                                    if (sortOnly) {
                                        sort.accept(null);
                                        onClose();
                                    } else {
                                        filters.clear();
                                        numberDrafts.clear();
                                        populate();
                                    }
                                })
                        .bounds(left + 8, height - 31, 64, CONTROL_HEIGHT)
                        .build());
        feedback = addRenderableWidget(new ReadableText(UiText.component("")));
        feedback.setRectangle(panelWidth - 16, 22, left + 8, height - 62);
        populate();
    }

    private void populate() {
        if (list == null) return;
        errors.clear();
        updateFeedback();
        int columns = Math.max(1, (list.getRowWidth() + 6) / 246);
        int cellWidth = (list.getRowWidth() - (columns - 1) * 6) / columns;
        List<PocketList.Row> rows = new ArrayList<>();
        for (String category : GROUPS) {
            if (!group.equals("All") && !group.equals(category)) continue;
            List<BlockMetric> metrics =
                    Arrays.stream(BlockMetric.values())
                            .filter(metric -> metric.group().equals(category))
                            .filter(
                                    metric ->
                                            PocketSearch.matches(
                                                    query, metric.label() + " " + metric.group()))
                            .toList();
            if (metrics.isEmpty()) continue;
            rows.add(EncyclopediaRows.heading(font, category));
            for (int i = 0; i < metrics.size(); i += columns) {
                List<Cell> cells = new ArrayList<>();
                for (int c = i; c < Math.min(i + columns, metrics.size()); c++)
                    cells.add(new Cell(metrics.get(c)));
                int rowHeight =
                        cells.stream().mapToInt(cell -> cell.height(cellWidth)).max().orElse(28);
                List<AbstractWidget> widgets =
                        cells.stream().flatMap(cell -> cell.widgets.stream()).toList();
                rows.add(
                        new PocketList.Row(
                                        rowHeight,
                                        widgets,
                                        row -> {
                                            int w =
                                                    (row.getContentWidth() - (columns - 1) * 6)
                                                            / columns;
                                            for (int c = 0; c < cells.size(); c++)
                                                cells.get(c)
                                                        .position(
                                                                row.getContentX() + c * (w + 6),
                                                                row.getContentY(),
                                                                w,
                                                                rowHeight);
                                        },
                                        (row, graphics, mouseX, mouseY, hovered, delta) -> {
                                            cells.forEach(
                                                    cell ->
                                                            cell.draw(
                                                                    graphics, mouseX, mouseY,
                                                                    hovered));
                                        })
                                .withFocusKey(cells.stream().map(cell -> cell.metric).toList()));
            }
        }
        list.populate(rows);
        list.setScrollAmount(scroll);
        updateFeedback();
    }

    private final class Cell {
        private final BlockMetric metric;
        private final List<AbstractWidget> widgets = new ArrayList<>();
        private int x, y, width, height;

        Cell(BlockMetric metric) {
            this.metric = metric;
            if (sortOnly) {
                widgets.add(
                        PocketStyle.button(
                                        Component.literal(metric.label()),
                                        button -> {
                                            sort.accept(metric);
                                            onClose();
                                        })
                                .bounds(0, 0, 100, CONTROL_HEIGHT)
                                .tooltip(
                                        Tooltip.create(
                                                UiText.component(
                                                        metric.description()
                                                                + "\n"
                                                                + UiText.text(
                                                                        "Uses the lower end of ranged values."))))
                                .build());
            } else if (metric.binary()) {
                PropertyFilter filter = filters.getOrDefault(metric, PropertyFilter.any());
                widgets.add(
                        PocketStyle.button(
                                        flagLabel(filter.flag()),
                                        button -> {
                                            PropertyFilter current =
                                                    filters.getOrDefault(
                                                            metric, PropertyFilter.any());
                                            Boolean next =
                                                    current.flag() == null
                                                            ? Boolean.TRUE
                                                            : current.flag() ? Boolean.FALSE : null;
                                            filters.put(
                                                    metric, new PropertyFilter(next, null, null));
                                            button.setMessage(flagLabel(next));
                                        })
                                .bounds(0, 0, 49, CONTROL_HEIGHT)
                                .tooltip(
                                        Tooltip.create(
                                                UiText.component(
                                                        metric.description()
                                                                + "\n"
                                                                + UiText.text("Any > Yes > No"))))
                                .build());
            } else {
                PropertyFilter filter = filters.getOrDefault(metric, PropertyFilter.any());
                widgets.add(numberField(metric, true, filter.min()));
                widgets.add(numberField(metric, false, filter.max()));
            }
        }

        int labelWidth(int w) {
            return Math.max(40, w - (metric.binary() ? 61 : 109));
        }

        int height(int w) {
            // Range bounds name themselves inside their fields, so every row is one height.
            return sortOnly
                    ? 28
                    : Math.max(
                            28,
                            font.split(Component.literal(metric.label()), labelWidth(w)).size() * 9
                                    + 10);
        }

        void position(int x, int y, int width, int height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            int controlY = y + (height - CONTROL_HEIGHT) / 2;
            if (sortOnly) {
                widgets.getFirst().setX(x);
                widgets.getFirst().setY(controlY);
                widgets.getFirst().setWidth(width);
            } else if (metric.binary()) {
                widgets.getFirst().setX(x + width - 53);
                widgets.getFirst().setY(controlY);
            } else {
                // Two bounds with a dash between them, ending where flag buttons end.
                for (int i = 0; i < 2; i++) {
                    widgets.get(i).setX(x + width - 103 + i * 54);
                    widgets.get(i).setY(controlY);
                    widgets.get(i).setWidth(45);
                }
            }
        }

        /** {@code rowHovered} is false where the list clips the row away. */
        void draw(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean rowHovered) {
            if (sortOnly) return;
            boolean hovered =
                    rowHovered
                            && mouseX >= x
                            && mouseX < x + width
                            && mouseY >= y
                            && mouseY < y + height;
            PocketStyle.row(graphics, x, y, width, height - 1, hovered, false);
            if (filters.getOrDefault(metric, PropertyFilter.any()).active())
                graphics.fill(x, y, x + 2, y + height - 1, AMBER);
            var label = font.split(Component.literal(metric.label()), labelWidth(width));
            int textY = y + (height - label.size() * 9) / 2;
            for (var line : label) {
                graphics.text(font, line, x + 5, textY, TEXT);
                textY += 9;
            }
            if (!metric.binary())
                graphics.centeredText(
                        font,
                        "–",
                        widgets.getFirst().getRight() + 4,
                        widgets.getFirst().getY() + 5,
                        MUTED);
            if (hovered
                    && widgets.stream().noneMatch(widget -> widget.isMouseOver(mouseX, mouseY))) {
                graphics.setTooltipForNextFrame(
                        font,
                        font.split(
                                UiText.component(metric.description()),
                                Math.min(320, BlockFilterScreen.this.width - 24)),
                        mouseX,
                        mouseY);
            }
        }
    }

    private EditBox numberField(BlockMetric metric, boolean lower, Double initial) {
        BoundKey key = new BoundKey(metric, lower);
        EditBox field =
                new PocketEditBox(
                        font,
                        0,
                        0,
                        47,
                        CONTROL_HEIGHT,
                        UiText.component(lower ? "%s minimum" : "%s maximum", metric.label()));
        field.setMaxLength(24);
        field.setHint(UiText.component(lower ? "Min" : "Max"));
        field.setValue(
                numberDrafts.getOrDefault(key, initial == null ? "" : MetricValue.format(initial)));
        field.setTooltip(
                Tooltip.create(
                        UiText.component(
                                metric.description()
                                        + "\n"
                                        + UiText.text(
                                                lower
                                                        ? "Inclusive minimum; blank means any."
                                                        : "Inclusive maximum; blank means any."))));
        Consumer<String> validate =
                text -> {
                    try {
                        Double value = text.isBlank() ? null : Double.valueOf(text.strip());
                        if (value != null && !Double.isFinite(value))
                            throw new NumberFormatException();
                        PropertyFilter old = filters.getOrDefault(metric, PropertyFilter.any());
                        Double min = lower ? value : old.min(), max = lower ? old.max() : value;
                        if (min != null && max != null && min > max)
                            throw new NumberFormatException();
                        filters.put(metric, new PropertyFilter(null, min, max));
                        numberDrafts.remove(key);
                        field.setTextColor(TEXT);
                        errors.remove(field);
                        updateFeedback();
                    } catch (NumberFormatException exception) {
                        numberDrafts.put(key, text);
                        field.setTextColor(RED);
                        String reason;
                        try {
                            double parsed = Double.parseDouble(text.strip());
                            reason =
                                    Double.isFinite(parsed)
                                            ? UiText.text("Minimum must be ≤ maximum.")
                                            : UiText.text("Enter a finite number.");
                        } catch (NumberFormatException invalid) {
                            reason = UiText.text("Enter a number, or leave blank.");
                        }
                        String explanation = reason;
                        errors.put(
                                field,
                                () -> {
                                    var applied =
                                            filters.getOrDefault(metric, PropertyFilter.any());
                                    return metric.label()
                                            + ": "
                                            + explanation
                                            + " "
                                            + UiText.format(
                                                    "Using min %s, max %s.",
                                                    applied.min() == null
                                                            ? UiText.text("Any")
                                                            : MetricValue.format(applied.min()),
                                                    applied.max() == null
                                                            ? UiText.text("Any")
                                                            : MetricValue.format(applied.max()));
                                });
                        updateFeedback();
                    }
                };
        field.setResponder(validate);
        if (numberDrafts.containsKey(key)) validate.accept(field.getValue());
        return field;
    }

    private String validationMessage() {
        return errors.entrySet().stream()
                .filter(entry -> entry.getKey().isFocused())
                .map(entry -> entry.getValue().get())
                .findFirst()
                .orElseGet(
                        () -> errors.values().stream().findFirst().map(Supplier::get).orElse(""));
    }

    /**
     * Shows the focused field's error (or the first one) under the list. Runs on input and filter
     * changes, since focus decides which error shows.
     */
    private void updateFeedback() {
        if (feedback == null || list == null) return;
        String message = validationMessage();
        // The message is already translated.
        feedbackLines = font.split(Component.literal(message), panelWidth - 16);
        feedback.visible = !message.isEmpty();
        feedback.setMessage(Component.literal(message));
        int errorHeight = message.isEmpty() ? 0 : feedbackLines.size() * 9 + 8;
        feedback.setRectangle(
                panelWidth - 16, Math.max(1, errorHeight), left + 8, height - 39 - errorHeight);
        list.updateSizeAndPosition(
                panelWidth - 16,
                Math.max(28, height - (errorHeight == 0 ? 109 : 115 + errorHeight)),
                left + 8,
                72);
    }

    private static Component flagLabel(Boolean flag) {
        return UiText.component(flag == null ? "Any" : flag ? "Yes" : "No")
                .withStyle(
                        style ->
                                style.withColor(
                                        (flag == null ? TEXT : flag ? GREEN : RED) & 0xFFFFFF));
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        PocketStyle.title(graphics, font, getTitle(), left, 6, panelWidth);
        if (!sortOnly) {
            long active = filters.values().stream().filter(PropertyFilter::active).count();
            graphics.text(
                    font, UiText.format("%s active", active), left + 81, height - 24, MUTED, false);
        }
        int errorY = feedback.getY() + 2;
        for (var line : feedbackLines) {
            graphics.text(font, line, left + 8, errorY, RED);
            errorY += 9;
        }
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        if (list.children().isEmpty())
            graphics.centeredText(
                    font, UiText.text("No matching metrics"), left + panelWidth / 2, 87, MUTED);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        boolean handled = super.mouseClicked(event, doubleClick);
        updateFeedback();
        return handled;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        boolean handled = super.keyPressed(event);
        updateFeedback();
        return handled;
    }

    @Override
    public void removed() {
        if (list != null) scroll = list.scrollAmount();
    }

    @Override
    public void onClose() {
        if (!sortOnly && !initialFilters.equals(filters)) parent.filtersChanged();
        minecraft.gui.setScreen(parent);
    }
}
