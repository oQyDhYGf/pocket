package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.EncyclopediaStyle.shape;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;

import io.github.oqydhygf.pocket.client.encyclopedia.BlockEncyclopedia;
import io.github.oqydhygf.pocket.client.encyclopedia.BlockMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.BlockReport;
import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaTags;
import io.github.oqydhygf.pocket.client.encyclopedia.MetricValue;
import io.github.oqydhygf.pocket.client.encyclopedia.PropertyFilter;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** Block states, with their collision shapes, physics, redstone and light. */
public final class BlockEncyclopediaScreen extends EncyclopediaScreen<BlockEncyclopedia.Match> {
    private static final String CONTEXT =
            UiText.mark(
                    "Isolated block with air neighbors, no block entity or entity context. Live-world values may differ. One block = 16 px.");
    private final BlockEncyclopedia encyclopedia = BlockEncyclopedia.instance();
    private BlockEncyclopedia.Search searchJob;

    /** Counts what Any state would match when the default states match nothing. */
    private BlockEncyclopedia.Search anyStateJob;

    boolean showBoxes;
    private EncyclopediaDetails detailRows;
    private BlockState pendingState;
    private BlockEncyclopedia.Entry pendingEntry;
    private double pendingScroll;

    public BlockEncyclopediaScreen(Screen parent) {
        super(UiText.component("Block Encyclopedia"), parent);
    }

    @Override
    protected AppTabs.Tab tab() {
        return AppTabs.Tab.BLOCKS;
    }

    @Override
    protected List<? extends EncyclopediaProperty<?>> properties() {
        return List.of(BlockMetric.values());
    }

    @Override
    protected List<? extends EncyclopediaProperty<?>> defaultColumns() {
        return List.of(BlockMetric.HARDNESS, BlockMetric.BLAST_RESISTANCE, BlockMetric.LIGHT);
    }

    @Override
    protected List<String> pickerCategories() {
        return List.of(
                UiText.mark("Mining"),
                UiText.mark("Shape"),
                UiText.mark("Support"),
                UiText.mark("Pistons & updates"),
                UiText.mark("Movement & fluids"),
                UiText.mark("Fire"),
                UiText.mark("Redstone"),
                UiText.mark("Light"),
                UiText.mark("Mobs & misc"));
    }

    @Override
    protected MetricValue value(BlockEncyclopedia.Match row, EncyclopediaProperty<?> property) {
        return property instanceof BlockMetric metric
                ? row.report().value(metric)
                : MetricValue.unavailable();
    }

    @Override
    protected String name(BlockEncyclopedia.Match row) {
        return encyclopedia.variants().primary(row.entry()).name();
    }

    @Override
    protected String id(BlockEncyclopedia.Match row) {
        return encyclopedia.variants().primary(row.entry()).id();
    }

