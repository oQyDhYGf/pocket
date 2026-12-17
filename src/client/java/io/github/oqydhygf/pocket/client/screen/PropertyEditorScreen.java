package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.GREEN;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.RED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.client.encyclopedia.PropertyFilter;
import io.github.oqydhygf.pocket.text.UiText;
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
    private int filterHeadingY, bodyY, countY, sortY, moveY, moveX;
    private ReadableText feedback;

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
    }

    private int bodyRows() {
        return switch (property.kind()) {
            case FLAG -> 1;
            case NUMBER -> 2;
            case CHOICE -> (property.options().size() + 1) / 2 + 1;
        };
    }

    @Override
    protected void init() {
        int panel = Math.min(width - 20, 300);
        description =
                property.description().isEmpty()
                        ? List.of()
                        : font.split(Component.literal(property.description()), panel - 24);
        int step = CONTROL_HEIGHT + 4;
        int panelHeight =
                30
                        + description.size() * 10
                        + 8
                        + 2 * step
                        + 16
                        + bodyRows() * step
                        + 24
                        + step
                        + 8;
        layoutPanel(panel, Math.min(this.height - 12, panelHeight));
        int x = panelX + 12, inner = panelWidth - 24;
        int y = panelY + 30 + description.size() * 10 + 8;

        // In the table: column, position and sort.
        boolean column = encyclopedia.isColumn(property);
        SwitchButton show =
                addRenderableWidget(
                        new SwitchButton(
                                UiText.component(column ? "On" : "Off"),
                                UiText.component("Show as a column"),
                                () -> encyclopedia.isColumn(property),
                                ignored -> {
                                    encyclopedia.showColumn(
                                            property, !encyclopedia.isColumn(property));
                                    rebuildWidgets();
                                }));
        show.setPosition(x, y);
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
        moveY = y;
        moveX = left.getX();
        left.active = index > 0;
        right.active = index >= 0 && index < order.size() - 1;
        y += step;
        sortY = y;
        int sortX = x + font.width(UiText.component("Sort")) + 8;
        int sortWidth = x + inner - sortX;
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
                                            sortX + i * (sortWidth / 2 - 1),
                                            y,
                                            sortWidth / 2 + (i == 0 ? 0 : sortWidth % 2),
                                            CONTROL_HEIGHT)
                                    .build());
            PocketStyle.selected(
                    sortButton,
                    () -> encyclopedia.sort == property && encyclopedia.descending == descending);
        }
        y += step;

        // The filter.
        filterHeadingY = y + 2;
        y += 16;
        bodyY = y;
        switch (property.kind()) {
            case FLAG -> {
                for (int i = 0; i < 2; i++) {
                    boolean value = i == 0;
                    Button button =
                            addRenderableWidget(
                                    PocketStyle.button(
                                                    UiText.component(value ? "Yes" : "No"),
                                                    ignored ->
                                                            apply(
                                                                    Boolean.valueOf(value)
                                                                                    .equals(
                                                                                            current()
                                                                                                    .flag())
                                                                            ? PropertyFilter.any()
                                                                            : new PropertyFilter(
                                                                                    value, null,
                                                                                    null)))
                                            .segment()
                                            .bounds(
                                                    x + i * (inner / 2 - 1),
                                                    y,
                                                    inner / 2,
                                                    CONTROL_HEIGHT)
                                            .build());
                    PocketStyle.selected(
                            button, () -> Boolean.valueOf(value).equals(current().flag()));
                }
                y += step;
            }
            case NUMBER -> {
                int field = (inner - 20) / 2;
                addRenderableWidget(numberField(x, y, field, true));
                addRenderableWidget(numberField(x + field + 20, y, field, false));
                y += step;
            }
            case CHOICE -> {
                var options = property.options();
                int columnWidth = (inner - 4) / 2;
                for (int i = 0; i < options.size(); i++) {
                    int option = i;
                    Button button =
                            addRenderableWidget(
                                    PocketStyle.button(
                                                    UiText.component(options.get(i)),
                                                    ignored -> toggleChoice(option))
                                            .toggle()
                                            .bounds(
                                                    x + (i % 2) * (columnWidth + 4),
                                                    y + (i / 2) * step,
                                                    columnWidth,
                                                    CONTROL_HEIGHT)
                                            .build());
                    PocketStyle.selected(button, () -> current().choices().contains(option));
                }
                y += (options.size() + 1) / 2 * step;
            }
        }
        if (property.kind() != EncyclopediaProperty.Kind.FLAG) {
            // A switch like the column one: off is the normal case, not an error.
            SwitchButton not =
                    addRenderableWidget(
                            new SwitchButton(
                                    UiText.component(current().negated() ? "On" : "Off"),
                                    UiText.component("Exclude these instead"),
                                    () -> current().negated(),
                                    ignored -> {
                                        apply(current().withNegated(!current().negated()));
                                        rebuildWidgets();
                                    }));
            not.setPosition(x, y);
            not.setTooltip(
                    Tooltip.create(UiText.component("Keep the entries this filter would reject.")));
            y += step;
        }
        countY = y + 2;
        // Errors are readable text, so screen readers hear them; the count is drawn.
        feedback = addRenderableWidget(new ReadableText(Component.literal(error)));
        feedback.setRectangle(inner, 20, x, countY);
        updateFeedback();

        int buttonsY = panelY + this.panelHeight - CONTROL_HEIGHT - 8;
        Button remove =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("Remove"),
                                        ignored -> {
                                            encyclopedia.removeProperty(property);
                                            onClose();
                                        })
                                .danger()
                                .bounds(x, buttonsY, 60, CONTROL_HEIGHT)
                                .tooltip(
                                        Tooltip.create(
                                                UiText.component(
                                                        "Take %s out of the table: its column, filter and sort.",
                                                        property.label())))
                                .build());
        addRenderableWidget(
                PocketStyle.button(
                                UiText.component("Replace…"),
                                ignored ->
                                        minecraft.gui.setScreen(
                                                new PropertyPickerScreen(
                                                        encyclopedia,
                                                        UiText.component(
                                                                "Replace %s", property.label()),
                                                        encyclopedia.properties(),
                                                        encyclopedia.chosen.keySet(),
                                                        replacement -> {
                                                            encyclopedia.replaceProperty(
                                                                    property, replacement);
                                                            encyclopedia.editProperty(replacement);
                                                        })))
                        .bounds(remove.getRight() + 4, buttonsY, 64, CONTROL_HEIGHT)
                        .tooltip(
                                Tooltip.create(
                                        UiText.component("Put another property in this place")))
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
        field.setTooltip(
                Tooltip.create(
                        UiText.component(
                                lower
                                        ? "Inclusive minimum; blank means any."
                                        : "Inclusive maximum; blank means any.")));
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
            problem = UiText.text("Minimum must be ≤ maximum.");
        else if (!(min != null && max != null && min > max))
            apply(new PropertyFilter(null, min, max, Set.of(), applied.negated()));
        error = problem;
        updateFeedback();
    }

    private static String reason(String text) {
        return UiText.text(
                isNumber(text) ? "Enter a finite number." : "Enter a number, or leave blank.");
    }

    private static boolean isNumber(String text) {
        try {
            if (!text.isBlank()) Double.parseDouble(text.strip());
            return true;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    /** The error and the range still in use, which stays until the input is valid. */
    private void updateFeedback() {
        if (feedback == null) return;
        PropertyFilter applied = current();
        String message =
                error.isEmpty()
                        ? ""
                        : error
                                + " "
                                + UiText.format(
                                        "Using min %s, max %s.",
                                        applied.min() == null
                                                ? UiText.text("Any")
                                                : EncyclopediaScreen.number(
                                                        property, applied.min()),
                                        applied.max() == null
                                                ? UiText.text("Any")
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
            graphics.text(font, line, panelX + 12, y, MUTED, false);
            y += 10;
        }
        graphics.text(font, UiText.text("Sort"), panelX + 12, sortY + 5, TEXT, false);
        var order = List.copyOf(encyclopedia.chosen.keySet());
        int position = order.indexOf(property);
        if (position >= 0 && order.size() > 1) {
            String place = UiText.format("Place %s of %s", position + 1, order.size());
            graphics.text(font, place, moveX - 6 - font.width(place), moveY + 5, MUTED, false);
        }
        String heading = UiText.text("Filter");
        String unit = EncyclopediaScreen.unitSuffix(property).strip();
        if (property.kind() == EncyclopediaProperty.Kind.NUMBER && !unit.isEmpty())
            heading = UiText.format("Filter, in %s", unit);
        PocketStyle.section(graphics, font, heading, panelX + 12, filterHeadingY, panelWidth - 24);
        if (property.kind() == EncyclopediaProperty.Kind.NUMBER) {
            int field = (panelWidth - 24 - 20) / 2;
            graphics.centeredText(font, "–", panelX + 12 + field + 10, bodyY + 5, MUTED);
        }
        if (error.isEmpty())
            graphics.text(
                    font,
                    current().active()
                            ? encyclopedia.countText()
                            : UiText.text("No filter; every entry shows."),
                    panelX + 12,
                    countY,
                    current().active() ? GREEN : MUTED,
                    false);
        else {
            int lineY = countY;
            for (var line : font.split(feedback.getMessage(), panelWidth - 24)) {
                graphics.text(font, line, panelX + 12, lineY, RED, false);
                lineY += 10;
            }
        }
    }
}
