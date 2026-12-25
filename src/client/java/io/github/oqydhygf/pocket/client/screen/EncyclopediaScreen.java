package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.EncyclopediaStyle.slot;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.AMBER;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.GREEN;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.LINE;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaTags;
import io.github.oqydhygf.pocket.client.encyclopedia.EntityMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.MetricValue;
import io.github.oqydhygf.pocket.client.encyclopedia.PropertyFilter;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * The shared encyclopedia: a table of entries whose columns come from the filters, the sort and the
 * reader's own picks, and a detail pane that opens beside it. Every property is a column, a sort
 * key, a filter and a detail row, so blocks and entities only supply their data.
 *
 * @param <R> one row of the table, such as a block's matching state or an entity type
 */
public abstract class EncyclopediaScreen<R> extends Screen {
    static final int ROW_HEIGHT = 20;
    private static final int HEADER_HEIGHT = 16;
    private static final int ICON_WIDTH = 22;

    protected final Screen parent;
    final LinkedHashMap<EncyclopediaProperty<?>, PropertyFilter> filters = new LinkedHashMap<>();
    protected String query = "";
    protected boolean anyState;
    EncyclopediaProperty<?> sort;
    boolean descending;

    /**
     * The properties the reader works with, each one chip, in column order. True shows it as a
     * column; false keeps only its filter. Every filtered property is here.
     */
    final LinkedHashMap<EncyclopediaProperty<?>, Boolean> chosen = new LinkedHashMap<>();

    private boolean defaultsChosen;
    private int columnScroll;

    protected R selected;
    private boolean detailsOpen;
    private String section = "";
    private final Set<String> expandedFamilies = new HashSet<>();
    private List<R> shown = List.of();

    protected int left, panelWidth, tableWidth, detailLeft, detailWidth, bottom;
    private boolean compact;
    private int toolbarBottom, countY, headerY;

    /** Where the details header starts: under the tabs when it replaces the table. */
    private int detailY() {
        return compact ? 32 : headerY;
    }

    /** The row whose details the list's scroll belongs to, so rebuilding keeps it. */
    private R scrolledFor;

    private int laidOutWidth;

    private EditBox search;
    private SearchClearButton clearSearch;
    private Button propertiesButton, matchButton, infoButton;
    private final List<Button> chips = new ArrayList<>();
    private final List<HeaderButton> headerButtons = new ArrayList<>();
    private List<Object> headerLayoutKey = List.of();
    protected PocketList table;
    protected PocketList details;
    private Button closeDetails, copyId, give;
    private final List<Button> jumpButtons = new ArrayList<>();
    private Button warningButton;

    /** The sections as one menu, when their tabs would not fit in a row; else null. */
    private Button sectionMenu;

    private int detailsTop;
    private List<Column> layoutColumns = List.of();
    private static final int OVERFLOW_ROOM = 22;
    private static final int MAX_NAME_WIDTH = 170;

    /** Strip at a column header's left holding the always-visible filter icon button. */
    private static final int MENU_WIDTH = 14;

    private int nameWidth, overflowLeft, overflowRight;
    private boolean needsSearch = true;
    private boolean relayout;

    // Tags offered while a #word is typed; nothing filters by it until it names one.
    private static final int SUGGESTION_HEIGHT = 14;
    private static final int SUGGESTION_HINT_HEIGHT = 12;
    private List<EncyclopediaTags.Suggestion> suggestions = List.of();
    private int suggestion;

    protected EncyclopediaScreen(Component title, Screen parent) {
        super(title);
        this.parent = parent;
    }

    // What each encyclopedia supplies.

    protected abstract AppTabs.Tab tab();

    /** Every property, in the order pickers list them. */
    protected abstract List<? extends EncyclopediaProperty<?>> properties();

    protected abstract MetricValue value(R row, EncyclopediaProperty<?> property);

    protected abstract String name(R row);

    protected abstract String id(R row);

    protected abstract void icon(GuiGraphicsExtractor graphics, R row, int x, int y);

    /** Starts a search for {@link #query} and {@link #filters}. */
    protected abstract void startSearch();

    /** Continues the search; called every tick, including while a filter editor is open. */
    protected void advanceSearch() {}

    protected abstract boolean searchComplete();

    protected abstract int searchProgress();

    protected abstract List<R> results();

    protected abstract int total();

    protected abstract boolean same(R first, R second);

    /** The details, one section per jump bar entry. */
    protected abstract List<Section> sections(R row);

    /** Plural noun for the count line, already translated, such as "blocks". */
    protected abstract String noun();

    /** How the values were measured, for the ? button. */
    protected abstract String context();

    protected boolean anyStateSupported() {
        return false;
    }

    /** The columns a new table starts with; the reader can remove or replace each one. */
    protected List<? extends EncyclopediaProperty<?>> defaultColumns() {
        return List.of();
    }

    /** Tags to offer for a #word being typed in the search. */
    protected List<EncyclopediaTags.Suggestion> tagSuggestions(String word) {
        return List.of();
    }

    /** Category order shown as chips and section headers in the property picker. */
    protected List<String> pickerCategories() {
        return List.of();
    }

    /** Families to fold rows into when sorted by name, or null for none. */
    protected List<Family<R>> families(List<R> rows) {
        return null;
    }

    /** Rows shown when nothing matches; the base says to change the search or a filter. */
    protected List<PocketList.Row> emptyRows() {
        List<PocketList.Row> rows = new ArrayList<>();
        rows.add(
                EncyclopediaRows.text(
                        font,
                        table,
                        UiText.mark("Nothing matches. Change the search or remove a filter."),
                        MUTED));
        if (!query.isBlank() || activeFilters() > 0) {
            Component label = UiText.component("Clear filters");
            int buttonWidth = Math.max(60, font.width(label) + 16);
            Button clear =
                    PocketStyle.button(label, ignored -> clearSearchAndFilters())
                            .bounds(0, 0, buttonWidth, CONTROL_HEIGHT)
                            .build();
            rows.add(
                    new PocketList.Row(
                                    CONTROL_HEIGHT + 4,
                                    List.of(clear),
                                    row -> {
                                        clear.setX(row.getContentX());
                                        clear.setY(row.getContentY() + 2);
                                        clear.setWidth(
                                                Math.min(row.getContentWidth(), buttonWidth));
                                    },
                                    (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                            .withFocusKey("clear-filters"));
        }
        return rows;
    }

    private void clearSearchAndFilters() {
        filters.clear();
        anyState = false;
        query = "";
        if (search != null) search.setValue("");
        updateSuggestions();
        expandedFamilies.clear();
        filtersChanged();
    }

    /** A note pinned above the details, with an action, or null. */
    protected Warning warning(R row) {
        return null;
    }

    /** Called when a row is chosen in the table. */
    protected void rowSelected(R row) {}

    protected void tickDetails() {}

    /** Drawn over the scrolled details pane, such as the sticky Drops header. */
    protected void drawDetailsOverlay(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {}

    record Family<R>(String key, String label, List<R> members) {}

    record Section(String title, List<PocketList.Row> rows) {}

    record Warning(String text, String action, Runnable run) {}

    private record Column(EncyclopediaProperty<?> property, int x, int width) {}

    // Lifecycle.

    @Override
    public void added() {
        if (parent instanceof PocketSettingsScreen settings) settings.remember(this);
    }

    @Override
    protected void init() {
        double tableScroll = table == null ? 0 : table.scrollAmount();
        // Rows change height with the width, so after a resize the details come back by
        // section; at the same size, such as returning from a popup, they keep their scroll.
        boolean sameDetails = details != null && detailsOpen && scrolledFor == selected;
        double detailScroll = sameDetails && width == laidOutWidth ? details.scrollAmount() : -1;
        if (sameDetails) {
            String current = currentSection();
            if (current != null) section = current;
        }
        laidOutWidth = width;
        chips.clear();
        headerButtons.clear();
        headerLayoutKey = List.of();
        jumpButtons.clear();
        panelWidth = Math.min(width - 16, 1100);
        left = (width - panelWidth) / 2;
        // Below this the split leaves both panes too narrow; the default 854×480 window is one.
        compact = panelWidth < 520;
        bottom = height - 6;
        AppTabs.add(this::addRenderableWidget, tab(), parent);

        if (!defaultsChosen) {
            defaultsChosen = true;
            for (var property : defaultColumns()) chosen.put(property, true);
        }
        int right = left + panelWidth;
        Component propertiesLabel = UiText.component("Properties");
        int propertiesWidth = Math.max(54, font.width(propertiesLabel) + 14);
        propertiesButton =
                addRenderableWidget(
                        PocketStyle.button(propertiesLabel, button -> pickProperty())
                                .bounds(
                                        right - propertiesWidth,
                                        32,
                                        propertiesWidth,
                                        CONTROL_HEIGHT)
                                .tooltip(Tooltip.create(UiText.component("Columns and filters")))
                                .build());
        // "?" sits with the other table tools, clear of the details.
        infoButton =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("?"),
                                        button ->
                                                InfoPopupScreen.open(
                                                        this,
                                                        UiText.mark("Measurement context"),
                                                        context()))
                                .bounds(propertiesButton.getX() - 4 - 19, 32, 19, CONTROL_HEIGHT)
                                .tooltip(Tooltip.create(UiText.component("Measurement context")))
                                .createNarration(ignored -> UiText.component("Measurement context"))
                                .build());
        int searchWidth =
                compact ? infoButton.getX() - left - 30 : Math.clamp(panelWidth / 5, 100, 170);
        search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                left + 1,
                                32,
                                searchWidth,
                                CONTROL_HEIGHT,
                                UiText.component("Search %s", noun())));
        search.setMaxLength(160);
        search.setHint(UiText.component("Name or #tag…"));
        search.setValue(query);
        search.setResponder(
                value -> {
                    if (value.equals(query)) return;
                    query = value;
                    expandedFamilies.clear();
                    updateSuggestions();
                    runSearch();
                });
        clearSearch = addRenderableWidget(new SearchClearButton(search));
        layoutChips();

