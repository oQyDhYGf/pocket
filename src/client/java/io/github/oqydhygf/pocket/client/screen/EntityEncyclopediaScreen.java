package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.EncyclopediaStyle.slot;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.AMBER;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.GREEN;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.RED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.encyclopedia.EntityEncyclopedia;
import io.github.oqydhygf.pocket.client.encyclopedia.EntityMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.EntityNotes;
import io.github.oqydhygf.pocket.client.encyclopedia.MetricValue;
import io.github.oqydhygf.pocket.text.UiText;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import org.lwjgl.glfw.GLFW;

/** Entity types with their hitbox sizes, default attributes and spawning rules. */
public final class EntityEncyclopediaScreen extends Screen {
    private static final String CONTEXT =
            UiText.mark(
                    "Values a new entity of this type starts with. Babies, the Scale attribute, slime size and equipment change them in game.");
    private static final String ALL = UiText.mark("All types");
    private static final String NAME = UiText.mark("Name");
    private final Screen parent;
    private final Map<EntityType<?>, ItemStack> icons = new HashMap<>();
    private List<EntityEncyclopedia.Entry> entries;

    /** What {@link #entries} were built for; the screen outlives worlds and language changes. */
    private FeatureFlagSet entriesFeatures;

    private Language entriesLanguage;
    private WeakReference<ClientLevel> entriesLevel = new WeakReference<>(null);
    private List<EntityEncyclopedia.Entry> shown = List.of();
    private EntityEncyclopedia.Entry selected;

    /** The drops state the details were built with, and the entity form chosen for them. */
    private EncyclopediaDrops.State shownDrops;

    private String query = "";
    private EntityEncyclopedia.Kind kind;
    private EntityMetric sort;
    private boolean descending;
    private boolean compact;
    private boolean showDetails;
    private int left, panelWidth, catalogWidth, detailLeft, detailWidth, bottom;
    private int listTop, headerY;
    private PocketList catalog;
    private PocketList details;
    private EditBox search;
    private SearchClearButton clearSearch;
    private final List<Button> catalogControls = new ArrayList<>();