    @Override
    protected void icon(
            GuiGraphicsExtractor graphics, BlockEncyclopedia.Match match, int x, int y) {
        var item = match.entry().block().asItem();
        // Potted blocks have no inventory item; show their plant in the same slot.
        if (item == Items.AIR && match.entry().block() instanceof FlowerPotBlock pot)
            item = pot.getPotted().asItem();
        // Candle cakes have none either; show the candle that tells them apart.
        if (item == Items.AIR && match.entry().block() instanceof CandleCakeBlock cake) {
            var id = BuiltInRegistries.BLOCK.getKey(cake);
            item =
                    BuiltInRegistries.ITEM.getValue(
                            id.withPath(path -> path.replaceFirst("_cake$", "")));
        }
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

    @Override
    protected boolean hasItem(BlockEncyclopedia.Match row) {
        return row.entry().block().asItem() != Items.AIR;
    }

    private Map<BlockMetric, PropertyFilter> blockFilters() {
        var map = new EnumMap<BlockMetric, PropertyFilter>(BlockMetric.class);
        filters.forEach(
                (property, filter) -> {
                    if (property instanceof BlockMetric metric) map.put(metric, filter);
                });
        return map;
    }

    @Override
    protected void startSearch() {
        pendingState = null;
        pendingEntry = null;
        anyStateJob = null;
        searchJob = encyclopedia.search(query, blockFilters(), anyState);
        searchJob.advance();
    }

    @Override
    protected void advanceSearch() {
        searchJob.advance();
    }

    @Override
    protected boolean searchComplete() {
        return searchJob != null && searchJob.complete();
    }

    @Override
    protected int searchProgress() {
        return searchJob == null ? 0 : searchJob.progress();
    }

    @Override
    protected List<BlockEncyclopedia.Match> results() {
        return searchJob == null ? List.of() : EncyclopediaCatalog.unique(searchJob.matches());
    }

    @Override
    protected int total() {
        return (int)
                encyclopedia.entries().stream()
                        .filter(entry -> encyclopedia.variants().primary(entry).equals(entry))
                        .count();
    }

    @Override
    protected boolean same(BlockEncyclopedia.Match first, BlockEncyclopedia.Match second) {
        return encyclopedia
                .variants()
                .primary(first.entry())
                .equals(encyclopedia.variants().primary(second.entry()));
    }

    @Override
    protected String noun() {
        return UiText.text("blocks");
    }

    @Override
    protected String context() {
        return CONTEXT;
    }

    @Override
    protected boolean anyStateSupported() {
        return true;
    }

    @Override
    protected List<Family<BlockEncyclopedia.Match>> families(List<BlockEncyclopedia.Match> rows) {
        return EncyclopediaCatalog.grouped(rows, descending);
    }

    @Override
    protected List<EncyclopediaTags.Suggestion> tagSuggestions(String word) {
        return EncyclopediaTags.suggest(BuiltInRegistries.BLOCK, word, 8);
    }

    @Override
    protected String giveCommand(BlockEncyclopedia.Match row) {
        var item = row.entry().block().asItem();
        return item == Items.AIR ? null : "give @s " + BuiltInRegistries.ITEM.getKey(item);
    }

    @Override
    protected void rowSelected(BlockEncyclopedia.Match row) {
        showBoxes = false;
        pendingState = null;
        pendingEntry = null;
    }

    @Override
    protected List<Section> sections(BlockEncyclopedia.Match row) {
        if (detailRows == null || detailRows.list() != details)
            detailRows = new EncyclopediaDetails(this, details, encyclopedia, font);
        return detailRows.sections(row.report(), pendingState != null);
    }

    /** A changed state that no longer passes the filters says so on every section. */
    @Override
    protected Warning warning(BlockEncyclopedia.Match row) {
        if (activeFilters() == 0 || BlockEncyclopedia.matches(row.report(), blockFilters()))
            return null;
        return new Warning(
                UiText.text("This state is outside the filters."),
                UiText.mark("Back to match"),
                () -> {
                    // Filtering can change which state of this same block matched.
                    for (var match : shownRows()) {
                        if (!same(match, row)) continue;
                        pendingState = null;
                        pendingEntry = null;
                        selected = match;
                        refreshDetailsInPlace();
                        return;
                    }
                });
    }

    /**
     * When the default states match nothing, Any state may: the empty table says how many and
     * switches with one click.
     */
    @Override
    protected List<PocketList.Row> emptyRows() {
        if (anyState || activeFilters() == 0) return super.emptyRows();
        List<PocketList.Row> rows = new ArrayList<>();
        if (anyStateJob == null) {
            anyStateJob = encyclopedia.search(query, blockFilters(), true);
            anyStateJob.advance();
        }
        if (!anyStateJob.complete()) {
            rows.add(
                    EncyclopediaRows.text(
                            font, table, UiText.mark("Checking other states…"), MUTED));
            return rows;
        }
        int count = EncyclopediaCatalog.unique(anyStateJob.matches()).size();
        if (count == 0) return super.emptyRows();
        Button switchMode =
                PocketStyle.button(
                                UiText.component(
                                        count == 1
                                                ? "Match any state: %s block"
                                                : "Match any state: %s blocks",
                                        count),
                                button -> {
                                    anyState = true;
                                    filtersChanged();
                                })
                        .bounds(0, 0, 100, CONTROL_HEIGHT)
                        .build();
        rows.add(
                EncyclopediaRows.text(
                        font, table, UiText.mark("No default state matches."), MUTED));
        rows.add(
                new PocketList.Row(
                                CONTROL_HEIGHT + 4,
                                List.of(switchMode),
                                row -> {
                                    switchMode.setX(row.getContentX());
                                    switchMode.setY(row.getContentY() + 2);
                                    switchMode.setWidth(
                                            Math.min(
                                                    row.getContentWidth(),
                                                    font.width(switchMode.getMessage()) + 16));
                                })
                        .withFocusKey("any-state"));
        return rows;
    }

    @Override
    protected void tickDetails() {
        if (pendingState != null) finishStateRequest();
        if (anyStateJob != null && !anyStateJob.complete()) {
            anyStateJob.advance();
            if (anyStateJob.complete()) refreshTable();
        }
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

    // For the details and tests.

    public Map<EncyclopediaProperty<?>, PropertyFilter> filters() {
        return filters;
    }

    public BlockEncyclopedia.Match selectedBlock() {
        return selected;
    }
}