        detailWidth = compact ? panelWidth : Math.clamp(panelWidth * 3 / 5, 220, 560);
        detailLeft = compact ? left : right - detailWidth;
        tableWidth = !compact && detailsOpen ? panelWidth - detailWidth - 6 : panelWidth;
        int matchWidth =
                Math.max(
                                font.width(UiText.component("Match: default state")),
                                font.width(UiText.component("Match: any state")))
                        + 12;
        matchButton =
                addRenderableWidget(
                        PocketStyle.button(
                                        matchLabel(),
                                        button -> {
                                            anyState = !anyState;
                                            button.setMessage(matchLabel());
                                            needsSearch = true;
                                        })
                                .bounds(
                                        left + tableWidth - matchWidth,
                                        countY - 4,
                                        matchWidth,
                                        CONTROL_HEIGHT)
                                .tooltip(
                                        Tooltip.create(
                                                UiText.component(
                                                        "Default state: a block's default state must pass every filter. Any state: one of its states must.")))
                                .build());

        // Leave 2 px clear below Match: default/any state (height 18 starting at countY - 4).
        headerY = countY + 16;
        // Build header buttons before the list so keyboard Tab moves across headers first.
        layoutColumns();
        rebuildHeaderButtons();
        int tableTop = headerY + HEADER_HEIGHT;
        table =
                addRenderableWidget(
                        new PocketList(
                                minecraft,
                                left,
                                tableTop,
                                tableWidth,
                                Math.max(28, bottom - tableTop)));

