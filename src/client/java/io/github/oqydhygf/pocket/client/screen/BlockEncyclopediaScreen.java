package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.EncyclopediaStyle.GROUPS;
import static io.github.oqydhygf.pocket.client.screen.EncyclopediaStyle.shape;
import static io.github.oqydhygf.pocket.client.screen.EncyclopediaStyle.slot;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.encyclopedia.BlockEncyclopedia;
import io.github.oqydhygf.pocket.client.encyclopedia.BlockMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.BlockReport;
import io.github.oqydhygf.pocket.client.encyclopedia.PropertyFilter;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.lwjgl.glfw.GLFW;

/** Two-pane field guide with full-width catalog and details views in compact windows. */
public final class BlockEncyclopediaScreen extends Screen {
    private static final String CONTEXT =
            UiText.mark(
                    "Isolated block with air neighbors, no block entity or entity context. Live-world values may differ. One block = 16 px.");
    private final Screen parent;
    private final BlockEncyclopedia encyclopedia = BlockEncyclopedia.instance();
    private final EnumMap<BlockMetric, PropertyFilter> filters = new EnumMap<>(BlockMetric.class);
    private String query = "";
    private boolean anyState;
    private BlockMetric sort;
    private boolean descending;
    private final Set<String> expandedFamilies = new HashSet<>();

    private enum DetailTab {
        PROPERTIES(UiText.mark("Properties")),
        SHAPE(UiText.mark("Shape"));
        final String label;

        DetailTab(String label) {
            this.label = label;
        }
    }

    private DetailTab detailTab = DetailTab.PROPERTIES;
    private String factGroup = UiText.mark("All");
    boolean showBoxes;
    private EncyclopediaDetails detailRows;
    private BlockEncyclopedia.Search searchJob;
    private BlockEncyclopedia.Match selected;
    private PocketList catalog;
    private PocketList details;
    private Button category;
    private int left, panelWidth, catalogWidth, detailLeft, detailWidth, bottom;
    private int displayedCount;
    private int catalogMatchCount;
    private int catalogRefreshTicks;
    private BlockState pendingState;
    private BlockEncyclopedia.Entry pendingEntry;
    private double pendingScroll;
    private boolean needsSearch = true;
    private Button filterButton;
    private Button clearFiltersButton;
    private Button sortButton;
    private EditBox search;
    private SearchClearButton clearSearch;
    private FilterChips filterChips;
    private int contentOffset;
    private boolean compact;
    private boolean compactDetails;
    private Button catalogTab;
    private Button reverseSort;
    private Button stateMode;
    private final List<Button> detailTabs = new ArrayList<>();

    public BlockEncyclopediaScreen(Screen parent) {
        super(UiText.component("Block Encyclopedia"));
        this.parent = parent;
    }

    @Override
    public void added() {
        if (parent instanceof PocketSettingsScreen settings) settings.remember(this);
    }

