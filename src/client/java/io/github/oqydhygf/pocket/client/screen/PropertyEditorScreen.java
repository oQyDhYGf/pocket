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
import java.util.Locale;
import java.util.Set;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Everything one property does in the table: whether it is a column, where, whether the rows sort
 * by it, and its filter. Every change applies at once, and the match count follows, since the
 * encyclopedia keeps searching underneath.
 */
final class PropertyEditorScreen<R> extends ModalOverlayScreen {
    private final EncyclopediaScreen<R> encyclopedia;
    private final EncyclopediaProperty<?> property;
    private List<FormattedCharSequence> description = List.of();
    private String minText, maxText;
    private String error = "";
    private int positionX;
    private int labelX, filterY, countX, countY, columnY, sortY, dividerY, fieldX, fieldWidth;
    private ReadableText feedback;

    PropertyEditorScreen(EncyclopediaScreen<R> encyclopedia, EncyclopediaProperty<?> property) {
        super(encyclopedia, Component.literal(property.label()));
        this.encyclopedia = encyclopedia;
        this.property = property;
        PropertyFilter filter = encyclopedia.filter(property);
        minText = filter.min() == null ? "" : EncyclopediaScreen.number(property, filter.min());
        maxText = filter.max() == null ? "" : EncyclopediaScreen.number(property, filter.max());
    }

    /** Choice rows shown at once; longer lists, such as map colors, scroll. */
    private static final int MAX_CHOICE_ROWS = 5;

    /** Choice rows that fit this window, at most {@link #MAX_CHOICE_ROWS}. */
    private int choiceRows = MAX_CHOICE_ROWS;

    private String optionQuery = "";

    private PropertyFilter current() {
        return encyclopedia.filter(property);
    }

    private void apply(PropertyFilter filter) {
        encyclopedia.setFilter(property, filter);
    }

    /** Rows of filter controls, plus the "hide instead" box under a number range. */
    private int filterRows() {
        return switch (property.kind()) {
            case FLAG -> 1;
            case NUMBER -> 2;
            // A long list has a search row above it, with "Hide these" beside the search;
            // a short one ends with a row for "Hide these".
            case CHOICE ->
                    choicesScroll() ? 1 + choiceRows : (property.options().size() + 1) / 2 + 1;
        };
    }

    private boolean choicesScroll() {
        return (property.options().size() + 1) / 2 > choiceRows;
    }