        Component closeLabel = UiText.component(compact ? "‹ List" : "×");
        int closeWidth = compact ? Math.max(42, font.width(closeLabel) + 14) : 19;
        closeDetails =
                addRenderableWidget(
                        PocketStyle.button(closeLabel, button -> closeDetails())
                                .bounds(
                                        compact
                                                ? detailLeft
                                                : detailLeft + detailWidth - closeWidth,
                                        detailY(),
                                        closeWidth,
                                        CONTROL_HEIGHT)
                                .tooltip(Tooltip.create(UiText.component("Close the details")))
                                .build());
        Component copyLabel = UiText.component("Copy ID");
        int copyWidth =
                Math.max(font.width(copyLabel), font.width(UiText.component("Copied"))) + 14;
        copyId =
                addRenderableWidget(
                        PocketStyle.button(
                                        copyLabel,
                                        button -> {
                                            if (selected == null) return;
                                            minecraft.keyboardHandler.setClipboard(id(selected));
                                            Component copied = UiText.component("Copied");
                                            button.setMessage(copied);
                                            minecraft.getNarrator().saySystemNow(copied);
                                        })
                                .bounds(
                                        compact
                                                ? detailLeft + detailWidth - copyWidth
                                                : closeDetails.getX() - 4 - copyWidth,
                                        detailY(),
                                        copyWidth,
                                        CONTROL_HEIGHT)
                                .build());
        Component giveLabel = UiText.component(giveLabel());
        // Wide enough for what it says once used, such as "Summoned".
        int giveWidth =
                Math.max(font.width(giveLabel), font.width(UiText.component(givenLabel()))) + 16;
        give =
                addRenderableWidget(
                        PocketStyle.button(giveLabel, button -> give())
                                .bounds(
                                        copyId.getX() - 4 - giveWidth,
                                        detailY(),
                                        giveWidth,
                                        CONTROL_HEIGHT)
                                .build());
        detailsTop = detailY() + 26;
        details =
                addRenderableWidget(
                        new PocketList(
                                minecraft,
                                detailLeft,
                                detailsTop,
                                detailWidth,
                                Math.max(28, bottom - detailsTop)));
        if (needsSearch || results() == null) runSearch();
        else refreshTable();
        refreshDetails();
        table.setScrollAmount(tableScroll);
        if (detailScroll >= 0) details.setScrollAmount(detailScroll);
        updateVisibility();
    }

    @Override
    public void tick() {
        // Cheats and operator status can change while the screen is open.
        updateGive();
        if (relayout) {
            relayout = false;
            rebuildKeepingFocus();
        }
        if (sectionMenu != null) sectionMenu.setMessage(UiText.component(readingSection()));
        if (needsSearch) runSearch();
        if (!searchComplete()) {
            int before = results().size();
            advanceSearch();
            if (searchComplete() || results().size() != before) refreshTable();
        }
        tickDetails();
    }

    private void runSearch() {
        needsSearch = false;
        startSearch();
        refreshTable();
    }

    /** Re-runs the search after a filter, the query or the state mode changed. */
    public void filtersChanged() {
        needsSearch = true;
        if (search != null) rebuild();
    }

    /** Lays the widgets out again, keeping scroll positions. */
    void rebuild() {
        if (minecraft != null) rebuildWidgets();
    }

    private Component matchLabel() {
        return UiText.component(anyState ? "Match: any state" : "Match: default state");
    }

    private void updateVisibility() {
        boolean tableVisible = !compact || !detailsOpen;
        boolean detailVisible = detailsOpen && selected != null;
        setVisible(tableVisible, table, search, propertiesButton, infoButton);
        clearSearch.visible = tableVisible;
        for (Button chip : chips) setVisible(tableVisible, chip);
        for (Button button : headerButtons) setVisible(tableVisible, button);
        setVisible(tableVisible && anyStateSupported() && activeFilters() > 0, matchButton);
        setVisible(detailVisible, details, closeDetails, copyId, give);
        updateGive();
        for (Button button : jumpButtons) setVisible(detailVisible, button);
        if (warningButton != null) {
            warningButton.visible = detailVisible;
            warningButton.active = detailVisible && searchComplete();
        }
    }

    private static void setVisible(boolean visible, AbstractWidget... widgets) {
        for (AbstractWidget widget : widgets) {
            if (widget == null) continue;
            widget.visible = visible;
            widget.active = visible;
        }
    }

    // Filters.

    int activeFilters() {
        return (int) filters.values().stream().filter(PropertyFilter::active).count();
    }

    /** Opens the unified property picker for columns and filters. */
    void pickProperty() {
        minecraft.gui.setScreen(new PropertyPickerScreen<>(this));
    }

    /** Swaps a chosen property for another in the same place; the old filter goes with it. */
    void replaceProperty(EncyclopediaProperty<?> old, EncyclopediaProperty<?> replacement) {
        if (old == replacement) return;
        if (chosen.containsKey(old)) {
            var entries = new ArrayList<>(chosen.entrySet());
            chosen.clear();
            for (var entry : entries) {
                if (entry.getKey() == replacement) continue;
                if (entry.getKey() == old) chosen.put(replacement, entry.getValue());
                else chosen.put(entry.getKey(), entry.getValue());
            }
        }
        filters.remove(old);
        clearSort(old);
        filtersChanged();
    }

    void editProperty(EncyclopediaProperty<?> property) {
        minecraft.gui.setScreen(new PropertyEditorScreen<>(this, property));
    }

    PropertyFilter filter(EncyclopediaProperty<?> property) {
        return filters.getOrDefault(property, PropertyFilter.any());
    }

    /** Applies a filter as it is edited; flag filters stay chip-only until shown as a column. */
    void setFilter(EncyclopediaProperty<?> property, PropertyFilter filter) {
        chosen.putIfAbsent(property, property.kind() != EncyclopediaProperty.Kind.FLAG);
        // "Hide these" checked before anything is chosen is kept for when something is.
        if (filter.active() || filter.negated()) filters.put(property, filter);
        else filters.remove(property);
        filtersChanged();
    }

    /** Takes a property out of the table: its column, its filter and its sort. */
    void removeProperty(EncyclopediaProperty<?> property) {
        chosen.remove(property);
        filters.remove(property);
        clearSort(property);
        filtersChanged();
    }

    /** Goes back to names from A to Z if the table is sorted by {@code property}. */
    private void clearSort(EncyclopediaProperty<?> property) {
        if (sort != property) return;
        sort = null;
        descending = false;
    }

    /** Count text for the editors; the search keeps running while they are open. */
    String countText() {
        if (!searchComplete()) return UiText.format("Searching… %s%%", searchProgress());
        int count = shown.size();
        return UiText.format(count == 1 ? "%s match" : "%s matches", grouped(count));
    }

    static String grouped(int count) {
        return String.format(Locale.ROOT, "%,d", count);
    }

    /** One chip per chosen property, in column order, wrapping under the search box. */
    private void layoutChips() {
        for (Button chip : chips) removeWidget(chip);
        chips.clear();
        int x = clearSearch.getRight() + 6, y = 32;
        int lineEnd = compact ? left + panelWidth : infoButton.getX() - 6;
        // A plain column already shows as its header; chips are for what the header cannot
        // show: a filter, or a property kept without a column.
        var chipped =
                chosen.keySet().stream()
                        .filter(property -> filter(property).active() || !isColumn(property))
                        .toList();
        if (compact && !chipped.isEmpty()) {
            x = left;
            y = 32 + CONTROL_HEIGHT + 4;
        }
        for (var property : chipped) {
            String label = chipLabel(property);
            int chipWidth =
                    Math.min(panelWidth, font.width(label) + PropertyChip.REMOVE_WIDTH + 14);
            if (x + chipWidth > lineEnd && x > left) {
                x = left;
                y += CONTROL_HEIGHT + 4;
                lineEnd = left + panelWidth;
            }
            PropertyChip chip =
                    addRenderableWidget(new PropertyChip(this, property, label, x, y, chipWidth));
            Button remove = addRenderableWidget(chip.removeButton());
            chips.add(chip);
            chips.add(remove);
            x += chipWidth + 4;
        }
        toolbarBottom = y + CONTROL_HEIGHT;
        countY = toolbarBottom + 8;
    }

    /** The property's name, and its condition when it filters. */
    String chipLabel(EncyclopediaProperty<?> property) {
        PropertyFilter filter = filter(property);
        return filter.active() ? chipLabel(property, filter) : property.label();
    }

    String chipLabel(EncyclopediaProperty<?> property, PropertyFilter filter) {
        return UiText.format("%s: %s", property.label(), condition(property, filter));
    }

    /** What a filter keeps, such as "≤ 16" or "not Wood, Stone". */
    String condition(EncyclopediaProperty<?> property, PropertyFilter filter) {
        String value;
        if (filter.flag() != null) value = UiText.text(filter.flag() ? "Yes" : "No");
        else if (!filter.choices().isEmpty())
            value =
                    String.join(
                            ", ",
                            filter.choices().stream()
                                    .sorted()
                                    .map(index -> optionLabel(property, index))
                                    .toList());
        else if (filter.min() == null) value = "≤ " + number(property, filter.max());
        else if (filter.max() == null) value = "≥ " + number(property, filter.min());
        else if (filter.min().equals(filter.max())) value = number(property, filter.min());
        else value = number(property, filter.min()) + "–" + number(property, filter.max());
        return filter.negated() ? UiText.format("not %s", value) : value;
    }

    static String optionLabel(EncyclopediaProperty<?> property, int index) {
        var options = property.options();
        return index >= 0 && index < options.size() ? UiText.text(options.get(index)) : "?";
    }

    // Units.

    /** Whether lengths of this property's encyclopedia show in pixels; each has its own setting. */
    static boolean pixels(EncyclopediaProperty<?> property) {
        var settings = PocketClient.settings();
        var unit =
                property instanceof EntityMetric
                        ? settings.entityLengthUnit
                        : settings.blockLengthUnit;
        return PocketSettings.UNIT_PIXELS.equals(unit.get());
    }

    /** A stored value in the unit the reader chose. */
    static double toShown(EncyclopediaProperty<?> property, double value) {
        return switch (property.unit()) {
            case PIXELS -> pixels(property) ? value : value / 16;
            case BLOCKS -> pixels(property) ? value * 16 : value;
            default -> value;
        };
    }

    static double fromShown(EncyclopediaProperty<?> property, double value) {
        return switch (property.unit()) {
            case PIXELS -> pixels(property) ? value : value * 16;
            case BLOCKS -> pixels(property) ? value / 16 : value;
            default -> value;
        };
    }

    static String unitSuffix(EncyclopediaProperty<?> property) {
        return switch (property.unit()) {
            case PIXELS, BLOCKS -> pixels(property) ? " px" : " " + UiText.text("blocks");
            case TICKS -> " " + UiText.text("ticks");
            case NONE -> "";
        };
    }

    static String number(EncyclopediaProperty<?> property, double stored) {
        return MetricValue.format(round(toShown(property, stored)));
    }

    private static double round(double value) {
        return Math.round(value * 10_000) / 10_000.0;
    }

    /** A value as the table and details show it, in the chosen unit. */
    static String display(EncyclopediaProperty<?> property, MetricValue value) {
        if (!value.available() || property.kind() != EncyclopediaProperty.Kind.NUMBER)
            return value.display();
        if (property.unit() != EncyclopediaProperty.Unit.PIXELS
                && property.unit() != EncyclopediaProperty.Unit.BLOCKS) return value.display();
        boolean native_ =
                property.unit() == EncyclopediaProperty.Unit.PIXELS
                        ? pixels(property)
                        : !pixels(property);
        if (native_) return value.display();
        if (!value.samples().isEmpty())
            return String.join(
                    ", ",
                    value.samples().stream().map(sample -> number(property, sample)).toList());
        return value.min() == value.max()
                ? number(property, value.min())
                : number(property, value.min()) + "–" + number(property, value.max());
    }

    static int color(EncyclopediaProperty<?> property, MetricValue value) {
        if (!value.available()) return MUTED;
        // No is the usual answer, not an error: only Yes stands out.
        if (property.kind() == EncyclopediaProperty.Kind.FLAG) return value.yes() ? GREEN : MUTED;
        return TEXT;
    }

    // Sorting and columns.

    /** Orders the rows; the columns stay where the reader put them. */
    void setSort(EncyclopediaProperty<?> property, boolean descending) {
        sort = property;
        this.descending = descending;
        rebuild();
    }

    boolean isColumn(EncyclopediaProperty<?> property) {
        return chosen.getOrDefault(property, false);
    }

    /** The shown columns in order, before fitting them to the width. */
    List<EncyclopediaProperty<?>> visibleColumns() {
        return chosen.entrySet().stream()
                .filter(Map.Entry::getValue)
                .map(Map.Entry::getKey)
                .toList();
    }

    /** Columns that fit beside the names from the first one on. */
    int fittingColumns() {
        return fit(visibleColumns(), 0).size();
    }

    /** Shows or hides a property's column; hiding the sorted column clears its sort. */
    void showColumn(EncyclopediaProperty<?> property, boolean show) {
        chosen.put(property, show);
        if (!show) clearSort(property);
        rebuild();
    }

    /** Moves a property {@code delta} places among visible columns (or among all if hidden). */
    void moveProperty(EncyclopediaProperty<?> property, int delta) {
        var order = new ArrayList<>(chosen.keySet());
        if (!order.contains(property) || delta == 0) return;
        if (isColumn(property)) {
            var visible = visibleColumns();
            int index = visible.indexOf(property);
            int target = Math.clamp(index + delta, 0, visible.size() - 1);
            if (index < 0 || target == index) return;
            var anchor = visible.get(target);
            order.remove(property);
            int anchorIndex = order.indexOf(anchor);
            order.add(delta > 0 ? anchorIndex + 1 : anchorIndex, property);
        } else {
            int index = order.indexOf(property);
            int target = Math.clamp(index + delta, 0, order.size() - 1);
            if (target == index) return;
            order.remove(index);
            order.add(target, property);
        }
        var shown = new LinkedHashMap<>(chosen);
        chosen.clear();
        for (var key : order) chosen.put(key, shown.get(key));
        rebuild();
    }

    /** Wide enough for the label and a sort arrow, so headers rarely shorten. */
    private int columnWidth(EncyclopediaProperty<?> property) {
        return Math.clamp(
                font.width(property.label()) + font.width(" ▾") + MENU_WIDTH + 6, 50, 122);
    }

    private int minimumNameWidth() {
        return detailsOpen && !compact ? 64 : 96;
    }

    /**
     * Columns from {@code from} that fit beside the names. Room is kept for the "› n" marker when
     * some scroll off, and the first column narrows rather than leave the table without one.
     */
    private List<Column> fit(List<EncyclopediaProperty<?>> columns, int from) {
        int available = tableWidth - PocketList.ROW_INSETS - ICON_WIDTH - minimumNameWidth();
        int total = 0;
        for (int i = from; i < columns.size(); i++) total += columnWidth(columns.get(i));
        if (total > available) available -= OVERFLOW_ROOM;
        List<Column> fitted = new ArrayList<>();
        int used = 0;
        for (int i = from; i < columns.size(); i++) {
            int width = columnWidth(columns.get(i));
            if (used + width > available) {
                if (fitted.isEmpty() && available >= 36)
                    fitted.add(new Column(columns.get(i), 0, available));
                break;
            }
            fitted.add(new Column(columns.get(i), used, width));
            used += width;
        }
        return fitted;
    }

    /**
     * Columns sit right after the names, which take what the longest shown name needs, so values
     * stay next to what they describe instead of across an empty gap.
     */
    private void layoutColumns() {
        var columns = visibleColumns();
        columnScroll = Math.clamp(columnScroll, 0, Math.max(0, columns.size() - 1));
        var fitted = fit(columns, columnScroll);
        int used = fitted.isEmpty() ? 0 : fitted.getLast().x() + fitted.getLast().width();
        boolean overflows = columnScroll + fitted.size() < columns.size();
        // Wider names must not take the room kept for the "› n" marker.
        int room =
                tableWidth
                        - PocketList.ROW_INSETS
                        - ICON_WIDTH
                        - used
                        - (overflows ? OVERFLOW_ROOM : 0);
        int longest = minimumNameWidth();
        for (R row : results()) longest = Math.max(longest, font.width(name(row)) + 26);
        // Capped, so values stay near short names; a cut name shows whole on hover.
        nameWidth = fitted.isEmpty() ? room : Math.min(room, Math.min(longest, MAX_NAME_WIDTH));
        List<Column> placed = new ArrayList<>();
        for (Column column : fitted)
            placed.add(
                    new Column(
                            column.property(),
                            ICON_WIDTH + nameWidth + column.x(),
                            column.width()));
        layoutColumns = placed;
        overflowLeft = columnScroll;
        overflowRight = columns.size() - columnScroll - fitted.size();
    }

    private List<R> sorted(List<R> rows) {
        Comparator<R> byName = Comparator.comparing(row -> name(row).toLowerCase(Locale.ROOT));
        Comparator<R> order;
        if (sort == null) order = descending ? byName.reversed() : byName;
        else {
            var property = sort;
            // Unordered choices, such as map colors, sort by name; numbers and tiers by value.
            Comparator<R> byValue =
                    property.kind() == EncyclopediaProperty.Kind.CHOICE && !property.ordered()
                            ? Comparator.comparing(
                                    row ->
                                            optionLabel(property, (int) value(row, property).min())
                                                    .toLowerCase(Locale.ROOT))
                            : Comparator.comparingDouble(row -> value(row, property).min());
            if (descending) byValue = byValue.reversed();
            order =
                    Comparator.<R, Boolean>comparing(row -> !value(row, sort).available())
                            .thenComparing(byValue)
                            .thenComparing(byName);
        }
        if (sort == null && !query.isBlank()) {
            String exact = query.strip().toLowerCase(Locale.ROOT);
            order =
                    Comparator.<R, Boolean>comparing(
                                    row ->
                                            !name(row).toLowerCase(Locale.ROOT).equals(exact)
                                                    && !id(row).endsWith(":" + exact))
                            .thenComparing(order);
        }
        return rows.stream().sorted(order.thenComparing(this::id)).toList();
    }

    // Table.

    void refreshTable() {
        if (table == null) return;
        double scroll = table.scrollAmount();
        layoutColumns();
        rebuildHeaderButtonsIfChanged();
        shown = sorted(results());
        if (warningButton != null) warningButton.active = warningButton.visible && searchComplete();
        // A search fills in over several ticks, so only a finished one can drop the selection.
        if (selected != null
                && searchComplete()
                && shown.stream().noneMatch(row -> same(row, selected))) {
            selected = null;
            detailsOpen = false;
            refreshDetails();
            updateVisibility();
            // The table takes back the details' half, on the next tick: this can run mid-init.
            relayout = true;
        }
        List<PocketList.Row> rows = new ArrayList<>();
        var families = sort == null ? families(shown) : null;
        if (families != null) {
            for (var family : families) {
                if (family.members().size() > 1) rows.add(familyRow(family));
                if (family.members().size() == 1 || expandedFamilies.contains(family.key()))
                    for (R row : family.members())
                        rows.add(entryRow(row, family.members().size() > 1));
            }
        } else for (R row : shown) rows.add(entryRow(row, false));
        if (shown.isEmpty()) {
            if (searchComplete()) rows.addAll(emptyRows());
            else rows.add(EncyclopediaRows.text(font, table, UiText.mark("Indexing…"), MUTED));
        }
        table.populate(rows);
        table.setScrollAmount(scroll);
    }

    private PocketList.Row entryRow(R row, boolean nested) {
        Button button =
                new Button(
                        0,
                        0,
                        100,
                        ROW_HEIGHT - 1,
                        Component.literal(name(row)),
                        ignored -> open(row),
                        narration -> narration.get()) {
                    @Override
                    protected void extractContents(
                            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                        boolean active = selected != null && same(row, selected) && detailsOpen;
                        drawRow(
                                this,
                                graphics,
                                mouseX,
                                mouseY,
                                active,
                                nested ? 8 : 0,
                                name(row),
                                null);
                        icon(graphics, row, getX() + (nested ? 10 : 2), getY() + 1);
                        for (Column column : layoutColumns) {
                            MetricValue value = value(row, column.property());
                            cell(
                                    graphics,
                                    isHovered(),
                                    mouseX,
                                    mouseY,
                                    getX() + column.x(),
                                    getY(),
                                    column.width(),
                                    cellText(column.property(), value),
                                    color(column.property(), value));
                        }
                    }
                };
        return EncyclopediaRows.tableRow(button).withFocusKey(id(row));
    }

    private PocketList.Row familyRow(Family<R> family) {
        boolean expanded = expandedFamilies.contains(family.key());
        Button button =
                new Button(
                        0,
                        0,
                        100,
                        ROW_HEIGHT - 1,
                        UiText.component(
                                "%s (%s)", UiText.text(family.label()), family.members().size()),
                        ignored -> {
                            if (expandedFamilies.remove(family.key())) {
                                refreshTable();
                                return;
                            }
                            // Unfolding also opens the family's main member, so a family row
                            // leads to details like any other row. Compact details would cover
                            // the members just unfolded, so there it only unfolds.
                            expandedFamilies.add(family.key());
                            refreshTable();
                            if (!compact) open(representative(family));
                        },
                        narration -> narration.get()) {
                    @Override
                    protected void extractContents(
                            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                        drawRow(
                                this,
                                graphics,
                                mouseX,
                                mouseY,
                                false,
                                0,
                                UiText.format(
                                        "%s (%s)",
                                        UiText.text(family.label()), family.members().size()),
                                expanded);
                        icon(graphics, family.members().getFirst(), getX() + 2, getY() + 1);
                        for (Column column : layoutColumns) {
                            String text = null;
                            int color = TEXT;
                            for (R member : family.members()) {
                                MetricValue value = value(member, column.property());
                                String shown = cellText(column.property(), value);
                                if (text == null) {
                                    text = shown;
                                    color = color(column.property(), value);
                                } else if (!text.equals(shown)) {
                                    text = UiText.text("varies");
                                    color = MUTED;
                                    break;
                                }
                            }
                            cell(
                                    graphics,
                                    isHovered(),
                                    mouseX,
                                    mouseY,
                                    getX() + column.x(),
                                    getY(),
                                    column.width(),
                                    text,
                                    color);
                        }
                    }
                };
        return EncyclopediaRows.tableRow(button).withFocusKey(List.of("family", family.key()));
    }

    /** The member named like the family, such as Anvil among the anvils, else the first. */
    private R representative(Family<R> family) {
        for (R member : family.members())
            if (name(member).equalsIgnoreCase(UiText.text(family.label()))) return member;
        return family.members().getFirst();
    }

    private void drawRow(
            Button button,
            GuiGraphicsExtractor graphics,
            int mouseX,
            int mouseY,
            boolean active,
            int indent,
            String name,
            Boolean expanded) {
        PocketStyle.row(
                graphics,
                button.getX(),
                button.getY(),
                button.getWidth(),
                button.getHeight(),
                button.isHovered(),
                active);
        if (active)
            graphics.fill(
                    button.getX(), button.getY(), button.getX() + 2, button.getBottom(), AMBER);
        if (button.isFocused() && minecraft.getLastInputType().isKeyboard())
            graphics.outline(
                    button.getX(),
                    button.getY(),
                    button.getWidth(),
                    button.getHeight(),
                    PocketStyle.SIGNAL);
        int textX = button.getX() + ICON_WIDTH + indent;
        int textWidth = nameWidth - indent - 4 - (expanded == null ? 0 : 10);
        String shown = PocketStyle.fit(font, name, textWidth);
        graphics.text(font, shown, textX, button.getY() + 6, TEXT, false);
        // The full name only when it is cut short; the details header has the rest.
        if (button.isHovered() && mouseX < textX + nameWidth - indent && !shown.equals(name))
            EncyclopediaStyle.tooltip(graphics, font, mouseX, mouseY, name);
        if (expanded != null)
            PocketStyle.chevron(
                    graphics,
                    button.getX() + ICON_WIDTH + nameWidth - 8,
                    button.getY() + 9,
                    expanded,
                    MUTED);
    }

    /**
     * A value as a table cell shows it: numbers rounded to two decimals (three below 1) with
     * grouped thousands, such as 3,600,000.75. Worded values, such as "Never sent", stay.
     */
    static String cellText(EncyclopediaProperty<?> property, MetricValue value) {
        String shown = display(property, value);
        if (property.kind() != EncyclopediaProperty.Kind.NUMBER || !value.available()) return shown;
        // A range, or a few samples.
        String separator = shown.contains(", ") ? ", " : "–";
        String[] parts = shown.split(separator, -1);
        var rounded = new ArrayList<String>();
        for (String part : parts) {
            double number;
            try {
                number = Double.parseDouble(part);
            } catch (NumberFormatException exception) {
                return shown;
            }
            double scale = Math.abs(number) >= 1 ? 100 : 1000;
            double cut = Math.round(number * scale) / scale;
            if (cut == 0) cut = 0;
            String text = String.format(Locale.ROOT, "%,.3f", cut);
            text = text.replaceAll("0+$", "").replaceAll("\\.$", "");
            rounded.add(text);
        }
        return String.join(separator, rounded);
    }

    private void cell(
            GuiGraphicsExtractor graphics,
            boolean hovered,
            int mouseX,
            int mouseY,
            int x,
            int y,
            int width,
            String text,
            int color) {
        graphics.fill(x, y + 3, x + 1, y + ROW_HEIGHT - 4, LINE);
        String fitted = PocketStyle.fit(font, text, width - 8);
        if (hovered && mouseX >= x && mouseX < x + width && !text.equals(fitted))
            EncyclopediaStyle.tooltip(graphics, font, mouseX, mouseY, text);
        graphics.text(font, fitted, x + width - 4 - font.width(fitted), y + 6, color, false);
    }

    // Details.

    /** The command that gives or summons the row's entry, without a slash, or null for none. */
    protected String giveCommand(R row) {
        return null;
    }

    /** What the give button says, such as "Give" or "Summon". */
    protected String giveLabel() {
        return UiText.mark("Give");
    }

    /** Why the selected entry has no give command. */
    protected String giveUnavailable() {
        return UiText.mark("This block has no item.");
    }

    /** What the give button says once used, such as "Given". */
    protected String givenLabel() {
        return UiText.mark("Given");
    }

    private void give() {
        String command = selected == null ? null : giveCommand(selected);
        if (command == null || !canRun(command)) return;
        minecraft.player.connection.sendCommand(command);
        Component done = UiText.component(givenLabel());
        give.setMessage(done);
        minecraft.getNarrator().saySystemNow(done);
    }

    /** Whether the server lets the player run the command's root, such as /give with cheats. */
    private boolean canRun(String command) {
        if (minecraft.player == null) return false;
        var root = minecraft.player.connection.getCommands().getRoot();
        return root.getChild(command.substring(0, command.indexOf(' '))) != null;
    }

    /** The give button works only in a world that allows the command, and says why not. */
    private void updateGive() {
        if (give == null) return;
        String command = selected == null ? null : giveCommand(selected);
        give.active = command != null && canRun(command);
        give.setTooltip(
                give.active
                        ? null
                        : Tooltip.create(
                                UiText.component(
                                        command == null
                                                ? giveUnavailable()
                                                : minecraft.player == null
                                                        ? "Join a world to use this."
                                                        : "Needs cheats or operator permission.")));
    }

    /** Rebuilds the screen with keyboard focus kept on the table row that had it. */
    private void rebuildKeepingFocus() {
        PocketList.Row focusedRow = getFocused() == table ? table.getFocused() : null;
        Object focusKey = focusedRow == null ? null : focusedRow.focusKey();
        rebuild();
        if (focusKey != null) focusRow(focusKey);
    }

    private void open(R row) {
        boolean wasOpen = detailsOpen;
        rememberSection();
        selected = row;
        detailsOpen = true;
        rowSelected(row);
        if (copyId != null) copyId.setMessage(UiText.component("Copy ID"));
        if (give != null) give.setMessage(UiText.component(giveLabel()));
        // Opening the pane rebuilds the screen; keyboard focus stays on the row that opened it.
        if (!wasOpen) rebuildKeepingFocus();
        else refreshDetails();
        if (compact) setFocused(details);
    }

    private void focusRow(Object key) {
        for (PocketList.Row row : table.children())
            if (Objects.equals(key, row.focusKey()) && !row.children().isEmpty()) {
                setFocused(table);
                table.setFocused(row);
                row.setFocused(row.children().getFirst());
                return;
            }
    }

    void closeDetails() {
        detailsOpen = false;
        rebuild();
        setFocused(table);
    }

    /** Rebuilds the details where the reader is, such as when drops arrive from the server. */
    protected void refreshDetailsInPlace() {
        if (details == null) return;
        double scroll = details.scrollAmount();
        refreshDetails();
        details.setScrollAmount(scroll);
    }

    /** Rebuilds the details for {@link #selected}, landing in the section the reader was in. */
    protected void refreshDetails() {
        if (details == null) return;
        for (Button button : jumpButtons) removeWidget(button);
        jumpButtons.clear();
        if (warningButton != null) removeWidget(warningButton);
        warningButton = null;
        if (selected == null || !detailsOpen) {
            details.populate(List.of());
            updateVisibility();
            return;
        }
        List<Section> sections = sections(selected);
        // Jump bar, then an optional warning, then the rows.
        int y = detailY() + 26;
        int x = detailLeft;
        int available = detailWidth;
        int tabsWidth = 1;
        for (Section part : sections)
            tabsWidth += Math.max(28, font.width(UiText.component(part.title())) + 10) - 1;
        sectionMenu = null;
        if (tabsWidth > available) {
            // Tabs that would wrap become one menu of sections.
            var titles = new LinkedHashMap<String, String>();
            for (Section part : sections) titles.put(UiText.text(part.title()), part.title());
            sectionMenu =
                    addRenderableWidget(
                            CategoryDropdownScreen.button(
                                    this,
                                    UiText.text("Section"),
                                    List.copyOf(titles.keySet()),
                                    UiText.text(readingSection()),
                                    choice -> jumpTo(titles.get(choice)),
                                    detailLeft,
                                    y,
                                    Math.min(available, 160)));
            jumpButtons.add(sectionMenu);
        }
        for (Section part : sectionMenu == null ? sections : List.<Section>of()) {
            Component label = UiText.component(part.title());
            int buttonWidth = Math.max(28, font.width(label) + 10);
            Button jump =
                    addRenderableWidget(
                            PocketStyle.button(label, button -> jumpTo(part.title()))
                                    .segment()
                                    .bounds(x, y, buttonWidth, CONTROL_HEIGHT)
                                    .build());
            // The tab of the section being read, following the scroll.
            PocketStyle.selected(jump, () -> part.title().equals(readingSection()));
            jumpButtons.add(jump);
            x += buttonWidth - 1;
        }
        y += CONTROL_HEIGHT + 4;
        Warning warning = warning(selected);
        if (warning != null) {
            int buttonWidth = font.width(UiText.component(warning.action())) + 12;
            warningButton =
                    addRenderableWidget(
                            PocketStyle.button(
                                            UiText.component(warning.action()),
                                            button -> warning.run().run())
                                    .bounds(
                                            detailLeft + detailWidth - buttonWidth,
                                            y,
                                            buttonWidth,
                                            CONTROL_HEIGHT)
                                    .build());
            y += CONTROL_HEIGHT + 4;
        }
        detailsTop = y;
        details.updateSizeAndPosition(
                detailWidth, Math.max(28, bottom - detailsTop), detailLeft, detailsTop);
        List<PocketList.Row> rows = new ArrayList<>();
        int last = 0;
        for (Section part : sections) {
            var heading =
                    EncyclopediaRows.heading(font, part.title())
                            .withFocusKey("section:" + part.title());
            rows.add(heading);
            rows.addAll(part.rows());
            last = heading.height();
            for (var row : part.rows()) last += row.height();
        }
        // Room after the last section, so jumping to it brings its heading to the top too.
        // The list's scroll range is its content plus 4, less its height.
        int room = details.getHeight() - last;
        if (room > 0)
            rows.add(new PocketList.Row(room, (row, graphics, mouseX, mouseY, hover, d) -> {}));
        details.populate(rows);
        scrollToSection(sections, section);
        if (sectionMenu != null) sectionMenu.setMessage(UiText.component(readingSection()));
        scrolledFor = selected;
        updateVisibility();
    }

    private String readingSection() {
        String current = details == null ? null : currentSection();
        return current == null ? section : current;
    }

    private void rememberSection() {
        if (details == null || selected == null || !detailsOpen) return;
        String current = currentSection();
        if (current != null) section = current;
    }

    /** The section whose heading is at or above the top of the visible details. */
    private String currentSection() {
        double scroll = details.scrollAmount();
        String found = null;
        int y = 0;
        for (var child : details.children()) {
            Object key = child.focusKey();
            if (key instanceof String text && text.startsWith("section:")) {
                if (y <= scroll + 2 || found == null) found = text.substring(8);
                else break;
            }
            y += child.height();
        }
        return found;
    }

    private void scrollToSection(List<Section> sections, String title) {
        if (title.isEmpty() || sections.stream().noneMatch(part -> part.title().equals(title))) {
            section = sections.isEmpty() ? "" : sections.getFirst().title();
            details.setScrollAmount(0);
            return;
        }
        int y = 0;
        for (var child : details.children()) {
            if (("section:" + title).equals(child.focusKey())) break;
            y += child.height();
        }
        details.setScrollAmount(y);
        section = title;
    }

    private void jumpTo(String title) {
        section = title;
        int y = 0;
        for (var child : details.children()) {
            if (("section:" + title).equals(child.focusKey())) break;
            y += child.height();
        }
        details.setScrollAmount(y);
    }

    /** Detail cells: the label, the value in the chosen unit, and the explanation. */
    EncyclopediaRows.Cell cell(EncyclopediaProperty<?> property, MetricValue value, String note) {
        return cell(property, value, note, false);
    }

    /** {@code varies}: the note says how spawned entries differ, which a tilde marks. */
    EncyclopediaRows.Cell cell(
            EncyclopediaProperty<?> property, MetricValue value, String note, boolean varies) {
        String shown = display(property, value);
        boolean length =
                property.unit() == EncyclopediaProperty.Unit.PIXELS
                        || property.unit() == EncyclopediaProperty.Unit.BLOCKS;
        if (value.available() && length && property.kind() == EncyclopediaProperty.Kind.NUMBER)
            shown += unitSuffix(property);
        // "~": the value changes when one spawns. Drops keep "*" for a condition.
        if (value.available() && varies && !note.isEmpty()) shown += " ~";
        String tooltip = property.description();
        if (!note.isEmpty()) tooltip = tooltip.isEmpty() ? note : tooltip + "\n" + note;
        return new EncyclopediaRows.Cell(property.label(), shown, color(property, value), tooltip);
    }

    // Input and drawing.

    private int suggestionAt(double x, double y) {
        var box = suggestionBox();
        if (!box.containsPoint((int) x, (int) y)) return -1;
        int index = Math.floorDiv((int) y - box.top() - 2, SUGGESTION_HEIGHT);
        return index >= 0 && index < suggestions.size() ? index : -1;
    }

    @Override
    public void mouseMoved(double x, double y) {
        if (suggestionsShown()) {
            int index = suggestionAt(x, y);
            if (index >= 0) suggestion = index;
        }
        super.mouseMoved(x, y);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (suggestionsShown()) {
            var box = suggestionBox();
            if (box.containsPoint((int) event.x(), (int) event.y())) {
                int index = suggestionAt(event.x(), event.y());
                if (index >= 0) applySuggestion(index);
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    private List<Object> currentHeaderKey() {
        var key = new ArrayList<Object>(layoutColumns.size() * 3 + 3);
        key.add(nameWidth);
        key.add(overflowLeft);
        key.add(overflowRight);
        for (Column column : layoutColumns) {
            key.add(column.property());
            key.add(column.x());
            key.add(column.width());
        }
        return key;
    }

    private void rebuildHeaderButtonsIfChanged() {
        var key = currentHeaderKey();
        if (key.equals(headerLayoutKey)) return;
        rebuildHeaderButtons();
    }

    private void rebuildHeaderButtons() {
        String restoreKey = null;
        for (HeaderButton button : headerButtons) {
            if (button.isFocused()) restoreKey = button.focusKey;
            removeWidget(button);
        }
        headerButtons.clear();
        headerLayoutKey = currentHeaderKey();
        int rowLeft = left + 5;
        int y = headerY;
        boolean tableVisible = !compact || !detailsOpen;

        int nameButtonWidth = Math.max(20, nameWidth - (overflowLeft > 0 ? 14 : 0));
        HeaderButton nameButton =
                new HeaderButton(
                        "name",
                        rowLeft + ICON_WIDTH,
                        y,
                        nameButtonWidth,
                        HEADER_HEIGHT,
                        UiText.component("Name"),
                        ignored -> setSort(null, sort == null && !descending),
                        ignored -> UiText.component("Sort by name"),
                        (graphics, button, mouseX, mouseY) -> {
                            boolean sorted = sort == null;
                            String label =
                                    UiText.text("Name")
                                            + (sorted ? (descending ? " ▾" : " ▴") : "");
                            String shown = PocketStyle.fit(font, label, button.getWidth() - 2);
                            graphics.text(
                                    font,
                                    shown,
                                    button.getX(),
                                    button.getY() + (HEADER_HEIGHT - 8) / 2,
                                    sorted ? TEXT : MUTED,
                                    false);
                        },
                        null);
        nameButton.setTooltip(Tooltip.create(UiText.component("Click to sort by name")));
        addHeaderButton(nameButton, tableVisible);

        if (overflowLeft > 0) {
            HeaderButton prev =
                    new HeaderButton(
                            "overflow-left",
                            rowLeft + ICON_WIDTH + nameWidth - 13,
                            y,
                            13,
                            HEADER_HEIGHT,
                            Component.literal("‹"),
                            ignored -> {
                                columnScroll--;
                                refreshTable();
                            },
                            ignored -> UiText.component("Previous columns"),
                            (graphics, button, mouseX, mouseY) ->
                                    graphics.text(
                                            font,
                                            "‹",
                                            button.getX() + 4,
                                            button.getY() + (HEADER_HEIGHT - 8) / 2,
                                            AMBER,
                                            false),
                            null);
            prev.setTooltip(Tooltip.create(UiText.component("Previous columns (Shift+scroll)")));
            addHeaderButton(prev, tableVisible);
        }

        for (Column column : layoutColumns) {
            var property = column.property();
            int colX = rowLeft + column.x();
            HeaderButton filterIcon =
                    new HeaderButton(
                            "filter:" + property.id(),
                            colX + 1,
                            y,
                            MENU_WIDTH,
                            HEADER_HEIGHT,
                            UiText.component("Filter %s", property.label()),
                            ignored -> editProperty(property),
                            ignored -> {
                                PropertyFilter filter = filter(property);
                                return filter.active()
                                        ? UiText.component(
                                                "Filter and edit %s: %s",
                                                property.label(), condition(property, filter))
                                        : UiText.component("Filter and edit %s", property.label());
                            },
                            (graphics, button, mouseX, mouseY) -> {
                                boolean filtered = filter(property).active();
                                boolean active =
                                        button.isHovered()
                                                || (button.isFocused()
                                                        && minecraft
                                                                .getLastInputType()
                                                                .isKeyboard());
                                int color = filtered ? AMBER : active ? TEXT : MUTED;
                                drawFilterIcon(
                                        graphics,
                                        button.getX() + button.getWidth() / 2,
                                        button.getY() + button.getHeight() / 2,
                                        color);
                                if (button.isHovered()) {
                                    PropertyFilter filter = filter(property);
                                    String tip =
                                            filter.active()
                                                    ? UiText.format(
                                                            "Filter & column settings (%s)",
                                                            condition(property, filter))
                                                    : UiText.text("Filter & column settings");
                                    EncyclopediaStyle.tooltip(graphics, font, mouseX, mouseY, tip);
                                }
                            },
                            () -> editProperty(property));
            addHeaderButton(filterIcon, tableVisible);

            HeaderButton sortButton =
                    new HeaderButton(
                            "sort:" + property.id(),
                            colX + 1 + MENU_WIDTH,
                            y,
                            Math.max(12, column.width() - MENU_WIDTH - 1),
                            HEADER_HEIGHT,
                            Component.literal(property.label()),
                            ignored -> setSort(property, sort == property ? !descending : true),
                            ignored ->
                                    sort == property
                                            ? UiText.component(
                                                    "Sort by %s, currently %s",
                                                    property.label(),
                                                    direction(property, descending))
                                            : UiText.component("Sort by %s", property.label()),
                            (graphics, button, mouseX, mouseY) -> {
                                boolean sorted = property == sort;
                                boolean filtered = filter(property).active();
                                String label = property.label();
                                String suffix = sorted ? (descending ? " ▾" : " ▴") : "";
                                String text =
                                        PocketStyle.fit(
                                                        font,
                                                        label,
                                                        button.getWidth() - 4 - font.width(suffix))
                                                + suffix;
                                graphics.text(
                                        font,
                                        text,
                                        button.getRight() - 4 - font.width(text),
                                        button.getY() + (HEADER_HEIGHT - 8) / 2,
                                        sorted ? TEXT : filtered ? AMBER : MUTED,
                                        false);
                                if (button.isHovered()) {
                                    String unit = unitSuffix(property).strip();
                                    EncyclopediaStyle.tooltip(
                                            graphics,
                                            font,
                                            mouseX,
                                            mouseY,
                                            text.startsWith(label) ? "" : label,
                                            property.description(),
                                            unit.isEmpty() ? "" : UiText.format("In %s.", unit),
                                            UiText.text("Click to sort · Right-click to filter"));
                                }
                            },
                            () -> editProperty(property));
            addHeaderButton(sortButton, tableVisible);
        }

        if (overflowRight > 0) {
            String more = UiText.format("› %s", overflowRight);
            HeaderButton next =
                    new HeaderButton(
                            "overflow-right",
                            left + tableWidth - OVERFLOW_ROOM,
                            y,
                            OVERFLOW_ROOM,
                            HEADER_HEIGHT,
                            Component.literal(more),
                            ignored -> {
                                columnScroll++;
                                refreshTable();
                            },
                            ignored ->
                                    UiText.component(
                                            overflowRight == 1
                                                    ? "%s more column"
                                                    : "%s more columns",
                                            overflowRight),
                            (graphics, button, mouseX, mouseY) ->
                                    graphics.text(
                                            font,
                                            more,
                                            button.getRight() - 4 - font.width(more),
                                            button.getY() + (HEADER_HEIGHT - 8) / 2,
                                            AMBER,
                                            false),
                            null);
            next.setTooltip(
                    Tooltip.create(
                            UiText.component(
                                    overflowRight == 1
                                            ? "%s more column (Shift+scroll)"
                                            : "%s more columns (Shift+scroll)",
                                    overflowRight)));
            addHeaderButton(next, tableVisible);
        }

        if (restoreKey != null) {
            for (HeaderButton button : headerButtons)
                if (restoreKey.equals(button.focusKey) && button.visible) {
                    setFocused(button);
                    break;
                }
        }
    }

    private void addHeaderButton(HeaderButton button, boolean visible) {
        button.visible = visible;
        button.active = visible;
        headerButtons.add(addRenderableWidget(button));
    }

    /** Crisp 3-bar filter icon (7×5 px), distinct from the sort triangles. */
    static void drawFilterIcon(GuiGraphicsExtractor graphics, int cx, int cy, int color) {
        graphics.fill(cx - 3, cy - 2, cx + 4, cy - 1, color);
        graphics.fill(cx - 2, cy, cx + 3, cy + 1, color);
        graphics.fill(cx - 1, cy + 2, cx + 2, cy + 3, color);
    }

    private final class HeaderButton extends Button {
        final String focusKey;
        private final HeaderDrawer drawer;
        private final Runnable rightClick;

        HeaderButton(
                String focusKey,
                int x,
                int y,
                int width,
                int height,
                Component label,
                OnPress press,
                CreateNarration narration,
                HeaderDrawer drawer,
                Runnable rightClick) {
            super(x, y, width, height, label, press, narration);
            this.focusKey = focusKey;
            this.drawer = drawer;
            this.rightClick = rightClick;
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
            if (visible
                    && active
                    && event.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT
                    && rightClick != null
                    && isMouseOver(event.x(), event.y())) {
                playDownSound(minecraft.getSoundManager());
                rightClick.run();
                return true;
            }
            return super.mouseClicked(event, doubleClick);
        }

        @Override
        protected void extractContents(
                GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            boolean focused = isFocused() && minecraft.getLastInputType().isKeyboard();
            if (isHovered() || focused)
                graphics.fill(getX(), getY(), getRight(), getBottom() - 1, PocketStyle.HOVER_WASH);
            if (focused)
                graphics.outline(getX(), getY(), getWidth(), getHeight() - 1, PocketStyle.SIGNAL);
            drawer.draw(graphics, this, mouseX, mouseY);
        }
    }

    @FunctionalInterface
    private interface HeaderDrawer {
        void draw(GuiGraphicsExtractor graphics, Button button, int mouseX, int mouseY);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        if (suggestionsShown() && suggestionBox().containsPoint((int) x, (int) y)) return true;
        boolean overTable =
                table != null
                        && table.visible
                        && x >= left
                        && x < left + tableWidth
                        && y >= headerY
                        && y < bottom;
        boolean sideways = scrollX != 0 || minecraft.hasShiftDown() && scrollY != 0;
        if (overTable && sideways && overflowLeft + overflowRight > 0) {
            double amount = scrollX != 0 ? -scrollX : -scrollY;
            columnScroll += amount > 0 ? 1 : -1;
            refreshTable();
            return true;
        }
        return super.mouseScrolled(x, y, scrollX, scrollY);
    }

    /** The #word being typed at the end of the search, or null. */
    private String typedTag() {
        if (query.isEmpty() || query.endsWith(" ")) return null;
        String word = query.substring(query.lastIndexOf(' ') + 1);
        return EncyclopediaTags.tagWord(word) ? word : null;
    }

    /**
     * Shows the entries in a tag: the search becomes that tag. Compact details step aside so the
     * table shows them.
     */
    void searchTag(String tag) {
        search.setValue(tag + " ");
        if (compact && detailsOpen) closeDetails();
    }

    /** For tests: whether the details replace the table instead of sitting beside it. */
    public boolean compactLayout() {
        return compact;
    }

    /** For tests: the sections menu that stands in for tabs too wide for the details, or null. */
    public Button sectionMenu() {
        return sectionMenu;
    }

    /** For tests: the middle of a shown column's filter icon button, in GUI pixels, or null. */
    public double[] headerMenu(EncyclopediaProperty<?> property) {
        for (Column column : layoutColumns)
            if (column.property() == property)
                return new double[] {
                    (table == null ? left + 5 : table.getRowLeft())
                            + column.x()
                            + 1
                            + MENU_WIDTH / 2.0,
                    headerY + HEADER_HEIGHT / 2.0
                };
        return null;
    }

    /** For tests: the tags offered for the #word being typed. */
    public List<String> suggestionNames() {
        return suggestions.stream().map(EncyclopediaTags.Suggestion::name).toList();
    }

    private void updateSuggestions() {
        String word = typedTag();
        suggestions = word == null ? List.of() : tagSuggestions(word);
        suggestion = 0;
        if (!suggestions.isEmpty() && ReadableText.narratorOn()) narrateSuggestion();
    }

    private void narrateSuggestion() {
        if (!ReadableText.narratorOn() || suggestions.isEmpty()) return;
        var tag = suggestions.get(suggestion);
        minecraft
                .getNarrator()
                .saySystemNow(
                        UiText.component(
                                "%s, %s of %s", tag.name(), suggestion + 1, suggestions.size()));
    }

    /** Puts the chosen tag in place of the word being typed, ready for the next word. */
    private void applySuggestion(int index) {
        String name = suggestions.get(index).name();
        String before = query.substring(0, query.lastIndexOf(' ') + 1);
        search.setValue(before + name + " ");
        search.moveCursorToEnd(false);
        suggestions = List.of();
    }

    private boolean suggestionsShown() {
        return !suggestions.isEmpty() && search.visible && search.isFocused();
    }

    private ScreenRectangle suggestionBox() {
        int width = Math.max(search.getWidth(), 180);
        return new ScreenRectangle(
                search.getX(),
                search.getBottom() + 1,
                width,
                suggestions.size() * SUGGESTION_HEIGHT + SUGGESTION_HINT_HEIGHT + 4);
    }

    private void drawSuggestions(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (!suggestionsShown()) return;
        graphics.nextStratum();
        var box = suggestionBox();
        graphics.fill(
                box.left(), box.top(), box.right(), box.bottom(), PocketStyle.SURFACE | 0xFF000000);
        graphics.outline(box.left(), box.top(), box.width(), box.height(), PocketStyle.LINE_STRONG);
        int hovered = suggestionAt(mouseX, mouseY);
        String word = typedTag();
        for (int i = 0; i < suggestions.size(); i++) {
            var tag = suggestions.get(i);
            int y = box.top() + 2 + i * SUGGESTION_HEIGHT;
            if (i == suggestion)
                graphics.fill(
                        box.left() + 1,
                        y,
                        box.right() - 1,
                        y + SUGGESTION_HEIGHT,
                        PocketStyle.RAISED_HOVER);
            // The tag in use, once the word names it exactly, is amber.
            boolean exact = tag.name().equalsIgnoreCase(word);
            String count = grouped(tag.size());
            String shown = PocketStyle.fit(font, tag.name(), box.width() - 16 - font.width(count));
            if (i == hovered && !shown.equals(tag.name()))
                EncyclopediaStyle.tooltip(graphics, font, mouseX, mouseY, tag.name());
            graphics.text(font, shown, box.left() + 5, y + 3, exact ? AMBER : TEXT, false);
            graphics.text(font, count, box.right() - 5 - font.width(count), y + 3, MUTED, false);
        }
        int hintY = box.top() + 2 + suggestions.size() * SUGGESTION_HEIGHT;
        graphics.fill(box.left() + 1, hintY, box.right() - 1, hintY + 1, LINE);
        graphics.text(
                font,
                PocketStyle.fit(font, UiText.text("Tab / Enter to apply · Esc"), box.width() - 10),
                box.left() + 5,
                hintY + 3,
                MUTED,
                false);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (suggestionsShown()) {
            switch (event.key()) {
                case GLFW.GLFW_KEY_DOWN -> {
                    suggestion = (suggestion + 1) % suggestions.size();
                    narrateSuggestion();
                    return true;
                }
                case GLFW.GLFW_KEY_UP -> {
                    suggestion = (suggestion + suggestions.size() - 1) % suggestions.size();
                    narrateSuggestion();
                    return true;
                }
                case GLFW.GLFW_KEY_TAB, GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                    applySuggestion(suggestion);
                    return true;
                }
                case GLFW.GLFW_KEY_ESCAPE -> {
                    suggestions = List.of();
                    return true;
                }
                default -> {}
            }
        }
        if (event.key() == GLFW.GLFW_KEY_ESCAPE && detailsOpen) {
            closeDetails();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        AppTabs.extractBar(graphics, width);
        clearSearch.visible = search.visible;
        boolean tableVisible = !compact || !detailsOpen;
        if (tableVisible) {
            graphics.text(font, countLine(), left + 2, countY, MUTED, false);
            drawHeader(graphics, mouseX, mouseY);
        }
        // The popup owns the pointer. Covered rows and headers must not show their tooltips.
        boolean covered = suggestionsShown() && suggestionBox().containsPoint(mouseX, mouseY);
        int x = covered ? -1 : mouseX, y = covered ? -1 : mouseY;
        if (detailsOpen && selected != null) drawDetailHeader(graphics, x, y);
        super.extractRenderState(graphics, x, y, delta);
        if (detailsOpen && selected != null && details != null && details.visible)
            drawDetailsOverlay(graphics, x, y);
        drawSuggestions(graphics, mouseX, mouseY);
    }

    /**
     * How many rows show, and the sort when no column header can show it: the sort arrow lives in
     * the header of the sorted column.
     */
    private String countLine() {
        if (!searchComplete()) return UiText.format("Indexing %s… %s%%", noun(), searchProgress());
        String text =
                shown.size() == total()
                        ? UiText.format("%s %s", grouped(total()), noun())
                        : UiText.format(
                                "%s of %s %s", grouped(shown.size()), grouped(total()), noun());
        if (sort != null && !layoutColumns.stream().anyMatch(column -> column.property() == sort))
            text =
                    UiText.format(
                            "%s, sorted by %s: %s",
                            text, sort.label(), direction(sort, descending));
        int room = (matchButton.visible ? matchButton.getX() : left + tableWidth) - left - 8;
        return PocketStyle.fit(font, text, room);
    }

    /** How a sort direction reads for the property's kind of value. */
    static String direction(EncyclopediaProperty<?> property, boolean descending) {
        if (property == null) return UiText.text(descending ? "Z to A" : "A to Z");
        return UiText.text(
                switch (property.kind()) {
                    case NUMBER -> descending ? "high to low" : "low to high";
                    case FLAG -> descending ? "yes first" : "no first";
                    case CHOICE ->
                            property.ordered()
                                    ? descending ? "highest first" : "lowest first"
                                    : descending ? "Z to A" : "A to Z";
                });
    }

    private void drawHeader(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int x = table == null ? left + 5 : table.getRowLeft(), y = headerY;
        graphics.fill(left, y + HEADER_HEIGHT - 1, left + tableWidth, y + HEADER_HEIGHT, LINE);
        // Header buttons draw the labels, filter icons, sort arrows and overflow markers;
        // draw matching vertical column hairlines so each filter icon reads inside its column.
        for (Column column : layoutColumns)
            graphics.fill(x + column.x(), y + 2, x + column.x() + 1, y + HEADER_HEIGHT - 2, LINE);
    }

    private void drawDetailHeader(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int x = compact ? closeDetails.getRight() + 8 : detailLeft, y = detailY() - 2;
        slot(graphics, x, y, 22);
        icon(graphics, selected, x + 3, y + 3);
        int textRight = give.getX() - 4;
        int textWidth = Math.max(12, textRight - x - 27);
        String entryName = name(selected);
        String shownName = PocketStyle.fit(font, entryName, textWidth);
        graphics.text(font, shownName, x + 27, y + 2, TEXT, false);
        String fullId = id(selected);
        String shortId = fullId.replace("minecraft:", "");
        String shownId = PocketStyle.fit(font, shortId, textWidth);
        graphics.text(font, shownId, x + 27, y + 13, MUTED, false);
        if (mouseX >= x + 27 && mouseX < textRight && mouseY >= y && mouseY < y + 22) {
            if (mouseY < y + 12 && !shownName.equals(entryName))
                graphics.setTooltipForNextFrame(font, Component.literal(entryName), mouseX, mouseY);
            else if (mouseY >= y + 12 && !shownId.equals(shortId))
                graphics.setTooltipForNextFrame(font, Component.literal(fullId), mouseX, mouseY);
        }
        Warning warning = warning(selected);
        if (warning != null && warningButton != null) {
            int wy = warningButton.getY();
            graphics.fill(detailLeft, wy, detailLeft + 2, wy + CONTROL_HEIGHT, AMBER);
            graphics.text(
                    font,
                    PocketStyle.fit(font, warning.text(), warningButton.getX() - detailLeft - 10),
                    detailLeft + 6,
                    wy + 5,
                    AMBER,
                    false);
        }
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }

    // For tests.

    public R selectedRow() {
        return selected;
    }

    public int matchingCount() {
        return shown.size();
    }

    public boolean indexingComplete() {
        return searchComplete() && !needsSearch;
    }

    public boolean detailsOpen() {
        return detailsOpen;
    }

    public Map<EncyclopediaProperty<?>, PropertyFilter> activeFilterMap() {
        return filters;
    }

    public String section() {
        return section;
    }

    /** For tests: the section whose tab is highlighted, following the scroll. */
    public String highlightedSection() {
        return readingSection();
    }

    /** Opens a row's details as a click would. */
    public void openRow(R row) {
        open(row);
    }

    public List<R> shownRows() {
        return shown;
    }
}
