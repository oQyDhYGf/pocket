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
import java.util.Set;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Edits one property's filter with the control its kind needs. Every change applies at once and the
 * match count follows, since the encyclopedia keeps searching underneath.
 */
final class PropertyFilterScreen<R> extends ModalOverlayScreen {
    private final EncyclopediaScreen<R> encyclopedia;
    private final EncyclopediaProperty<?> property;
    private List<FormattedCharSequence> description = List.of();
    private String minText, maxText;
    private String error = "";
    private int bodyY, countY;
    private ReadableText feedback;

    PropertyFilterScreen(EncyclopediaScreen<R> encyclopedia, EncyclopediaProperty<?> property) {
        super(encyclopedia, UiText.component("Filter: %s", property.label()));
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

    @Override
    protected void init() {
        int panel = Math.min(width - 20, 300);
        description =
                property.description().isEmpty()
                        ? List.of()
                        : font.split(Component.literal(property.description()), panel - 24);
        int optionRows =
                property.kind() == EncyclopediaProperty.Kind.CHOICE
                        ? (property.options().size() + 1) / 2
                        : 1;
        int height =
                30
                        + description.size() * 10
                        + 8
                        + optionRows * (CONTROL_HEIGHT + 4)
                        + (property.kind() == EncyclopediaProperty.Kind.FLAG
                                ? 0
                                : CONTROL_HEIGHT + 4)
                        + 24
                        + CONTROL_HEIGHT
                        + 12;
        layoutPanel(panel, Math.min(this.height - 12, height));
        bodyY = panelY + 30 + description.size() * 10 + 8;
        int x = panelX + 12, inner = panelWidth - 24;
        int y = bodyY;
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
                y += CONTROL_HEIGHT + 4;
            }
            case NUMBER -> {
                int field = (inner - 20) / 2;
                EditBox min = numberField(x, y, field, true);
                EditBox max = numberField(x + field + 20, y, field, false);
                addRenderableWidget(min);
                addRenderableWidget(max);
                setInitialFocus(min);
                y += CONTROL_HEIGHT + 4;
            }
            case CHOICE -> {
                var options = property.options();
                int columnWidth = (inner - 4) / 2;
                for (int i = 0; i < options.size(); i++) {
                    int index = i;
                    Button button =
                            addRenderableWidget(
                                    PocketStyle.button(
                                                    UiText.component(options.get(i)),
                                                    ignored -> toggleChoice(index))
                                            .toggle()
                                            .bounds(
                                                    x + (i % 2) * (columnWidth + 4),
                                                    y + (i / 2) * (CONTROL_HEIGHT + 4),
                                                    columnWidth,
                                                    CONTROL_HEIGHT)
                                            .build());
                    PocketStyle.selected(button, () -> current().choices().contains(index));
                }
                y += optionRows * (CONTROL_HEIGHT + 4);
            }
        }
        if (property.kind() != EncyclopediaProperty.Kind.FLAG) {
            Button not =
                    addRenderableWidget(
                            PocketStyle.button(
                                            UiText.component("Exclude these instead"),
                                            ignored ->
                                                    apply(
                                                            current()
                                                                    .withNegated(
                                                                            !current().negated())))
                                    .toggle()
                                    .bounds(x, y, inner, CONTROL_HEIGHT)
                                    .tooltip(
                                            Tooltip.create(
                                                    UiText.component(
                                                            "Keep the entries this filter would reject.")))
                                    .build());
            PocketStyle.selected(not, () -> current().negated());
            y += CONTROL_HEIGHT + 4;
        }
        countY = y + 2;
        // Errors are readable text, so screen readers hear them; the count is drawn.
        feedback = addRenderableWidget(new ReadableText(Component.literal(error)));
        feedback.setRectangle(inner, 20, x, countY);
        updateFeedback();
        int buttonsY = panelY + panelHeight - CONTROL_HEIGHT - 8;
        addRenderableWidget(
                PocketStyle.button(
                                UiText.component("Remove"),
                                ignored -> {
                                    encyclopedia.removeFilter(property);
                                    onClose();
                                })
                        .danger()
                        .bounds(panelX + 12, buttonsY, 64, CONTROL_HEIGHT)
                        .build());
        addRenderableWidget(
                PocketStyle.button(UiText.component("Done"), ignored -> onClose())
                        .primary()
                        .bounds(panelX + panelWidth - 76, buttonsY, 64, CONTROL_HEIGHT)
                        .build());
    }

    private void toggleChoice(int index) {
        Set<Integer> choices = new HashSet<>(current().choices());
        if (!choices.remove(index)) choices.add(index);
        PropertyFilter filter = PropertyFilter.choices(choices).withNegated(current().negated());
        apply(filter);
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
        if (property.kind() == EncyclopediaProperty.Kind.NUMBER) {
            String unit = EncyclopediaScreen.unitSuffix(property).strip();
            int field = (panelWidth - 24 - 20) / 2;
            graphics.centeredText(font, "–", panelX + 12 + field + 10, bodyY + 5, MUTED);
            if (!unit.isEmpty())
                graphics.text(
                        font,
                        unit,
                        panelX + panelWidth - 12 - font.width(unit),
                        bodyY - 10,
                        MUTED,
                        false);
        }
        if (error.isEmpty())
            graphics.text(font, encyclopedia.countText(), panelX + 12, countY, GREEN, false);
        else {
            int lineY = countY;
            for (var line : font.split(feedback.getMessage(), panelWidth - 24)) {
                graphics.text(font, line, panelX + 12, lineY, RED, false);
                lineY += 10;
            }
        }
    }

    @Override
    protected void onOutsideClick() {
        onClose();
    }

    /** For tests: the options of a choice property, translated. */
    List<String> optionLabels() {
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < property.options().size(); i++)
            labels.add(EncyclopediaScreen.optionLabel(property, i));
        return labels;
    }
}