    @Override
    protected void init() {
        int panel = Math.min(width - 20, 300);
        description =
                property.description().isEmpty()
                        ? List.of()
                        : font.split(Component.literal(property.description()), panel - 24);
        int step = CONTROL_HEIGHT + 4;
        // Everything but the filter rows; a long choice list gives up rows to fit the window.
        int fixed = 30 + description.size() * 10 + 10 + 14 + 2 * step + 8 + step + 4;
        // The extra row: a long list's search, with "Hide these" beside it.
        choiceRows = Math.clamp((this.height - 12 - fixed) / step - 1, 2, MAX_CHOICE_ROWS);
        int panelHeight =
                30
                        + description.size() * 10
                        + 10
                        + filterRows() * step
                        + 14
                        + 2 * step
                        + 8
                        + step
                        + 4;
        layoutPanel(panel, Math.min(this.height - 12, panelHeight));
        // Labels sit in a column on the left; every control starts at the same edge.
        labelX = panelX + 12;
        int x =
                labelX
                        + 8
                        + List.of("Filter", "Column", "Sort").stream()
                                .mapToInt(label -> font.width(UiText.component(label)))
                                .max()
                                .orElse(0);
        int inner = panelX + panelWidth - 12 - x;
        int y = panelY + 30 + description.size() * 10 + 10;

        filterY = y;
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
                    PocketStyle.selected(
                            button, () -> java.util.Objects.equals(value, current().flag()));
                }
                y += step;
            }
            case NUMBER -> {
                int unit = unitWidth();
                fieldWidth = (inner - 14 - unit) / 2;
                fieldX = x;
                addRenderableWidget(numberField(x, y, fieldWidth, true));
                addRenderableWidget(numberField(x + fieldWidth + 14, y, fieldWidth, false));
                y += step;
                PocketCheckbox hide =
                        addRenderableWidget(
                                new PocketCheckbox(
                                        UiText.component("Hide these instead"),
                                        () -> current().negated(),
                                        ignored ->
                                                apply(
                                                        current()
                                                                .withNegated(
                                                                        !current().negated()))));
                hide.setPosition(x - 4, y);
                y += step;
            }
            case CHOICE -> {
                var options = property.options();
                int columnWidth = (inner - 4) / 2;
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
                    PocketStyle.selected(button, () -> current().choices().contains(option));
                    buttons.add(button);
                }
                if (!choicesScroll()) {
                    for (int i = 0; i < buttons.size(); i++) {
                        buttons.get(i)
                                .setPosition(x + (i % 2) * (columnWidth + 4), y + (i / 2) * step);
                        addRenderableWidget(buttons.get(i));
                    }
                    y += (options.size() + 1) / 2 * step;
                } else {
                    // A search narrows long lists, such as the 62 map colors.
                    PocketCheckbox hideBeside = hideBox();
                    hideBeside.setPosition(x + inner - hideBeside.getWidth() + 4, y);
                    EditBox find =
                            addRenderableWidget(
                                    new PocketEditBox(
                                            font,
                                            x,
                                            y,
                                            inner - hideBeside.getWidth() - 2,
                                            CONTROL_HEIGHT,
                                            UiText.component("Find an option")));
                    find.setHint(UiText.component("Find an option…"));
                    find.setValue(optionQuery);
                    y += step;
                    // The list's rows start 5 pixels in and leave 17 for the scrollbar.
                    PocketList list =
                            addRenderableWidget(
                                    new PocketList(
                                            minecraft,
                                            x - 5,
                                            y,
                                            inner + 17,
                                            choiceRows * step - 4));
                    Runnable fill =
                            () -> {
                                List<Button> shown = new ArrayList<>();
                                for (int i = 0; i < buttons.size(); i++)
                                    if (PocketSearch.matches(
                                            optionQuery, UiText.text(options.get(i))))
                                        shown.add(buttons.get(i));
                                List<PocketList.Row> listRows = new ArrayList<>();
                                for (int i = 0; i < shown.size(); i += 2) {
                                    var pair =
                                            List.copyOf(
                                                    shown.subList(
                                                            i, Math.min(i + 2, shown.size())));
                                    listRows.add(
                                            new PocketList.Row(
                                                    step,
                                                    pair,
                                                    row -> {
                                                        for (int j = 0; j < pair.size(); j++)
                                                            pair.get(j)
                                                                    .setPosition(
                                                                            row.getContentX()
                                                                                    + j
                                                                                            * (columnWidth
                                                                                                    + 4),
                                                                            row.getContentY());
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
                    setInitialFocus(find);
                    y += choiceRows * step;
                }
                if (!choicesScroll()) {
                    hideBox().setPosition(x - 4, y);
                    y += step;
                }
            }
        }
        // The match count, or why the range is not applied.
        countY = y;
        countX = x;
        feedback = addRenderableWidget(new ReadableText(Component.literal(error)));
        feedback.setRectangle(panelWidth - 24, 12, labelX, countY);
        updateFeedback();
        y += 14;

        columnY = y;
        PocketCheckbox column =
                addRenderableWidget(
                        new PocketCheckbox(
                                UiText.component("Show"),
                                () -> encyclopedia.isColumn(property),
                                ignored ->
                                        encyclopedia.showColumn(
                                                property, !encyclopedia.isColumn(property))));
        column.setPosition(x - 4, y);
        var order = List.copyOf(encyclopedia.chosen.keySet());
        int index = order.indexOf(property);
        Button right =
                addRenderableWidget(
                        PocketStyle.button(
                                        Component.literal("›"),
                                        ignored -> {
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
                                            encyclopedia.moveProperty(property, -1);
                                            rebuildWidgets();
                                        })
                                .bounds(right.getX() - 20, y, 19, CONTROL_HEIGHT)
                                .tooltip(Tooltip.create(UiText.component("Move left")))
                                .createNarration(ignored -> UiText.component("Move left"))
                                .build());
        positionX = left.getX();
        left.active = index > 0;
        right.active = index >= 0 && index < order.size() - 1;
        y += step;

        sortY = y;
        for (int i = 0; i < 2; i++) {
            boolean descending = i == 1;
            String label = EncyclopediaScreen.direction(property, descending);
            Button sortButton =
                    addRenderableWidget(
                            PocketStyle.button(
                                            UiText.component(
                                                    label.substring(0, 1).toUpperCase(Locale.ROOT)
                                                            + label.substring(1)),
                                            ignored -> {
                                                boolean active =
                                                        encyclopedia.sort == property
                                                                && encyclopedia.descending
                                                                        == descending;
                                                // Choosing the active sort again goes back to
                                                // names.
                                                encyclopedia.setSort(
                                                        active ? null : property,
                                                        !active && descending);
                                            })
                                    .segment()
                                    .bounds(
                                            x + i * (inner / 2 - 1),
                                            y,
                                            inner / 2 + (i == 0 ? 0 : inner % 2 + 1),
                                            CONTROL_HEIGHT)
                                    .build());
            PocketStyle.selected(
                    sortButton,
                    () -> encyclopedia.sort == property && encyclopedia.descending == descending);
        }

        int buttonsY = panelY + this.panelHeight - CONTROL_HEIGHT - 8;
        dividerY = buttonsY - 8;
        Button remove =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("Remove"),
                                        ignored -> {
                                            encyclopedia.removeProperty(property);
                                            onClose();
                                        })
                                .bounds(labelX, buttonsY, 60, CONTROL_HEIGHT)
                                .build());
        addRenderableWidget(
                PocketStyle.button(
                                UiText.component("Replace…"),
                                ignored ->
                                        minecraft.gui.setScreen(
                                                new PropertyPickerScreen<>(
                                                        encyclopedia,
                                                        property,
                                                        replacement -> {
                                                            encyclopedia.replaceProperty(
                                                                    property, replacement);
                                                            encyclopedia.editProperty(replacement);
                                                        })))
                        .bounds(remove.getRight() + 4, buttonsY, 64, CONTROL_HEIGHT)
                        .build());
        addRenderableWidget(
                PocketStyle.button(UiText.component("Done"), ignored -> onClose())
                        .primary()
                        .bounds(panelX + panelWidth - 72, buttonsY, 60, CONTROL_HEIGHT)
                        .build());
        if (property.kind() == EncyclopediaProperty.Kind.NUMBER)
            setInitialFocus(
                    children().stream()
                            .filter(EditBox.class::isInstance)
                            .map(EditBox.class::cast)
                            .findFirst()
                            .orElseThrow());
    }

    /** "Hide these instead": keep the entries the filter would reject. */
    private PocketCheckbox hideBox() {
        return addRenderableWidget(
                new PocketCheckbox(
                        UiText.component(choicesScroll() ? "Hide these" : "Hide these instead"),
                        () -> current().negated(),
                        ignored -> apply(current().withNegated(!current().negated()))));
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
                    field.setTextColor(error.isEmpty() ? TEXT : RED);
                });
        return field;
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
            Double value = parse(minText);
            min = value == null ? null : EncyclopediaScreen.fromShown(property, value);
        } catch (NumberFormatException exception) {
            problem = reason(minText);
        }
        try {
            Double value = parse(maxText);
            max = value == null ? null : EncyclopediaScreen.fromShown(property, value);
        } catch (NumberFormatException exception) {
            problem = reason(maxText);
        }
        if (problem.isEmpty() && min != null && max != null && min > max)
            problem = UiText.text("Min is above max.");
        else if (!(min != null && max != null && min > max))
            apply(new PropertyFilter(null, min, max, Set.of(), applied.negated()));
        error = problem;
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

    /** The error and the range still in use, read out and drawn in place of the count. */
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

    private static Double parse(String text) {
        if (text.isBlank()) return null;
        double value = Double.parseDouble(text.strip());
        if (!Double.isFinite(value)) throw new NumberFormatException();
        return value;
    }

    @Override
    public void tick() {
        encyclopedia.tick();
    }

    @Override
    protected void drawPanelContent(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        int y = panelY + 30;
        for (var line : description) {
            graphics.text(font, line, labelX, y, MUTED, false);
            y += 10;
        }
        graphics.text(font, UiText.text("Filter"), labelX, filterY + 5, TEXT, false);
        graphics.text(font, UiText.text("Column"), labelX, columnY + 5, TEXT, false);
        // The arrows move the column, and its chip, among the others.
        String position = UiText.text("Position");
        graphics.text(
                font, position, positionX - 6 - font.width(position), columnY + 5, MUTED, false);
        graphics.text(font, UiText.text("Sort"), labelX, sortY + 5, TEXT, false);
        if (property.kind() == EncyclopediaProperty.Kind.NUMBER) {
            graphics.centeredText(font, "–", fieldX + fieldWidth + 7, filterY + 5, MUTED);
            String unit = EncyclopediaScreen.unitSuffix(property).strip();
            if (!unit.isEmpty())
                graphics.text(
                        font, unit, fieldX + 2 * fieldWidth + 14 + 6, filterY + 5, MUTED, false);
        }
        if (!error.isEmpty())
            graphics.text(
                    font,
                    PocketStyle.fit(font, feedback.getMessage().getString(), panelWidth - 24),
                    labelX,
                    countY,
                    RED,
                    false);
        else if (current().active())
            graphics.text(font, encyclopedia.countText(), countX, countY, GREEN, false);
        graphics.fill(
                panelX + 1, dividerY, panelX + panelWidth - 1, dividerY + 1, PocketStyle.LINE);
    }
}