    @Override
    protected void init() {
        double catalogScroll = catalog == null ? 0 : catalog.scrollAmount();
        double detailsScroll = details == null ? 0 : details.scrollAmount();
        double chipsScroll = filterChips == null ? 0 : filterChips.scrollAmount();
        filterChips = null;
        catalog = null;
        details = null;
        category = null;
        detailTabs.clear();
        panelWidth = Math.min(width - 20, 960);
        left = (width - panelWidth) / 2;
        compact = panelWidth < 400;
        catalogWidth = compact ? panelWidth - 16 : Math.clamp((panelWidth - 20) / 3, 104, 270);
        detailLeft = compact ? left + 8 : left + catalogWidth + 16;
        detailWidth = compact ? panelWidth - 16 : panelWidth - catalogWidth - 24;
        bottom = height - 30;
        AppTabs.add(this::addRenderableWidget, AppTabs.Tab.BLOCKS, parent);
        sortButton =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("Sort"),
                                        button ->
                                                minecraft.gui.setScreen(
                                                        new BlockFilterScreen(
                                                                this,
                                                                filters,
                                                                this::setSort,
                                                                true)))
                                .bounds(left + panelWidth - 82, 32, 52, CONTROL_HEIGHT)
                                .build());
        updateSortTooltip();
        reverseSort =
                addRenderableWidget(
                        EncyclopediaStyle.reverseSortButton(
                                () -> descending,
                                () -> {
                                    descending = !descending;
                                    refreshCatalog();
                                    updateSortTooltip();
                                },
                                left + panelWidth - 27,
                                32));

        search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                left + 9,
                                38,
                                panelWidth - 97,
                                CONTROL_HEIGHT,
                                UiText.component("Search blocks")));
        search.setMaxLength(160);
        search.setHint(UiText.component("Search blocks…"));
        search.setValue(query);
        search.setResponder(
                value -> {
                    query = value;
                    compactDetails = false;
                    expandedFamilies.clear();
                    needsSearch = true;
                });
        clearSearch = addRenderableWidget(new SearchClearButton(search));
        filterButton =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("Filters (%s)", activeFilters()),
                                        button ->
                                                minecraft.gui.setScreen(
                                                        new BlockFilterScreen(
                                                                this, filters, this::setSort)))
                                .bounds(left + panelWidth - 164, 32, 74, CONTROL_HEIGHT)
                                .build());
        clearFiltersButton =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("Clear"),
                                        button -> {
                                            filters.clear();
                                            needsSearch = true;
                                            updateFilterToolbar();
                                        })
                                .bounds(left + panelWidth - 137, 32, 47, CONTROL_HEIGHT)
                                .tooltip(
                                        Tooltip.create(
                                                UiText.component("Clear all metric filters")))
                                .build());
        updateFilterToolbar();

        catalog =
                addRenderableWidget(
                        new PocketList(
                                minecraft, left + 8, 90, catalogWidth, Math.max(28, bottom - 90)));
        for (DetailTab tab : DetailTab.values()) {
            int i = tab.ordinal();
            Button tabButton =
                    addRenderableWidget(
                            PocketStyle.button(
                                            UiText.component(tab.label),
                                            button -> {
                                                detailTab = tab;
                                                compactDetails = true;
                                                updateContentLayout();
                                            })
                                    .segment()
                                    .bounds(
                                            detailLeft + (i == 0 ? 0 : 73),
                                            90,
                                            i == 0 ? 74 : 60,
                                            CONTROL_HEIGHT)
                                    .build());
            detailTabs.add(tabButton);
            PocketStyle.selected(tabButton, () -> detailTab == tab && (!compact || compactDetails));
        }
        catalogTab =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("List"),
                                        button -> {
                                            compactDetails = false;
                                            updateContentLayout();
                                        })
                                .segment()
                                .bounds(left + 8, 32, 76, CONTROL_HEIGHT)
                                .build());
        PocketStyle.selected(catalogTab, () -> !compactDetails);
        catalogTab.visible = compact;
        boolean compactTabs = detailWidth < 234;
        int categoryWidth = compactTabs ? detailWidth : 94;
        category =
                addRenderableWidget(
                        CategoryDropdownScreen.button(
                                this,
                                "Properties category",
                                Stream.concat(
                                                Stream.of("All"),
                                                GROUPS.stream()
                                                        .filter(group -> !group.equals("Geometry")))
                                        .toList(),
                                factGroup,
                                value -> {
                                    factGroup = value;
                                    refreshDetails();
                                },
                                detailLeft + detailWidth - categoryWidth,
                                compactTabs ? 114 : 90,
                                categoryWidth));
        details =
                addRenderableWidget(
                        new PocketList(
                                minecraft,
                                detailLeft,
                                114,
                                detailWidth,
                                Math.max(28, bottom - 114)));

        stateMode =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component(anyState ? "Any state" : "Defaults"),
                                        button -> {
                                            anyState = !anyState;
                                            button.setMessage(
                                                    UiText.component(
                                                            anyState ? "Any state" : "Defaults"));
                                            needsSearch = true;
                                        })
                                .bounds(left + 8, height - 24, 78, CONTROL_HEIGHT)
                                .tooltip(
                                        Tooltip.create(
                                                UiText.component(
                                                        "Defaults: check each block's default state. Any state: a block matches if one of its states passes every filter.")))
                                .build());
        EncyclopediaStyle.footer(
                this,
                this::addRenderableWidget,
                CONTEXT,
                UiText.mark("Block measurement context"),
                left + panelWidth,
                height - 24);
        detailRows = new EncyclopediaDetails(this, details, encyclopedia, font);
        if (searchJob == null || needsSearch) startSearch();
        else refreshCatalog();
        updateContentLayout();
        catalog.setScrollAmount(catalogScroll);
        details.setScrollAmount(detailsScroll);
        if (filterChips != null) filterChips.setScrollAmount(chipsScroll);
    }

    @Override
    public void tick() {
        if (pendingState != null) finishStateRequest();
        if (needsSearch) startSearch();
        if (!searchJob.complete()) {
            searchJob.advance();
            if (searchJob.complete()
                    || ++catalogRefreshTicks >= 4 && catalogMatchCount != searchJob.matchCount()) {
                catalogRefreshTicks = 0;
                refreshCatalog();
            }
        }
    }

    private int activeFilters() {
        return (int) filters.values().stream().filter(PropertyFilter::active).count();
    }

    private void updateFilterToolbar() {
        int count = activeFilters();
        boolean active = count > 0;
        filterButton.setMessage(UiText.component("Filters (%s)", count));
        filterButton.setX(compact ? left + 8 : left + panelWidth - (active ? 215 : 164));
        // Wide windows keep the whole toolbar on the search box's row.
        filterButton.setY(compact ? 80 : 32);
        clearFiltersButton.setX(compact ? left + 86 : left + panelWidth - 137);
        clearFiltersButton.setY(compact ? 80 : 32);
        sortButton.setY(compact ? 80 : 32);
        reverseSort.setY(compact ? 80 : 32);
        clearFiltersButton.visible = active;
        clearFiltersButton.active = active;
        search.setY(compact ? 58 : 32);
        search.setWidth(compact ? panelWidth - 40 : filterButton.getX() - search.getX() - 30);
        double scroll = filterChips == null ? 0 : filterChips.scrollAmount();
        if (filterChips != null) {
            if (getFocused() == filterChips) setFocused(search);
            removeWidget(filterChips);
            filterChips = null;
        }
        if (active) {
            filterChips =
                    addRenderableWidget(
                            new FilterChips(
                                    minecraft,
                                    left + 8,
                                    panelWidth - 16,
                                    height < 300 ? 32 : 56,
                                    filters,
                                    metric -> {
                                        filters.remove(metric);
                                        needsSearch = true;
                                        updateFilterToolbar();
                                        setFocused(search);
                                    }));
            if (compact) filterChips.setY(106);
            filterChips.setScrollAmount(scroll);
        }
        contentOffset = filterChips == null ? 0 : filterChips.getHeight() + 4;
        updateContentLayout();
        if (!active && getFocused() == clearFiltersButton) setFocused(search);
    }

    /** Shared pane and header positions keep drawing aligned with widget bounds. */
    private record ContentLayout(
            boolean catalogVisible,
            boolean detailsVisible,
            int tabsY,
            int catalogTop,
            int categoryY,
            int detailsTop,
            int detailsHeaderY) {
        int catalogHeaderY() {
            return catalogTop - 14;
        }
    }

    private ContentLayout contentLayout() {
        int controlStep = CONTROL_HEIGHT + 4;
        int tabsY = compact ? 32 : 90 + contentOffset;
        int catalogTop = (compact ? 118 : 90) + contentOffset;
        int categoryY = compact ? 86 : tabsY + (detailWidth < 234 ? controlStep : 0);
        int detailsTop =
                detailTab == DetailTab.PROPERTIES
                        ? categoryY + controlStep
                        : compact ? 86 : tabsY + controlStep;
        return new ContentLayout(
                !compact || !compactDetails,
                !compact || compactDetails,
                tabsY,
                catalogTop,
                categoryY,
                detailsTop,
                compact ? 58 : catalogTop - 26);
    }

    private static void setViewVisible(boolean visible, AbstractWidget... widgets) {
        for (AbstractWidget widget : widgets) {
            if (widget == null) continue;
            widget.visible = visible;
            widget.active = visible;
        }
    }

    private void updateContentLayout() {
        if (catalog == null || details == null) return;
        ContentLayout layout = contentLayout();
        setViewVisible(
                layout.catalogVisible(),
                catalog,
                search,
                filterButton,
                sortButton,
                reverseSort,
                stateMode,
                filterChips);
        clearSearch.visible = layout.catalogVisible();
        setViewVisible(layout.catalogVisible() && activeFilters() > 0, clearFiltersButton);
        catalog.updateSizeAndPosition(
                catalogWidth,
                Math.max(28, bottom - layout.catalogTop()),
                left + 8,
                layout.catalogTop());
        // One connected group: List (when compact), Properties and Shape.
        int tabX = compact ? catalogTab.getRight() - 1 : detailLeft;
        for (Button tab : detailTabs) {
            tab.setX(tabX);
            tab.setY(layout.tabsY());
            tabX += tab.getWidth() - 1;
        }
        if (category != null) category.setY(layout.categoryY());
        refreshDetails();
    }

    private void setSort(BlockMetric metric) {
        sort = metric;
        refreshCatalog();
        updateSortTooltip();
    }

    private void updateSortTooltip() {
        sortButton.setTooltip(
                Tooltip.create(
                        UiText.component(
                                UiText.format(
                                        "Sort by %s (%s).",
                                        sort == null
                                                ? UiText.text("block family and name")
                                                : sort.label(),
                                        UiText.text(descending ? "descending" : "ascending")))));
    }

    private void startSearch() {
        needsSearch = false;
        selected = null;
        pendingState = null;
        pendingEntry = null;
        searchJob = encyclopedia.search(query, filters, anyState);
        searchJob.advance();
        updateFilterToolbar();
        refreshCatalog();
        updateSortTooltip();
    }

    private void refreshCatalog() {
        if (catalog == null || searchJob == null) return;
        double scroll = catalog.scrollAmount();
        catalogMatchCount = searchJob.matchCount();
        List<BlockEncyclopedia.Match> matches = EncyclopediaCatalog.unique(searchJob.matches());
        List<BlockEncyclopedia.Match> sorted =
                EncyclopediaCatalog.sorted(matches, sort, descending);
        matches = sorted;
        displayedCount = matches.size();
        if (selected == null || matches.stream().noneMatch(match -> sameBlock(match, selected))) {
            selected = matches.isEmpty() ? null : matches.getFirst();
            refreshDetails();
        }
        List<PocketList.Row> rows = new ArrayList<>();
        if (sort == null) {
            for (var group : EncyclopediaCatalog.grouped(matches, descending)) {
                if (group.matches().size() > 1) rows.add(familyRow(group));
                if (expandedFamilies.contains(group.key()) || group.matches().size() == 1)
                    for (var match : group.matches()) rows.add(blockRow(match));
            }
        } else for (var match : matches) rows.add(blockRow(match));
        if (matches.isEmpty()) {
            Component message =
                    searchJob.complete()
                            ? UiText.component(
                                    "No matching blocks. Change the search or remove a filter.")
                            : UiText.component("Indexing blocks…");
            rows.add(PocketList.text(font, catalog.getRowWidth() - 12, message, MUTED));
        }
        catalog.populate(rows);
        catalog.setScrollAmount(scroll);
    }

    private PocketList.Row familyRow(EncyclopediaCatalog.Group group) {
        boolean collapsed = !expandedFamilies.contains(group.key());
        Button button =
                new Button(
                        0,
                        0,
                        100,
                        31,
                        UiText.component(
                                "%s %s (%s)",
                                collapsed ? "▸" : "▾",
                                UiText.text(group.label()),
                                group.matches().size()),
                        ignored -> {
                            if (!expandedFamilies.add(group.key()))
                                expandedFamilies.remove(group.key());
                            refreshCatalog();
                        },
                        narration -> narration.get()) {
                    @Override
                    protected void extractContents(
                            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                        var preview = group.matches().getFirst();
                        boolean active =
                                collapsed
                                        && selected != null
                                        && group.matches().stream()
                                                .anyMatch(match -> sameBlock(match, selected));
                        String count = UiText.format("%s variants", group.matches().size());
                        if (font.width(count) > getWidth() - 42)
                            count = "×" + group.matches().size();
                        drawCatalogButton(
                                this,
                                graphics,
                                preview,
                                UiText.text(group.label()),
                                count,
                                active,
                                collapsed ? "▸" : "▾");
                    }
                };
        button.setTooltip(
                Tooltip.create(
                        UiText.component(group.label())
                                .append("\n")
                                .append(UiText.component("%s variants", group.matches().size()))));
        return EncyclopediaRows.catalogRow(button).withFocusKey(List.of("family", group.key()));
    }

    private PocketList.Row blockRow(BlockEncyclopedia.Match match) {
        Button button =
                new Button(
                        0,
                        0,
                        100,
                        31,
                        Component.literal(encyclopedia.variants().primary(match.entry()).name()),
                        ignored -> selectBlock(match),
                        narration -> narration.get()) {
                    @Override
                    protected void extractContents(
                            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                        String sub =
                                sort == null
                                        ? encyclopedia
                                                .variants()
                                                .primary(match.entry())
                                                .id()
                                                .replace("minecraft:", "")
                                        : match.report().value(sort).display();
                        drawCatalogButton(
                                this,
                                graphics,
                                match,
                                encyclopedia.variants().primary(match.entry()).name(),
                                sub,
                                selected != null && sameBlock(match, selected),
                                null);
                    }
                };
        button.setTooltip(
                Tooltip.create(
                        UiText.component(
                                match.entry().name()
                                        + "\n"
                                        + match.entry().id()
                                        + "\n"
                                        + UiText.format(
                                                "%s possible states",
                                                match.entry().states().size()))));
        return EncyclopediaRows.catalogRow(button).withFocusKey(match.entry().id());
    }

    private void drawCatalogButton(
            Button button,
            GuiGraphicsExtractor graphics,
            BlockEncyclopedia.Match preview,
            String title,
            String subtitle,
            boolean active,
            String disclosure) {
        EncyclopediaRows.drawCatalogButton(
                minecraft,
                font,
                button,
                graphics,
                (g, x, y) -> blockPreview(g, preview, x, y),
                title,
                subtitle,
                active,
                disclosure == null ? null : disclosure.equals("▾"));
    }

    private void blockPreview(
            GuiGraphicsExtractor graphics, BlockEncyclopedia.Match match, int x, int y) {
        var item = match.entry().block().asItem();
        // Potted blocks have no inventory item; show their plant in the same slot.
        if (item == Items.AIR && match.entry().block() instanceof FlowerPotBlock pot)
            item = pot.getPotted().asItem();
        if (item != Items.AIR) {
            ItemStack preview = EncyclopediaStyle.menuStack(item);
            graphics.item(preview, x, y);
        } else
            shape(
                    graphics,
                    match.report().geometry() == null
                            ? List.of(new AABB(0, 0, 0, 1, 1, 1))
                            : match.report().geometry().boxes(),
                    x + 8,
                    y + 10,
                    6);
    }

    void refreshDetails() {
        if (details == null) return;
        ContentLayout layout = contentLayout();
        setViewVisible(layout.detailsVisible() && detailTab == DetailTab.PROPERTIES, category);
        setViewVisible(layout.detailsVisible(), details);
        details.updateSizeAndPosition(
                detailWidth,
                Math.max(28, bottom - layout.detailsTop()),
                detailLeft,
                layout.detailsTop());
        if (selected == null) {
            details.populate(List.of());
            return;
        }
        details.populate(
                detailRows.rows(
                        selected.report(),
                        detailTab == DetailTab.SHAPE,
                        factGroup,
                        pendingState != null));
        details.setScrollAmount(0);
    }

    void selectBlock(BlockEncyclopedia.Match match) {
        pendingState = null;
        pendingEntry = null;
        selected = match;
        compactDetails = true;
        showBoxes = false;
        updateContentLayout();
        if (compact)
            minecraft.schedule(
                    () -> {
                        if (minecraft.gui.screen() == this && compactDetails)
                            setFocused(detailTabs.get(detailTab.ordinal()));
                    });
    }

    void selectState(BlockState state) {
        requestState(selected.entry(), state);
    }

    void requestState(BlockEncyclopedia.Entry entry, BlockState state) {
        pendingEntry = entry;
        pendingState = state;
        pendingScroll = details.scrollAmount();
        if (!finishStateRequest()) {
            refreshDetails();
            details.setScrollAmount(pendingScroll);
        }
    }

    private boolean finishStateRequest() {
        BlockReport report = encyclopedia.requestReport(pendingState);
        if (report == null) return false;
        selected = new BlockEncyclopedia.Match(pendingEntry, report);
        pendingState = null;
        pendingEntry = null;
        refreshDetails();
        details.setScrollAmount(pendingScroll);
        return true;
    }

    private boolean sameBlock(BlockEncyclopedia.Match first, BlockEncyclopedia.Match second) {
        return encyclopedia
                .variants()
                .primary(first.entry())
                .equals(encyclopedia.variants().primary(second.entry()));
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        ContentLayout layout = contentLayout();
        AppTabs.extractBar(graphics, width);
        clearSearch.visible = search.visible;
        if (layout.catalogVisible())
            graphics.text(
                    font, UiText.text("Blocks"), left + 10, layout.catalogHeaderY(), MUTED, false);
        String count =
                searchJob != null && !searchJob.complete()
                        ? searchJob.progress() + "%"
                        : Integer.toString(displayedCount);
        if (layout.catalogVisible())
            graphics.text(
                    font,
                    count,
                    left + 8 + catalogWidth - font.width(count) - 4,
                    layout.catalogHeaderY(),
                    MUTED,
                    false);
        if (selected != null && layout.detailsVisible()) {
            int headerY = layout.detailsHeaderY();
            slot(graphics, detailLeft, headerY, 22);
            blockPreview(graphics, selected, detailLeft + 3, headerY + 3);
            graphics.text(
                    font,
                    font.plainSubstrByWidth(selected.entry().name(), detailWidth - 28),
                    detailLeft + 27,
                    headerY + 1,
                    TEXT,
                    false);
            String identity = selected.entry().id().replace("minecraft:", "");
            int stateCount = selected.entry().states().size();
            String states = UiText.format(stateCount == 1 ? "%s state" : "%s states", stateCount);
            int stateWidth = font.width(states);
            if (detailWidth >= 235) {
                graphics.text(
                        font,
                        states,
                        detailLeft + detailWidth - stateWidth,
                        headerY + 13,
                        MUTED,
                        false);
                identity = font.plainSubstrByWidth(identity, detailWidth - stateWidth - 34);
            } else identity = font.plainSubstrByWidth(identity, detailWidth - 28);
            graphics.text(font, identity, detailLeft + 27, headerY + 13, MUTED, false);
            if (mouseX >= detailLeft
                    && mouseX < detailLeft + detailWidth
                    && mouseY >= headerY - 2
                    && mouseY < headerY + 24) {
                graphics.setTooltipForNextFrame(
                        font,
                        font.split(
                                UiText.component(
                                        selected.entry().id()
                                                + "\n"
                                                + UiText.format(
                                                        "%s registered states",
                                                        selected.entry().states().size())),
                                Math.min(300, width - 24)),
                        mouseX,
                        mouseY);
            }
        }
        if (panelWidth >= 300 && layout.detailsVisible())
            graphics.text(
                    font,
                    UiText.text("1 block = 16 px"),
                    left + (compact ? 8 : 96),
                    height - 19,
                    TEXT,
                    false);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        // In the narrow layout, Escape first returns from a block's details to the list.
        if (event.key() == GLFW.GLFW_KEY_ESCAPE && compact && compactDetails) {
            catalogTab.onPress(event);
            setFocused(catalog);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }

    Map<BlockMetric, PropertyFilter> filters() {
        return filters;
    }

    public void filtersChanged() {
        needsSearch = true;
    }

    public BlockEncyclopedia.Match selectedBlock() {
        return selected;
    }

    public int matchingCount() {
        return displayedCount;
    }

    public boolean indexingComplete() {
        return searchJob != null && searchJob.complete() && !needsSearch;
    }
}
