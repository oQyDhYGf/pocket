package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** Shared searchable, keyboard-accessible block/tag selection for scans and presets. */
final class ScanBlockPicker {
    private enum Filter {
        ALL(UiText.mark("All")),
        BLOCKS(UiText.mark("Blocks")),
        TAGS(UiText.mark("Tags")),
        SELECTED(UiText.mark("Selected"));
        final String label;

        Filter(String label) {
            this.label = label;
        }
    }

    private final Set<String> selected = new LinkedHashSet<>();
    private final EnumMap<Filter, Button> filters = new EnumMap<>(Filter.class);
    private List<ScanPresetChoices.Choice> catalog;
    private List<ScanPresetChoices.Choice> visibleChoices = List.of();
    private Filter filter = Filter.ALL;
    private String searchDraft = "";
    private EditBox search;
    private PocketList choices;
    private Font font;
    private Runnable changed;
    private int x, width;

    ScanBlockPicker(List<String> selectors) {
        replaceSelection(selectors);
    }

    void replaceSelection(List<String> selectors) {
        selected.clear();
        for (String token : selectors) {
            if (token.isBlank()) continue;
            boolean tag = token.startsWith("#");
            Identifier id = Identifier.tryParse(tag ? token.substring(1) : token);
            selected.add(id == null ? token : (tag ? "#" : "") + id);
        }
        catalog = null;
    }

    List<String> selectedSelectors() {
        return List.copyOf(selected);
    }

    void mount(
            Minecraft client,
            Font font,
            Consumer<AbstractWidget> add,
            int x,
            int y,
            int width,
            int bottom,
            Runnable changed) {
        double scroll = choices == null ? 0 : choices.scrollAmount();
        this.font = font;
        this.x = x;
        this.width = width;
        this.changed = changed;
        search =
                new PocketEditBox(
                        font,
                        x,
                        y,
                        width - 24,
                        PocketStyle.CONTROL_HEIGHT,
                        UiText.component("Search blocks and tags"));
        search.setMaxLength(100);
        search.setHint(UiText.component("Search names, IDs or #tags…"));
        search.setValue(searchDraft);
        add.accept(search);
        add.accept(new SearchClearButton(search));
        filters.clear();
        int filterWidth = (width + 3) / 4;
        for (Filter value : Filter.values()) {
            Button button =
                    PocketStyle.button(
                                    UiText.component(value.label),
                                    ignored -> {
                                        filter = value;
                                        populate(false);
                                    })
                            .segment()
                            .bounds(
                                    x + value.ordinal() * (filterWidth - 1),
                                    y + 24,
                                    value.ordinal() == Filter.values().length - 1
                                            ? width - value.ordinal() * (filterWidth - 1)
                                            : filterWidth,
                                    PocketStyle.CONTROL_HEIGHT)
                            .build();
            PocketStyle.selected(button, () -> filter == value);
            filters.put(value, button);
            add.accept(button);
        }
        choices = new PocketList(client, x, y + 48, width, Math.max(34, bottom - y - 48));
        add.accept(choices);
        search.setResponder(
                value -> {
                    searchDraft = value;
                    populate(false);
                });
        if (catalog == null)
            catalog =
                    client.level == null
                            ? List.of()
                            : ScanPresetChoices.catalog(client.level.registryAccess(), selected);
        populate(true);
        choices.setScrollAmount(scroll);
    }

    EditBox search() {
        return search;
    }

    void setBottom(int bottom) {
        choices.setHeight(Math.max(34, bottom - choices.getY()));
    }

    boolean toggleFirst() {
        if (!search.isFocused() || visibleChoices.isEmpty()) return false;
        toggle(visibleChoices.getFirst());
        return true;
    }

    private void toggle(ScanPresetChoices.Choice choice) {
        if (!selected.remove(choice.selector())) selected.add(choice.selector());
        changed.run();
        // Rows draw their checkbox from the selection; only these cases change which rows show.
        if (filter == Filter.SELECTED || !choice.available()) populate(true);
        else updateSelectedCount();
    }

    private void updateSelectedCount() {
        filters.get(Filter.SELECTED)
                .setTooltip(Tooltip.create(UiText.component("%s selected", selected.size())));
    }

