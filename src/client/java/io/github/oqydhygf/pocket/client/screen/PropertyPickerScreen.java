package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.PocketStyle.AMBER;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * Unified property picker in a responsive multi-column grid with category chips. In the table's own
 * picker each item has a column checkbox on the left and opens its filter editor when the label is
 * clicked; replacing a property picks one and closes instead. Search spans every category and also
 * reads descriptions, so "piston" finds Movable.
 */
final class PropertyPickerScreen<R> extends ModalOverlayScreen {
    private static final int ROW = 16;
    private static final int CELL_GAP = 4;
    private static final int CHECK_WIDTH = 14;
    private static final int CHIP_HEIGHT = 14;
    private static final int CHIP_GAP = 2;

    private final EncyclopediaScreen<R> encyclopedia;
    private final EncyclopediaProperty<?> replacing;
    private final Consumer<EncyclopediaProperty<?>> pick;
    private final List<Button> categoryChips = new ArrayList<>();
    private String query = "";
    private String selectedCategory = "";
    private int columns = 2;
    private int hintX, hintY, hintRoom;
    private PocketList list;

    /** Unified picker for toggling columns and opening property filters. */
    PropertyPickerScreen(EncyclopediaScreen<R> encyclopedia) {
        super(encyclopedia, UiText.component("Properties"));
        this.encyclopedia = encyclopedia;
        this.replacing = null;
        this.pick = null;
    }

    /** Picks the property that takes {@code replacing}'s place. */
    PropertyPickerScreen(
            EncyclopediaScreen<R> encyclopedia,
            EncyclopediaProperty<?> replacing,
            Consumer<EncyclopediaProperty<?>> pick) {
        super(encyclopedia, UiText.component("Replace %s", replacing.label()));
        this.encyclopedia = encyclopedia;
        this.replacing = replacing;
        this.pick = pick;
    }

    private boolean unified() {
        return pick == null;
    }

    private List<String> categories() {
        var ordered = new ArrayList<String>();
        for (String category : encyclopedia.pickerCategories())
            if (!ordered.contains(category)) ordered.add(category);
        for (var property : encyclopedia.properties()) {
            String category = property.pickerGroup();
            if (!ordered.contains(category)) ordered.add(category);
        }
        return ordered;
    }

