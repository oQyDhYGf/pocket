package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.GREEN;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.RED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.client.encyclopedia.PropertyFilter;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * Filter and column settings for one property. The explanation sits behind the title's info icon so
 * the controls stay focused; sorting lives on the column headers. Every change applies at once, and
 * the match count follows in the footer while the encyclopedia keeps searching underneath.
 */
final class PropertyEditorScreen<R> extends ModalOverlayScreen {
    private final EncyclopediaScreen<R> encyclopedia;
    private final EncyclopediaProperty<?> property;
    private String minText, maxText;
    private String error = "";
    private EditBox minField, maxField;
    private int labelX, filterY, columnY, columnDividerY, footerDividerY, fieldX, fieldWidth;
    private int positionX;
    private int titleEndX;
    private int countX, countY, countWidth;
    private Button clearButton;
    private ReadableText feedback;
    private ReadableText countFeedback;

    /** Choice rows shown at once; longer lists, such as map colors, scroll. */
    private static final int MAX_CHOICE_ROWS = 5;

    /** Choice rows that fit this window, at most {@link #MAX_CHOICE_ROWS}. */
    private int choiceRows = MAX_CHOICE_ROWS;

    /** Choice columns shown side by side (wider for long lists like map colors). */
    private int choiceColumns = 2;

    private String optionQuery = "";

    /** Keeps focus on the column arrow button after rebuilding for a move. */
    private String restoreFocus;

    PropertyEditorScreen(EncyclopediaScreen<R> encyclopedia, EncyclopediaProperty<?> property) {
        super(encyclopedia, Component.literal(property.label()));
        this.encyclopedia = encyclopedia;
        this.property = property;
        PropertyFilter filter = encyclopedia.filter(property);
        minText = filter.min() == null ? "" : EncyclopediaScreen.number(property, filter.min());
        maxText = filter.max() == null ? "" : EncyclopediaScreen.number(property, filter.max());
    }

    private PropertyFilter current() {
        return encyclopedia.filter(property);
    }

    private void apply(PropertyFilter filter) {
        encyclopedia.setFilter(property, filter);
        updateClear();
        updateCount();
    }

    private String descriptionTooltip() {
        String description = property.description();
        String unit = EncyclopediaScreen.unitSuffix(property).strip();
        return EncyclopediaStyle.tooltipText(
                description, unit.isEmpty() ? "" : UiText.format("In %s.", unit));
    }

    private int choiceRowCount() {
        return (property.options().size() + choiceColumns - 1) / choiceColumns;
    }

    private boolean choicesScroll() {
        return choiceRowCount() > choiceRows;
    }

    /** Extra spacing below choice buttons before "Hide these instead". */
    private int hideGap() {
        return property.kind() == EncyclopediaProperty.Kind.CHOICE ? 3 : 0;
    }

    /** Row pitch inside a scrolling choice list (18 px buttons + 2 px gap). */
    private static final int LIST_STEP = CONTROL_HEIGHT + 2;

    /** Height of the scrolling choice box, fitting exact whole rows inside the panel frame. */
    private int choiceListHeight() {
        // ContainerObjectSelectionList starts row 0 at y + 4 and adds 2 px breathing room below.
        return choiceRows * LIST_STEP + 6;
    }

    /** Height of the filter area, including search/hide/error rows. */
    private int filterAreaHeight(int step, boolean tight) {
        int listTopGap = tight ? 2 : 4;
        return switch (property.kind()) {
            case FLAG -> step;
            // Min/Max, reserved 1-line validation error row, then "Hide these instead".
            case NUMBER -> step + 14 + step;
            case CHOICE ->
                    choicesScroll()
                            // Option search row, scrolling grid, gap, then "Hide these instead".
                            ? step
                                    + choiceListHeight()
                                    + listTopGap
                                    + (tight ? 1 : hideGap())
                                    + CONTROL_HEIGHT
                                    + 2
                            : choiceRowCount() * step + hideGap() + CONTROL_HEIGHT + 2;
        };
    }