    public EntityEncyclopediaScreen(Screen parent) {
        super(UiText.component("Entity Encyclopedia"));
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
        FeatureFlagSet features =
                minecraft.player == null
                        ? FeatureFlags.DEFAULT_FLAGS
                        : minecraft.player.connection.enabledFeatures();
        if (entries == null
                || !features.equals(entriesFeatures)
                || entriesLanguage != Language.getInstance()
                || entriesLevel.get() != minecraft.level) {
            entries = EntityEncyclopedia.entries(features, this::despawns);
            entriesFeatures = features;
            entriesLanguage = Language.getInstance();
            entriesLevel = new WeakReference<>(minecraft.level);
            icons.clear();
            if (selected != null)
                selected =
                        entries.stream()
                                .filter(entry -> entry.type() == selected.type())
                                .findFirst()
                                .orElse(null);
            catalogScroll = detailsScroll = 0;
        }
        catalogControls.clear();
        panelWidth = Math.min(width - 20, 960);
        left = (width - panelWidth) / 2;
        compact = panelWidth < 400;
        catalogWidth = compact ? panelWidth - 16 : Math.clamp((panelWidth - 20) / 3, 104, 270);
        detailLeft = compact ? left + 8 : left + catalogWidth + 16;
        detailWidth = compact ? panelWidth - 16 : panelWidth - catalogWidth - 24;
        bottom = height - 30;
        AppTabs.add(this::addRenderableWidget, AppTabs.Tab.ENTITIES, parent);

        int right = left + panelWidth - 8;
        int filterY = compact ? 78 : 32;
        int typeWidth = compact ? (panelWidth - 16 - 23) / 2 - 2 : 104;
        int sortWidth = compact ? typeWidth : 116;
        Button reverse =
                addRenderableWidget(
                        EncyclopediaStyle.reverseSortButton(
                                () -> descending,
                                () -> {
                                    descending = !descending;
                                    refreshCatalog();
                                },
                                right - 19,
                                filterY));
        Button sortButton =
                addRenderableWidget(
                        CategoryDropdownScreen.button(
                                this,
                                UiText.mark("Sort by"),
                                Stream.concat(
                                                Stream.of(NAME),
                                                Arrays.stream(EntityMetric.values())
                                                        .map(EntityMetric::fallbackLabel))
                                        .toList(),
                                sort == null ? NAME : sort.fallbackLabel(),
                                value -> {
                                    sort =
                                            Arrays.stream(EntityMetric.values())
                                                    .filter(
                                                            metric ->
                                                                    metric.fallbackLabel()
                                                                            .equals(value))
                                                    .findFirst()
                                                    .orElse(null);
                                    refreshCatalog();
                                },
                                reverse.getX() - 4 - sortWidth,
                                filterY,
                                sortWidth));
        sortButton.setTooltip(Tooltip.create(UiText.component("Sort the list")));
        Button typeButton =
                addRenderableWidget(
                        CategoryDropdownScreen.button(
                                this,
                                UiText.mark("Entity type"),
                                Stream.concat(
                                                Stream.of(ALL),
                                                Arrays.stream(EntityEncyclopedia.Kind.values())
                                                        .map(value -> value.label))
                                        .toList(),
                                kind == null ? ALL : kind.label,
                                value -> {
                                    kind =
                                            Arrays.stream(EntityEncyclopedia.Kind.values())
                                                    .filter(option -> option.label.equals(value))
                                                    .findFirst()
                                                    .orElse(null);
                                    refreshCatalog();
                                },
                                sortButton.getX() - 4 - typeWidth,
                                filterY,
                                typeWidth));
        typeButton.setTooltip(Tooltip.create(UiText.component("Show one kind of entity")));
        catalogControls.addAll(List.of(reverse, sortButton, typeButton));

        int searchY = compact ? 56 : 32;
        int searchRight = compact ? right - 24 : typeButton.getX() - 28;
        search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                left + 9,
                                searchY,
                                searchRight - left - 9,
                                CONTROL_HEIGHT,
                                UiText.component("Search entities")));
        search.setMaxLength(120);
        search.setHint(UiText.component("Search entities…"));
        search.setValue(query);
        search.setResponder(
                value -> {
                    query = value;
                    showDetails = false;
                    refreshCatalog();
                    updateLayout();
                });
        clearSearch = addRenderableWidget(new SearchClearButton(search));

        if (compact) {
            Button listTab =
                    addRenderableWidget(
                            PocketStyle.button(
                                            UiText.component("List"),
                                            button -> {
                                                showDetails = false;
                                                updateLayout();
                                            })
                                    .segment()
                                    .bounds(left + 8, 32, 64, CONTROL_HEIGHT)
                                    .build());
            PocketStyle.selected(listTab, () -> !showDetails);
            Button detailsTab =
                    addRenderableWidget(
                            PocketStyle.button(
                                            UiText.component("Details"),
                                            button -> {
                                                showDetails = true;
                                                updateLayout();
                                            })
                                    .segment()
                                    .bounds(left + 71, 32, 64, CONTROL_HEIGHT)
                                    .build());
            PocketStyle.selected(detailsTab, () -> showDetails);
        }
        listTop = compact ? 116 : 86;
        headerY = compact ? 56 : 58;
        catalog =
                addRenderableWidget(
                        new PocketList(
                                minecraft,
                                left + 8,
                                listTop,
                                catalogWidth,
                                Math.max(28, bottom - listTop)));
        int detailsTop = compact ? 84 : listTop;
        details =
                addRenderableWidget(
                        new PocketList(
                                minecraft,
                                detailLeft,
                                detailsTop,
                                detailWidth,
                                Math.max(28, bottom - detailsTop)));
        EncyclopediaStyle.footer(
                this,
                this::addRenderableWidget,
                CONTEXT,
                UiText.mark("Entity measurement context"),
                left + panelWidth,
                height - 24);
        refreshCatalog();
        refreshDetails();
        updateLayout();
        catalog.setScrollAmount(catalogScroll);
        details.setScrollAmount(detailsScroll);
    }

    private void updateLayout() {
        if (catalog == null) return;
        boolean list = !compact || !showDetails;
        boolean detail = !compact || showDetails;
        catalog.visible = catalog.active = list;
        search.visible = search.active = list;
        clearSearch.visible = list;
        for (Button control : catalogControls) control.visible = control.active = list;
        details.visible = details.active = detail;
    }

    /** A new search, filter or order starts from the top; resizing restores the scroll after. */
    private void refreshCatalog() {
        if (catalog == null) return;
        shown =
                EntityEncyclopedia.sorted(
                        EntityEncyclopedia.search(entries, query, kind), sort, descending, query);
        if (selected == null || !shown.contains(selected)) {
            selected = shown.isEmpty() ? null : shown.getFirst();
            refreshDetails();
        }
        List<PocketList.Row> rows = new ArrayList<>();
        for (EntityEncyclopedia.Entry entry : shown) rows.add(entryRow(entry));
        if (shown.isEmpty())
            rows.add(
                    EncyclopediaRows.text(
                            font, catalog, UiText.mark("No matching entities."), MUTED));
        catalog.populate(rows);
        catalog.setScrollAmount(0);
    }

    private PocketList.Row entryRow(EntityEncyclopedia.Entry entry) {
        Button button =
                new Button(
                        0,
                        0,
                        100,
                        31,
                        Component.literal(entry.name()),
                        ignored -> select(entry),
                        narration -> narration.get()) {
                    @Override
                    protected void extractContents(
                            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                        String sub =
                                sort == null
                                        ? entry.id().replace("minecraft:", "")
                                        : entry.value(sort).display();
                        EncyclopediaRows.drawCatalogButton(
                                minecraft,
                                font,
                                this,
                                graphics,
                                (g, x, y) -> icon(g, entry, x, y),
                                entry.name(),
                                sub,
                                entry == selected,
                                null);
                    }
                };
        button.setTooltip(Tooltip.create(Component.literal(entry.name() + "\n" + entry.id())));
        return EncyclopediaRows.catalogRow(button).withFocusKey(entry.id());
    }

    private void select(EntityEncyclopedia.Entry entry) {
        selected = entry;
        showDetails = true;
        refreshDetails();
        updateLayout();
        // The list is hidden now; keyboard focus moves on to what replaced it.
        if (compact) setFocused(details);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        // In the narrow layout, Escape first returns from an entity's details to the list.
        if (event.key() == GLFW.GLFW_KEY_ESCAPE && compact && showDetails) {
            showDetails = false;
            updateLayout();
            setFocused(catalog);
            return true;
        }
        return super.keyPressed(event);
    }

    /**
     * Asks a sample mob, aged past every grace period: whether it despawns is decided by each mob
     * class (stray cats do, the Warden never does), not by its category. Null outside a world.
     */
    private Boolean despawns(EntityType<?> type) {
        if (minecraft.level == null || minecraft.player == null) return null;
        var sample = GiveSummonCatalog.info(minecraft, type).sample();
        if (sample == null) return null;
        if (!(sample instanceof Mob mob)) return false;
        int age = mob.tickCount;
        mob.tickCount = 24_000;
        try {
            return !mob.isPersistenceRequired()
                    && !mob.requiresCustomPersistence()
                    && mob.removeWhenFarAway(Double.MAX_VALUE);
        } catch (RuntimeException exception) {
            return null;
        } finally {
            mob.tickCount = age;
        }
    }

    private void icon(GuiGraphicsExtractor graphics, EntityEncyclopedia.Entry entry, int x, int y) {
        ItemStack stack =
                icons.computeIfAbsent(
                        entry.type(),
                        type -> {
                            var item = GiveSummonCatalog.iconItem(type);
                            return item == Items.AIR
                                    ? ItemStack.EMPTY
                                    : EncyclopediaStyle.menuStack(item);
                        });
        if (!stack.isEmpty()) graphics.item(stack, x, y);
        else
            EncyclopediaStyle.fitted(
                    graphics, List.of(hitbox(entry)), List.of(AMBER), x - 2, y - 2, 20, 20, 12);
    }

    private static AABB hitbox(EntityEncyclopedia.Entry entry) {
        return new AABB(0, 0, 0, entry.width(), entry.height(), entry.width());
    }

    void refreshDetails() {
        if (details == null) return;
        if (selected == null) {
            details.populate(List.of());
            return;
        }
        EntityEncyclopedia.Entry entry = selected;
        List<PocketList.Row> rows = new ArrayList<>();
        rows.add(previewRow(entry));
        shownDrops = null;
        for (EntityMetric.Group group : EntityMetric.Group.values()) {
            // What a mob drops is what most readers look for, so it comes before the numbers.
            if (group == EntityMetric.Group.ATTRIBUTES) addDrops(rows, entry);
            rows.add(EncyclopediaRows.heading(font, group.label));
            List<EncyclopediaRows.Cell> cells = new ArrayList<>();
            if (group == EntityMetric.Group.SPAWNING)
                cells.add(
                        new EncyclopediaRows.Cell(
                                UiText.text("Category"),
                                UiText.text(categoryName(entry.category())),
                                TEXT,
                                entry.category().getSerializedName()));
            if (group == EntityMetric.Group.ATTRIBUTES) {
                if (!entry.living()) {
                    rows.add(
                            EncyclopediaRows.text(
                                    font, details, UiText.mark("Not a living entity."), MUTED));
                    continue;
                }
                for (var attribute : entry.attributeList()) {
                    String note = EntityNotes.attribute(entry.type(), attribute);
                    String value =
                            MetricValue.format(EntityMetric.round(entry.attribute(attribute)));
                    cells.add(
                            new EncyclopediaRows.Cell(
                                    Component.translatable(attribute.value().getDescriptionId())
                                            .getString(),
                                    note.isEmpty() ? value : value + " *",
                                    TEXT,
                                    attribute.key().identifier()
                                            + (note.isEmpty() ? "" : "\n" + note)));
                }
            } else
                for (EntityMetric metric : EntityMetric.values())
                    if (metric.section() == group) cells.add(cell(entry, metric));
            EncyclopediaRows.addCells(rows, font, details, cells, width);
        }
        details.populate(rows);
        details.setScrollAmount(0);
    }

    private void addDrops(List<PocketList.Row> rows, EntityEncyclopedia.Entry entry) {
        if (entry.living()) {
            shownDrops = EncyclopediaDrops.State.of(minecraft, entry.type());
            EncyclopediaDrops.addRows(rows, font, details, width, shownDrops);
        }
    }

    /** Rebuilds the details where the reader is, such as when drops arrive from the server. */
    private void refreshDetailsInPlace() {
        double scroll = details.scrollAmount();
        refreshDetails();
        details.setScrollAmount(scroll);
    }

    @Override
    public void tick() {
        if (selected != null
                && selected.living()
                && details != null
                && !EncyclopediaDrops.State.of(minecraft, selected.type()).equals(shownDrops))
            refreshDetailsInPlace();
    }

    /** The spawning category whose mob cap and despawn distance a type uses. */
    private static String categoryName(MobCategory category) {
        return switch (category) {
            case MONSTER -> UiText.mark("Monster");
            case CREATURE -> UiText.mark("Creature");
            case AMBIENT -> UiText.mark("Ambient");
            case AXOLOTLS -> UiText.mark("Axolotls");
            case UNDERGROUND_WATER_CREATURE -> UiText.mark("Underground water creature");
            case WATER_CREATURE -> UiText.mark("Water creature");
            case WATER_AMBIENT -> UiText.mark("Water ambient");
            case MISC -> UiText.mark("Misc");
        };
    }

    private static EncyclopediaRows.Cell cell(EntityEncyclopedia.Entry entry, EntityMetric metric) {
        MetricValue value = entry.value(metric);
        int color = !value.available() ? MUTED : metric.binary() ? value.yes() ? GREEN : RED : TEXT;
        String tooltip = metric.description();
        String note = metric.note(entry);
        if (!note.isEmpty()) tooltip = tooltip.isEmpty() ? note : tooltip + "\n" + note;
        if (metric.length() && value.available()) {
            String pixels =
                    UiText.format(
                            "%s px", MetricValue.format(EntityMetric.round(value.min() * 16)));
            tooltip = tooltip.isEmpty() ? pixels : tooltip + "\n" + pixels;
        }
        return new EncyclopediaRows.Cell(
                metric.label(),
                note.isEmpty() ? value.display() : value.display() + " *",
                color,
                tooltip);
    }

    /** The hitbox next to a one-block cube, with the eye height marked. */
    private PocketList.Row previewRow(EntityEncyclopedia.Entry entry) {
        int height = Math.clamp(detailWidth / 2, 110, 190);
        float w = entry.width(), h = entry.height(), eye = entry.eyeHeight();
        // A live model needs a world to create the entity in; outside one, only the markers show.
        var sample =
                minecraft.level == null || minecraft.player == null
                        ? null
                        : GiveSummonCatalog.info(minecraft, entry.type()).sample();
        ModelPreview preview =
                ModelPreview.entity(
                        sample,
                        w,
                        h,
                        eye,
                        () ->
                                new ScreenRectangle(
                                        details.getX(),
                                        details.getY(),
                                        details.getWidth(),
                                        details.getHeight()),
                        Component.literal(entry.name()));
        String size =
                UiText.format(
                        "%s × %s × %s blocks",
                        MetricValue.format(EntityMetric.round(w)),
                        MetricValue.format(EntityMetric.round(w)),
                        MetricValue.format(EntityMetric.round(h)));
        int[] colors = {AMBER, ModelPreview.EYES};
        return new PocketList.Row(
                height,
                List.of(preview),
                row -> {
                    preview.setX(row.getContentX());
                    preview.setY(row.getContentY() + 2);
                    preview.setWidth(row.getContentWidth());
                    preview.setHeight(height - 18);
                },
                (row, graphics, mouseX, mouseY, hovered, delta) -> {
                    int x = row.getContentX();
                    int legendY = row.getContentY() + height - 13;
                    graphics.text(font, size, x + 3, legendY, TEXT);
                    int legendX = x + row.getContentWidth() - 3;
                    for (int i = 1; i >= 0; i--) {
                        String label = UiText.text(i == 0 ? "Hitbox" : "Eyes");
                        legendX -= font.width(label);
                        if (legendX < x + font.width(size) + 12) break;
                        graphics.text(font, label, legendX, legendY, MUTED);
                        graphics.fill(
                                legendX - 8, legendY + 1, legendX - 2, legendY + 7, colors[i]);
                        legendX -= 14;
                    }
                });
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        AppTabs.extractBar(graphics, width);
        clearSearch.visible = search.visible;
        if (catalog.visible) {
            graphics.text(font, UiText.text("Entities"), left + 10, listTop - 12, MUTED, false);
            String count = Integer.toString(shown.size());
            graphics.text(
                    font,
                    count,
                    left + 8 + catalogWidth - font.width(count) - 4,
                    listTop - 12,
                    MUTED,
                    false);
        }
        if (selected != null && details.visible) {
            slot(graphics, detailLeft, headerY, 22);
            icon(graphics, selected, detailLeft + 3, headerY + 3);
            graphics.text(
                    font,
                    font.plainSubstrByWidth(selected.name(), detailWidth - 28),
                    detailLeft + 27,
                    headerY + 1,
                    TEXT,
                    false);
            String kindLabel = UiText.text(selected.kind().label);
            String identity = selected.id().replace("minecraft:", "");
            if (detailWidth >= 235) {
                graphics.text(
                        font,
                        kindLabel,
                        detailLeft + detailWidth - font.width(kindLabel),
                        headerY + 13,
                        MUTED,
                        false);
                identity =
                        font.plainSubstrByWidth(identity, detailWidth - font.width(kindLabel) - 34);
            } else identity = font.plainSubstrByWidth(identity, detailWidth - 28);
            graphics.text(font, identity, detailLeft + 27, headerY + 13, MUTED, false);
        }
        super.extractRenderState(graphics, mouseX, mouseY, delta);
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }

    public EntityEncyclopedia.Entry selectedEntity() {
        return selected;
    }

    public int matchingCount() {
        return shown.size();
    }
}