    @Override
    protected void init() {
        categoryChips.clear();
        layoutPanel(Math.min(width - 20, 560), Math.min(height - 12, 340));
        columns = panelWidth >= 460 ? 3 : 2;
        boolean tight = height < 210;
        int searchY = panelY + (tight ? 26 : 28);
        EditBox search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                panelX + 10,
                                searchY,
                                panelWidth - 44,
                                CONTROL_HEIGHT,
                                UiText.component("Search properties")));
        search.setHint(UiText.component("Search…"));
        search.setValue(query);
        search.setResponder(
                value -> {
                    query = value;
                    populate();
                    if (list != null) list.setScrollAmount(0);
                });
        addRenderableWidget(new SearchClearButton(search));

        int chipX = panelX + 10;
        int chipY = searchY + CONTROL_HEIGHT + 4;
        int chipRight = panelX + panelWidth - 10;
        var allChips = new ArrayList<String>();
        allChips.add("");
        allChips.addAll(categories());
        for (String category : allChips) {
            String text = category.isEmpty() ? UiText.text("All") : UiText.text(category);
            int chipWidth = Math.min(chipRight - (panelX + 10), font.width(text) + 8);
            if (chipX + chipWidth > chipRight && chipX > panelX + 10) {
                chipX = panelX + 10;
                chipY += CHIP_HEIGHT + CHIP_GAP;
            }
            String chosen = category;
            Button chip =
                    addRenderableWidget(
                            PocketStyle.button(
                                            Component.literal(text),
                                            ignored -> {
                                                selectedCategory = chosen;
                                                populate();
                                                if (list != null) list.setScrollAmount(0);
                                            })
                                    .segment()
                                    .bounds(chipX, chipY, chipWidth, CHIP_HEIGHT)
                                    .build());
            PocketStyle.selected(
                    chip,
                    () ->
                            query.isBlank()
                                    ? selectedCategory.equals(chosen)
                                    : chosen.isEmpty());
            categoryChips.add(chip);
            chipX += chipWidth + CHIP_GAP;
        }

        int listTop = chipY + CHIP_HEIGHT + 4;
        int buttonsY = panelY + panelHeight - CONTROL_HEIGHT - (tight ? 5 : 8);
        list =
                addRenderableWidget(
                        new PocketList(
                                minecraft,
                                panelX + 6,
                                listTop,
                                panelWidth - 12,
                                Math.max(24, buttonsY - 5 - listTop)));

        Component closeLabel = UiText.component(unified() ? "Done" : "Cancel");
        int closeWidth = Math.max(48, font.width(closeLabel) + 16);
        Button closeButton =
                addRenderableWidget(
                        PocketStyle.button(closeLabel, ignored -> onClose())
                                .primary()
                                .bounds(
                                        panelX + panelWidth - 12 - closeWidth,
                                        buttonsY,
                                        closeWidth,
                                        CONTROL_HEIGHT)
                                .build());
        hintX = panelX + 12;
        hintY = buttonsY + 5;
        hintRoom = Math.max(0, closeButton.getX() - hintX - 8);
        populate();
        setInitialFocus(search);
    }

    private void populate() {
        if (list == null) return;
        boolean searchAll = !query.isBlank();
        boolean singleCategory = !searchAll && !selectedCategory.isEmpty();
        var groups = new LinkedHashMap<String, List<EncyclopediaProperty<?>>>();
        for (String category : categories())
            if (searchAll || selectedCategory.isEmpty() || selectedCategory.equals(category))
                groups.put(category, new ArrayList<>());
        for (var property : encyclopedia.properties()) {
            if (property == replacing || !matches(property, query)) continue;
            String group = property.pickerGroup();
            if (!groups.containsKey(group)) continue;
            groups.get(group).add(property);
        }
        List<PocketList.Row> rows = new ArrayList<>();
        groups.forEach(
                (group, members) -> {
                    if (members.isEmpty()) return;
                    if (!singleCategory) rows.add(headingRow(UiText.text(group)));
                    for (int i = 0; i < members.size(); i += columns)
                        rows.add(
                                gridRow(
                                        List.copyOf(
                                                members.subList(
                                                        i, Math.min(i + columns, members.size())))));
                });
        if (rows.isEmpty())
            rows.add(
                    EncyclopediaRows.text(
                            font, list, UiText.mark("No matching properties."), MUTED));
        list.populate(rows);
    }

    private PocketList.Row headingRow(String title) {
        return new PocketList.Row(
                        14,
                        (row, graphics, mouseX, mouseY, hovered, delta) ->
                                PocketStyle.section(
                                        graphics,
                                        font,
                                        title,
                                        row.getX(),
                                        row.getY() + 3,
                                        row.getWidth()))
                .withNarration(Component.literal(title));
    }

    /** Checking shows the column; unchecking takes it out, but keeps a filter that is set. */
    private void toggleColumn(EncyclopediaProperty<?> property) {
        if (!encyclopedia.isColumn(property)) encyclopedia.showColumn(property, true);
        else if (encyclopedia.filter(property).active()) encyclopedia.showColumn(property, false);
        else encyclopedia.removeProperty(property);
    }

    private PocketList.Row gridRow(List<EncyclopediaProperty<?>> cells) {
        List<AbstractWidget> widgets = new ArrayList<>();
        List<int[]> slots = new ArrayList<>();
        for (int i = 0; i < cells.size(); i++) {
            var property = cells.get(i);
            int slotIndex = i;
            if (unified()) {
                Button check = checkboxButton(property);
                Button open = propertyButton(property, true);
                widgets.add(check);
                slots.add(new int[] {slotIndex, 0});
                widgets.add(open);
                slots.add(new int[] {slotIndex, 1});
            } else {
                widgets.add(propertyButton(property, false));
                slots.add(new int[] {slotIndex, 2});
            }
        }
        return new PocketList.Row(
                        ROW,
                        widgets,
                        row -> {
                            int cellWidth =
                                    (row.getContentWidth() - (columns - 1) * CELL_GAP) / columns;
                            for (int i = 0; i < widgets.size(); i++) {
                                var widget = widgets.get(i);
                                int[] slot = slots.get(i);
                                int x = row.getContentX() + slot[0] * (cellWidth + CELL_GAP);
                                int y = row.getContentY();
                                if (slot[1] == 0) {
                                    widget.setRectangle(CHECK_WIDTH, ROW - 1, x, y);
                                } else if (slot[1] == 1) {
                                    widget.setRectangle(
                                            Math.max(20, cellWidth - CHECK_WIDTH),
                                            ROW - 1,
                                            x + CHECK_WIDTH,
                                            y);
                                } else {
                                    widget.setRectangle(cellWidth, ROW - 1, x, y);
                                }
                            }
                        },
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                .withFocusKey(cells.getFirst().id());
    }

    private Button checkboxButton(EncyclopediaProperty<?> property) {
        Button button =
                new Button(
                        0,
                        0,
                        CHECK_WIDTH,
                        ROW - 1,
                        UiText.component("Show %s column", property.label()),
                        ignored -> toggleColumn(property),
                        narration ->
                                UiText.component(
                                        encyclopedia.isColumn(property)
                                                ? "%s column, shown"
                                                : "%s column, hidden",
                                        property.label())) {
                    @Override
                    protected void extractContents(
                            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                        boolean focused =
                                isFocused() && minecraft.getLastInputType().isKeyboard();
                        if (isHovered() || focused)
                            graphics.fill(
                                    getX(),
                                    getY(),
                                    getRight(),
                                    getBottom(),
                                    PocketStyle.HOVER_WASH);
                        if (focused)
                            graphics.outline(
                                    getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
                        PocketStyle.checkbox(
                                graphics,
                                getX() + 2,
                                getY() + (getHeight() - 10) / 2,
                                encyclopedia.isColumn(property));
                    }
                };
        button.setTooltip(Tooltip.create(UiText.component("Show or hide column")));
        return button;
    }

    private Button propertyButton(EncyclopediaProperty<?> property, boolean forFilter) {
        return new Button(
                0,
                0,
                100,
                ROW - 1,
                Component.literal(property.label()),
                ignored -> {
                    onClose();
                    if (forFilter) encyclopedia.editProperty(property);
                    else pick.accept(property);
                },
                narration -> {
                    var filter = encyclopedia.filter(property);
                    if (forFilter)
                        return filter.active()
                                ? UiText.component(
                                        "Filter %s: %s",
                                        property.label(), encyclopedia.condition(property, filter))
                                : UiText.component("Filter %s", property.label());
                    return narration.get();
                }) {
            @Override
            protected void extractContents(
                    GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                PocketStyle.row(
                        graphics,
                        getX(),
                        getY(),
                        getWidth(),
                        getHeight(),
                        isHoveredOrFocused(),
                        false);
                var filter = encyclopedia.filter(property);
                boolean filtered = filter.active();
                int iconSpace = forFilter ? 13 : 0;
                int room = Math.max(8, getWidth() - 5 - iconSpace);
                String label = property.label();
                String shown = PocketStyle.fit(font, label, room);
                graphics.text(
                        font,
                        shown,
                        getX() + 3,
                        getY() + (getHeight() - 8) / 2,
                        filtered ? AMBER : TEXT,
                        false);
                if (forFilter) {
                    boolean active =
                            isHovered()
                                    || (isFocused() && minecraft.getLastInputType().isKeyboard());
                    int iconColor = filtered ? AMBER : active ? TEXT : MUTED;
                    EncyclopediaScreen.drawFilterIcon(
                            graphics, getRight() - 6, getY() + getHeight() / 2, iconColor);
                }
                if (isHovered()) {
                    var lines = new ArrayList<String>();
                    if (!shown.equals(label)) lines.add(label);
                    if (filtered)
                        lines.add(
                                UiText.format(
                                        "Filter: %s", encyclopedia.condition(property, filter)));
                    if (!property.description().isEmpty()) lines.add(property.description());
                    if (forFilter) lines.add(UiText.text("Click to filter · Box toggles column"));
                    if (!lines.isEmpty())
                        graphics.setTooltipForNextFrame(
                                font,
                                font.split(
                                        Component.literal(String.join("\n", lines)),
                                        Math.min(300, width - 24)),
                                mouseX,
                                mouseY);
                }
            }
        };
    }

    @Override
    public void tick() {
        encyclopedia.tick();
    }

    @Override
    protected void drawPanelContent(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (!unified() || hintRoom < 80) return;
        String hint = PocketStyle.fit(font, UiText.text("Box: column · Name: filter"), hintRoom);
        graphics.text(font, hint, hintX, hintY, MUTED, false);
    }

    /** For tests: whether a search for {@code text} keeps the property. */
    static boolean matches(EncyclopediaProperty<?> property, String text) {
        return PocketSearch.matches(
                text,
                property.label()
                        + " "
                        + UiText.text(property.group())
                        + " "
                        + UiText.text(property.pickerGroup())
                        + " "
                        + property.description()
                        + " "
                        + property.id().replace('_', ' '));
    }
}