    @Override
    protected void init() {
        int labelOffset =
                8
                        + List.of("Filter", "Column").stream()
                                .mapToInt(label -> font.width(UiText.component(label)))
                                .max()
                                .orElse(0);
        boolean wideChoices =
                property.kind() == EncyclopediaProperty.Kind.CHOICE
                        && property.options().size() > 8;
        int panel = Math.min(width - 20, wideChoices ? 520 : 300);
        int estimatedInner = panel - 24 - labelOffset;
        if (wideChoices) {
            int widestOption =
                    property.options().stream()
                            .mapToInt(option -> font.width(UiText.component(option)))
                            .max()
                            .orElse(60);
            int minOptionWidth = Math.clamp(widestOption + 14, 72, 136);
            choiceColumns =
                    Math.clamp(
                            (estimatedInner - PocketList.ROW_INSETS + 4) / (minOptionWidth + 4),
                            2,
                            4);
        } else {
            choiceColumns = 2;
        }
        boolean tight = this.height < 210;
        int step = tight ? CONTROL_HEIGHT + 2 : CONTROL_HEIGHT + 4;
        int topY = tight ? 25 : 30;
        int dividerGap = tight ? 5 : 8;
        int footerPad = tight ? 4 : 8;
        int fixed =
                topY
                        + dividerGap
                        + step
                        + dividerGap
                        + CONTROL_HEIGHT
                        + footerPad
                        + (tight ? 2 : 4);
        int nonScrollingChoiceRows = choiceRowCount();
        int nonScrollingHeight =
                fixed + nonScrollingChoiceRows * step + hideGap() + CONTROL_HEIGHT + 2;
        boolean needsScroll =
                property.kind() == EncyclopediaProperty.Kind.CHOICE
                        && (nonScrollingChoiceRows > MAX_CHOICE_ROWS
                                || nonScrollingHeight > this.height - 12);
        int listOverhead =
                step + 6 + (tight ? 2 : 4) + (tight ? 1 : hideGap()) + CONTROL_HEIGHT + 2;
        choiceRows =
                needsScroll
                        ? Math.clamp(
                                (this.height - 12 - fixed - listOverhead) / LIST_STEP,
                                2,
                                MAX_CHOICE_ROWS)
                        : Math.max(2, nonScrollingChoiceRows);
        int panelHeight = fixed + filterAreaHeight(step, tight);
        layoutPanel(panel, Math.min(this.height - 12, panelHeight));

        // Labels sit in a column on the left; every control starts at the same edge.
        labelX = panelX + 12;
        int x = labelX + labelOffset;
        int inner = panelX + panelWidth - 12 - x;

        String info = descriptionTooltip();
        int maxTitleWidth = panelWidth - 28 - (info.isEmpty() ? 0 : 18);
        String shownTitle = PocketStyle.fit(font, title.getString(), Math.max(8, maxTitleWidth));
        titleEndX = panelX + 12 + font.width(shownTitle);
        if (!info.isEmpty()) {
            Button infoButton =
                    addRenderableWidget(
                            PocketStyle.button(
                                            Component.literal("?"),
                                            ignored ->
                                                    InfoPopupScreen.open(
                                                            this, property.label(), info))
                                    .quiet()
                                    .bounds(titleEndX + 4, panelY + 6, 14, 14)
                                    .tooltip(Tooltip.create(Component.literal(info)))
                                    .createNarration(
                                            ignored ->
                                                    Component.literal(
                                                            UiText.format(
                                                                            "%s description",
                                                                            property.label())
                                                                    + ". "
                                                                    + info))
                                    .build());
            infoButton.setY(panelY + 6);
        }

        int y = panelY + topY;
        filterY = y;
        AbstractWidget defaultFocus = null;

        switch (property.kind()) {
            case FLAG -> {
                // Any, Yes, No: clearing the filter is a choice like the others.
                Boolean[] values = {null, true, false};
                String[] labels = {"Any", "Yes", "No"};
                int segment = (inner + 2) / 3;
                for (int i = 0; i < 3; i++) {
                    Boolean value = values[i];
                    Button button =
                            addRenderableWidget(
                                    PocketStyle.button(
                                                    UiText.component(labels[i]),
                                                    ignored ->
                                                            apply(
                                                                    value == null
                                                                            ? PropertyFilter.any()
                                                                            : new PropertyFilter(
                                                                                    value, null,
                                                                                    null)))
                                            .segment()
                                            .bounds(
                                                    x + i * (segment - 1),
                                                    y,
                                                    i == 2 ? inner - 2 * (segment - 1) : segment,
                                                    CONTROL_HEIGHT)
                                            .build());
                    PocketStyle.selected(button, () -> Objects.equals(value, current().flag()));
                    if (Objects.equals(value, current().flag())) defaultFocus = button;
                }
                y += step;
            }
            case NUMBER -> {
                int unit = unitWidth();
                fieldWidth = (inner - 14 - unit) / 2;
                fieldX = x;
                EditBox minField = addRenderableWidget(numberField(x, y, fieldWidth, true));
                addRenderableWidget(numberField(x + fieldWidth + 14, y, fieldWidth, false));
                defaultFocus = minField;
                y += step;
                feedback = addRenderableWidget(new ReadableText(Component.empty()).alert());
                feedback.setRectangle(panelWidth - 24, 12, labelX, y);
                updateFeedback();
                y += 14;
                PocketCheckbox hide = hideBox();
                hide.setPosition(x - 4, y);
                clearButton = addClearButton(x + inner, y);
                y += step;
            }
            case CHOICE -> {
                var options = property.options();
                int cols = choiceColumns;
                int gridWidth = choicesScroll() ? inner - PocketList.ROW_INSETS : inner;
                int columnWidth = (gridWidth - (cols - 1) * 4) / cols;
                List<Button> buttons = new ArrayList<>();
                for (int i = 0; i < options.size(); i++) {
                    int option = i;
                    Button button =
                            PocketStyle.button(
                                            UiText.component(options.get(i)),
                                            ignored -> toggleChoice(option))
                                    .segment()
                                    .bounds(0, 0, columnWidth, CONTROL_HEIGHT)
                                    .build();
                    if (font.width(button.getMessage()) > columnWidth - 8)
                        button.setTooltip(Tooltip.create(button.getMessage()));
                    PocketStyle.selected(button, () -> current().choices().contains(option));
                    buttons.add(button);
                }
                if (!choicesScroll()) {
                    for (int i = 0; i < buttons.size(); i++) {
                        buttons.get(i)
                                .setPosition(
                                        x + (i % cols) * (columnWidth + 4), y + (i / cols) * step);
                        addRenderableWidget(buttons.get(i));
                    }
                    if (!buttons.isEmpty()) defaultFocus = buttons.getFirst();
                    y += choiceRowCount() * step;
                } else {
                    // Option search sits inside the choice area, clearly separated from "Filter".
                    EditBox find =
                            addRenderableWidget(
                                    new PocketEditBox(
                                            font,
                                            x,
                                            y,
                                            inner,
                                            CONTROL_HEIGHT,
                                            UiText.component("Find an option")));
                    find.setHint(UiText.component("Find an option…"));
                    find.setValue(optionQuery);
                    defaultFocus = find;
                    y += step;
                    // Align the frame with the search field and keep the scrollbar inside.
                    int listHeight = choiceListHeight();
                    PocketList list =
                            addRenderableWidget(new PocketList(minecraft, x, y, inner, listHeight));
                    Runnable fill =
                            () -> {
                                List<Button> shown = new ArrayList<>();
                                for (int i = 0; i < buttons.size(); i++)
                                    if (PocketSearch.matches(
                                            optionQuery, UiText.text(options.get(i))))
                                        shown.add(buttons.get(i));
                                List<PocketList.Row> listRows = new ArrayList<>();
                                for (int i = 0; i < shown.size(); i += cols) {
                                    var rowButtons =
                                            List.copyOf(
                                                    shown.subList(
                                                            i, Math.min(i + cols, shown.size())));
                                    listRows.add(
                                            new PocketList.Row(
                                                    LIST_STEP,
                                                    rowButtons,
                                                    row -> {
                                                        for (int j = 0; j < rowButtons.size(); j++)
                                                            rowButtons
                                                                    .get(j)
                                                                    .setPosition(
                                                                            row.getX()
                                                                                    + j
                                                                                            * (columnWidth
                                                                                                    + 4),
                                                                            row.getY());
                                                    },
                                                    (row,
                                                            graphics,
                                                            mouseX,
                                                            mouseY,
                                                            hovered,
                                                            delta) -> {}));
                                }
                                list.populate(listRows);
                                list.setScrollAmount(0);
                            };
                    find.setResponder(
                            value -> {
                                optionQuery = value;
                                fill.run();
                            });
                    fill.run();
                    y += listHeight + (tight ? 2 : 4);
                }
                y += choicesScroll() && tight ? 1 : hideGap();
                hideBox().setPosition(x - 4, y);
                clearButton = addClearButton(x + inner, y);
                y += CONTROL_HEIGHT + 2;
            }
        }
        updateClear();

        columnDividerY = y + (tight ? 1 : 2);
        y += dividerGap;
        columnY = y;
        boolean shownAsColumn = encyclopedia.isColumn(property);
        PocketCheckbox column =
                addRenderableWidget(
                        new PocketCheckbox(
                                UiText.component("Show"),
                                () -> encyclopedia.isColumn(property),
                                ignored -> {
                                    encyclopedia.showColumn(
                                            property, !encyclopedia.isColumn(property));
                                    rebuildWidgets();
                                }));
        column.setPosition(x - 4, y);

        var visibleOrder = encyclopedia.visibleColumns();
        int visibleIndex = visibleOrder.indexOf(property);
        Button right =
                addRenderableWidget(
                        PocketStyle.button(
                                        Component.literal("›"),
                                        ignored -> {
                                            restoreFocus = "next";
                                            encyclopedia.moveProperty(property, 1);
                                            rebuildWidgets();
                                        })
                                .bounds(x + inner - 19, y, 19, CONTROL_HEIGHT)
                                .tooltip(Tooltip.create(UiText.component("Move right")))
                                .createNarration(ignored -> UiText.component("Move right"))
                                .build());
        Button left =
                addRenderableWidget(
                        PocketStyle.button(
                                        Component.literal("‹"),
                                        ignored -> {
                                            restoreFocus = "prev";
                                            encyclopedia.moveProperty(property, -1);
                                            rebuildWidgets();
                                        })
                                .bounds(right.getX() - 20, y, 19, CONTROL_HEIGHT)
                                .tooltip(Tooltip.create(UiText.component("Move left")))
                                .createNarration(ignored -> UiText.component("Move left"))
                                .build());
        positionX = left.getX();
        left.active = shownAsColumn && visibleIndex > 0;
        right.active = shownAsColumn && visibleIndex >= 0 && visibleIndex < visibleOrder.size() - 1;

        int buttonsY = panelY + this.panelHeight - CONTROL_HEIGHT - footerPad;
        footerDividerY = buttonsY - (tight ? 4 : 8);
        Component removeLabel = UiText.component("Remove");
        int removeWidth = Math.max(54, font.width(removeLabel) + 14);
        Button remove =
                addRenderableWidget(
                        PocketStyle.button(
                                        removeLabel,
                                        ignored -> {
                                            encyclopedia.removeProperty(property);
                                            onClose();
                                        })
                                .danger()
                                .bounds(labelX, buttonsY, removeWidth, CONTROL_HEIGHT)
                                .build());
        Component replaceLabel = UiText.component("Replace…");
        int replaceWidth = Math.max(58, font.width(replaceLabel) + 14);
        Button replace =
                addRenderableWidget(
                        PocketStyle.button(
                                        replaceLabel,
                                        ignored ->
                                                minecraft.gui.setScreen(
                                                        new PropertyPickerScreen<>(
                                                                encyclopedia,
                                                                property,
                                                                replacement -> {
                                                                    encyclopedia.replaceProperty(
                                                                            property, replacement);
                                                                    encyclopedia.editProperty(
                                                                            replacement);
                                                                })))
                                .bounds(
                                        remove.getRight() + 4,
                                        buttonsY,
                                        replaceWidth,
                                        CONTROL_HEIGHT)
                                .build());
        Component doneLabel = UiText.component("Done");
        int doneWidth = Math.max(48, font.width(doneLabel) + 16);
        Button done =
                addRenderableWidget(
                        PocketStyle.button(doneLabel, ignored -> onClose())
                                .primary()
                                .bounds(
                                        panelX + panelWidth - 12 - doneWidth,
                                        buttonsY,
                                        doneWidth,
                                        CONTROL_HEIGHT)
                                .build());

        countX = replace.getRight() + 6;
        countY = buttonsY + 5;
        countWidth = Math.max(0, done.getX() - countX - 6);
        countFeedback = addRenderableWidget(new ReadableText(Component.empty()));
        countFeedback.setRectangle(countWidth, 12, countX, countY - 1);
        updateCount();

        if (restoreFocus != null) {
            String wanted = restoreFocus;
            restoreFocus = null;
            if (wanted.equals("prev")) setInitialFocus(left.active ? left : right);
            else setInitialFocus(right.active ? right : left);
        } else if (defaultFocus != null) setInitialFocus(defaultFocus);
    }