    private void populate(boolean preserveScroll) {
        if (choices == null || catalog == null) return;
        double scroll = preserveScroll ? choices.scrollAmount() : 0;
        visibleChoices =
                catalog.stream()
                        .filter(
                                choice ->
                                        choice.available() || selected.contains(choice.selector()))
                        .filter(
                                choice ->
                                        switch (filter) {
                                            case ALL -> true;
                                            case BLOCKS -> !choice.tag();
                                            case TAGS -> choice.tag();
                                            case SELECTED -> selected.contains(choice.selector());
                                        })
                        .filter(
                                choice ->
                                        PocketSearch.matches(
                                                searchDraft,
                                                choice.name().getString()
                                                        + " "
                                                        + choice.selector()))
                        .toList();
        List<PocketList.Row> rows = new ArrayList<>();
        for (var choice : visibleChoices) {
            Button button = new ChoiceButton(choice);
            rows.add(
                    new PocketList.Row(
                                    32,
                                    List.of(button),
                                    row -> {
                                        button.setX(row.getX());
                                        button.setY(row.getY());
                                        button.setWidth(row.getWidth());
                                    },
                                    (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                            .withFocusKey(choice.selector()));
        }
        choices.populate(rows);
        choices.setScrollAmount(scroll);
        updateSelectedCount();
    }

    void extractEmpty(GuiGraphicsExtractor graphics) {
        if (!visibleChoices.isEmpty()) return;
        Component empty =
                filter == Filter.SELECTED && selected.isEmpty()
                        ? UiText.component(
                                "Nothing selected yet. Choose blocks or tags from the list.")
                        : UiText.component("No matching blocks or tags.");
        var lines = font.split(empty, choices.getWidth() - 24);
        for (int i = 0; i < lines.size() && i * 11 + 20 < choices.getHeight(); i++)
            graphics.text(
                    font,
                    lines.get(i),
                    choices.getX() + 10,
                    choices.getY() + 10 + i * 11,
                    PocketStyle.MUTED,
                    false);
    }

    private final class ChoiceButton extends Button {
        private final ScanPresetChoices.Choice choice;

        ChoiceButton(ScanPresetChoices.Choice choice) {
            super(
                    0,
                    0,
                    100,
                    30,
                    Component.literal(choice.selector()),
                    button -> toggle(choice),
                    narration ->
                            UiText.component(
                                    selected.contains(choice.selector()) ? "Remove %s" : "Add %s",
                                    choice.name()));
            this.choice = choice;
            setTooltip(Tooltip.create(choice.tooltip()));
        }

        @Override
        protected void extractContents(
                GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            boolean checked = selected.contains(choice.selector());
            boolean highlighted = isHovered() || isFocused();
            if (checked || highlighted)
                graphics.fill(
                        getX(),
                        getY(),
                        getRight(),
                        getBottom(),
                        checked ? PocketStyle.SIGNAL_TINT : PocketStyle.HOVER_WASH);
            if (isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard())
                graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
            if (!choice.icon().isEmpty()) graphics.item(choice.icon(), getX() + 5, getY() + 7);
            else graphics.outline(getX() + 6, getY() + 8, 14, 14, PocketStyle.MUTED);
            int textX = getX() + 28;
            String title = (choice.tag() ? "# " : "") + choice.name().getString();
            graphics.text(
                    font,
                    PocketStyle.fit(font, title, getWidth() - 53),
                    textX,
                    getY() + 4,
                    choice.available() ? PocketStyle.TEXT : PocketStyle.RED,
                    false);
            String count =
                    choice.tag()
                            ? choice.members() == 1
                                    ? UiText.text("1 type")
                                    : UiText.format("%s types", choice.members())
                            : "";
            int countWidth = count.isEmpty() ? 0 : font.width(count) + 8;
            graphics.text(
                    font,
                    PocketStyle.fit(font, choice.selector(), getWidth() - 53 - countWidth),
                    textX,
                    getY() + 17,
                    PocketStyle.MUTED,
                    false);
            if (!count.isEmpty())
                graphics.text(
                        font,
                        count,
                        getRight() - 24 - font.width(count),
                        getY() + 17,
                        PocketStyle.MUTED,
                        false);
            // A checkbox: several can be chosen, unlike single-choice lists.
            int x = getRight() - 18, y = getY() + 9;
            graphics.fill(x, y, x + 12, y + 12, checked ? PocketStyle.SIGNAL : PocketStyle.WELL);
            graphics.outline(
                    x,
                    y,
                    12,
                    12,
                    checked
                            ? PocketStyle.SIGNAL
                            : highlighted ? PocketStyle.LINE_STRONG : PocketStyle.LINE);
            if (checked) CommandEditorRows.check(graphics, x, y, PocketStyle.ON_FILL);
        }
    }
}