    /** "Hide these instead": keep the entries the filter would reject. */
    private PocketCheckbox hideBox() {
        return addRenderableWidget(
                new PocketCheckbox(
                        UiText.component("Hide these instead"),
                        () -> current().negated(),
                        ignored -> apply(current().withNegated(!current().negated()))));
    }

    private Button addClearButton(int rightEdge, int y) {
        Component label = UiText.component("Clear");
        int buttonWidth = Math.max(36, font.width(label) + 12);
        return addRenderableWidget(
                PocketStyle.button(
                                label,
                                ignored -> {
                                    minText = "";
                                    maxText = "";
                                    error = "";
                                    apply(PropertyFilter.any());
                                    rebuildWidgets();
                                })
                        .quiet()
                        .bounds(rightEdge - buttonWidth, y, buttonWidth, CONTROL_HEIGHT)
                        .tooltip(Tooltip.create(UiText.component("Clear this filter")))
                        .build());
    }

    private void updateClear() {
        if (clearButton == null) return;
        boolean hasFilter = current().active() || current().negated();
        clearButton.visible = hasFilter;
        clearButton.active = hasFilter;
    }

    private int unitWidth() {
        String unit = EncyclopediaScreen.unitSuffix(property).strip();
        return unit.isEmpty() ? 0 : font.width(unit) + 6;
    }

    private void toggleChoice(int index) {
        Set<Integer> choices = new HashSet<>(current().choices());
        if (!choices.remove(index)) choices.add(index);
        apply(PropertyFilter.choices(choices).withNegated(current().negated()));
    }

    private EditBox numberField(int x, int y, int width, boolean lower) {
        EditBox field =
                new PocketEditBox(
                        font,
                        x,
                        y,
                        width,
                        CONTROL_HEIGHT,
                        UiText.component(lower ? "%s minimum" : "%s maximum", property.label()));
        field.setMaxLength(24);
        field.setHint(UiText.component(lower ? "Min" : "Max"));
        field.setValue(lower ? minText : maxText);
        field.setResponder(
                text -> {
                    if (lower) minText = text;
                    else maxText = text;
                    parseRange();
                });
        if (lower) minField = field;
        else maxField = field;
        colorBounds();
        return field;
    }

    /** Shows which bound is wrong: the one that does not read as a number, or both. */
    private void colorBounds() {
        boolean minWrong = !readable(minText), maxWrong = !readable(maxText);
        boolean order = !error.isEmpty() && !minWrong && !maxWrong;
        if (minField != null) minField.setTextColor(minWrong || order ? RED : TEXT);
        if (maxField != null) maxField.setTextColor(maxWrong || order ? RED : TEXT);
    }

    private boolean readable(String text) {
        try {
            bound(text);
            return true;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    /** A bound as it is stored, or null for none. */
    private Double bound(String text) {
        Double value = parse(text);
        if (value == null) return null;
        double stored = EncyclopediaScreen.fromShown(property, value);
        if (!Double.isFinite(stored)) throw new NumberFormatException();
        return stored;
    }

    /**
     * Applies each bound that reads as a number on its own, keeping the last valid value of one
     * that does not, so a typo in one field never undoes the other.
     */
    private void parseRange() {
        PropertyFilter applied = current();
        Double min = applied.min(), max = applied.max();
        String problem = "";
        try {
            min = bound(minText);
        } catch (NumberFormatException exception) {
            problem = reason(minText);
        }
        try {
            max = bound(maxText);
        } catch (NumberFormatException exception) {
            problem = reason(maxText);
        }
        if (problem.isEmpty() && min != null && max != null && min > max)
            problem = UiText.text("Min is above max.");
        else if (!(min != null && max != null && min > max))
            apply(new PropertyFilter(null, min, max, Set.of(), applied.negated()));
        error = problem;
        colorBounds();
        updateFeedback();
    }

    private static String reason(String text) {
        return UiText.text(
                isNumber(text) ? "Enter a finite number." : "Enter a number or leave it blank.");
    }

    private static boolean isNumber(String text) {
        try {
            if (!text.isBlank()) Double.parseDouble(text.strip());
            return true;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    /** The error and the range still in use, read out as an alert under the range fields. */
    private void updateFeedback() {
        if (feedback == null) return;
        PropertyFilter applied = current();
        String message =
                error.isEmpty()
                        ? ""
                        : error
                                + " "
                                + UiText.format(
                                        "Using %s to %s.",
                                        applied.min() == null
                                                ? UiText.text("any")
                                                : EncyclopediaScreen.number(
                                                        property, applied.min()),
                                        applied.max() == null
                                                ? UiText.text("any")
                                                : EncyclopediaScreen.number(
                                                        property, applied.max()));
        feedback.setMessage(Component.literal(message));
        feedback.visible = !message.isEmpty();
    }

    private void updateCount() {
        if (countFeedback == null) return;
        boolean show = current().active() && countWidth >= 32;
        countFeedback.setMessage(
                show ? Component.literal(encyclopedia.countText()) : Component.empty());
        countFeedback.visible = show;
    }

    private static Double parse(String text) {
        if (text.isBlank()) return null;
        double value = Double.parseDouble(text.strip());
        if (!Double.isFinite(value)) throw new NumberFormatException();
        return value;
    }

    @Override
    public void tick() {
        encyclopedia.tick();
        updateCount();
    }

    @Override
    protected void drawPanelHeader(GuiGraphicsExtractor graphics) {
        int maxTitleWidth = panelWidth - 28 - (descriptionTooltip().isEmpty() ? 0 : 18);
        String shown = PocketStyle.fit(font, title.getString(), Math.max(8, maxTitleWidth));
        graphics.text(font, shown, panelX + 12, panelY + 9, TEXT, false);
        graphics.fill(
                panelX + 1, panelY + 22, panelX + panelWidth - 1, panelY + 23, PocketStyle.LINE);
    }

    @Override
    protected void drawPanelContent(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        // Hovering the title shows the same property explanation as the ? icon beside it.
        String info = descriptionTooltip();
        if (!info.isEmpty()
                && mouseX >= panelX + 12
                && mouseX < titleEndX
                && mouseY >= panelY + 4
                && mouseY < panelY + 20)
            EncyclopediaStyle.tooltip(graphics, font, mouseX, mouseY, info);

        graphics.text(font, UiText.text("Filter"), labelX, filterY + 5, TEXT, false);
        graphics.fill(
                panelX + 1,
                columnDividerY,
                panelX + panelWidth - 1,
                columnDividerY + 1,
                PocketStyle.LINE);
        graphics.text(font, UiText.text("Column"), labelX, columnY + 5, TEXT, false);
        String position = UiText.text("Position");
        graphics.text(
                font,
                position,
                positionX - 6 - font.width(position),
                columnY + 5,
                encyclopedia.isColumn(property) ? MUTED : PocketStyle.FAINT,
                false);
        if (property.kind() == EncyclopediaProperty.Kind.NUMBER) {
            graphics.centeredText(font, "–", fieldX + fieldWidth + 7, filterY + 5, MUTED);
            String unit = EncyclopediaScreen.unitSuffix(property).strip();
            if (!unit.isEmpty())
                graphics.text(
                        font, unit, fieldX + 2 * fieldWidth + 14 + 6, filterY + 5, MUTED, false);
            if (!error.isEmpty() && feedback != null)
                graphics.text(
                        font,
                        PocketStyle.fit(font, feedback.getMessage().getString(), panelWidth - 24),
                        labelX,
                        feedback.getY(),
                        RED,
                        false);
        }
        if (countFeedback != null && countFeedback.visible)
            graphics.text(
                    font,
                    PocketStyle.fit(font, countFeedback.getMessage().getString(), countWidth),
                    countX,
                    countY,
                    GREEN,
                    false);
        graphics.fill(
                panelX + 1,
                footerDividerY,
                panelX + panelWidth - 1,
                footerDividerY + 1,
                PocketStyle.LINE);
    }
}
