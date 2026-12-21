package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.PocketStyle.AMBER;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaTags;
import io.github.oqydhygf.pocket.client.encyclopedia.EntityEncyclopedia;
import io.github.oqydhygf.pocket.client.encyclopedia.EntityMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.EntityNotes;
import io.github.oqydhygf.pocket.client.encyclopedia.MetricValue;
import io.github.oqydhygf.pocket.text.UiText;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

/** Entity types with their hitbox sizes, default attributes, drops and spawning rules. */
public final class EntityEncyclopediaScreen extends EncyclopediaScreen<EntityEncyclopedia.Entry> {
    private static final String CONTEXT =
            UiText.mark(
                    "Values a new entity of this type starts with. Babies, the Scale attribute, slime size and equipment change them in game. Values marked ~ change when the entity spawns.");
    private final Map<EntityType<?>, ItemStack> icons = new HashMap<>();
    private List<EntityEncyclopedia.Entry> entries;

    /** What {@link #entries} were built for; the screen outlives worlds and language changes. */
    private FeatureFlagSet entriesFeatures;

    private Language entriesLanguage;
    private WeakReference<ClientLevel> entriesLevel = new WeakReference<>(null);
    private List<EntityEncyclopedia.Entry> results = List.of();

    /** The drops state and header sizing the details were built with. */
    private EncyclopediaDrops.State shownDrops;

    private EncyclopediaDrops.Header dropsHeader;

    public EntityEncyclopediaScreen(Screen parent) {
        super(UiText.component("Entity Encyclopedia"), parent);
    }

    @Override
    protected void init() {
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
            startSearch();
        }
        super.init();
    }

    @Override
    protected AppTabs.Tab tab() {
        return AppTabs.Tab.ENTITIES;
    }

    @Override
    protected List<? extends EncyclopediaProperty<?>> properties() {
        return List.of(EntityMetric.values());
    }

    @Override
    protected List<? extends EncyclopediaProperty<?>> defaultColumns() {
        return List.of(EntityMetric.MAX_HEALTH, EntityMetric.WIDTH, EntityMetric.HEIGHT);
    }

    /** What players look up most: health, size, kind and how dangerous it is. */
    @Override
    protected List<? extends EncyclopediaProperty<?>> featuredProperties() {
        return List.of(
                EntityMetric.MAX_HEALTH,
                EntityMetric.WIDTH,
                EntityMetric.HEIGHT,
                EntityMetric.KIND,
                EntityMetric.ATTACK_DAMAGE,
                EntityMetric.ARMOR,
                EntityMetric.MOVEMENT_SPEED,
                EntityMetric.UNDEAD,
                EntityMetric.FIRE_IMMUNE,
                EntityMetric.EYE_HEIGHT,
                EntityMetric.BABY_HEIGHT,
                EntityMetric.PEACEFUL);
    }

    @Override
    protected MetricValue value(EntityEncyclopedia.Entry row, EncyclopediaProperty<?> property) {
        return property instanceof EntityMetric metric
                ? row.value(metric)
                : MetricValue.unavailable();
    }

    @Override
    protected String name(EntityEncyclopedia.Entry row) {
        return row.name();
    }

    @Override
    protected String id(EntityEncyclopedia.Entry row) {
        return row.id();
    }

    @Override
    protected void startSearch() {
        if (entries == null) return;
        results =
                EntityEncyclopedia.search(entries, query, null).stream()
                        .filter(
                                entry ->
                                        filters.entrySet().stream()
                                                .allMatch(
                                                        filter ->
                                                                filter.getValue()
                                                                        .matches(
                                                                                value(
                                                                                        entry,
                                                                                        filter
                                                                                                .getKey()))))
                        .toList();
    }

    @Override
    protected boolean searchComplete() {
        return true;
    }

    @Override
    protected int searchProgress() {
        return 100;
    }

    @Override
    protected List<EntityEncyclopedia.Entry> results() {
        return results;
    }

    @Override
    protected int total() {
        return entries == null ? 0 : entries.size();
    }

    @Override
    protected boolean same(EntityEncyclopedia.Entry first, EntityEncyclopedia.Entry second) {
        return first.type() == second.type();
    }

    @Override
    protected List<EncyclopediaTags.Suggestion> tagSuggestions(String word) {
        return EncyclopediaTags.suggest(BuiltInRegistries.ENTITY_TYPE, word, 8);
    }

    @Override
    protected String giveCommand(EntityEncyclopedia.Entry entry) {
        return entry.type().canSummon() ? "summon " + EntityType.getKey(entry.type()) : null;
    }

    @Override
    protected String giveLabel() {
        return UiText.mark("Summon");
    }

    @Override
    protected String giveUnavailable() {
        return UiText.mark("This entity cannot be summoned.");
    }

    @Override
    protected String givenLabel() {
        return UiText.mark("Summoned");
    }

    @Override
    protected String noun() {
        return UiText.text("entities");
    }

    @Override
    protected String context() {
        return CONTEXT;
    }

    @Override
    protected void icon(
            GuiGraphicsExtractor graphics, EntityEncyclopedia.Entry entry, int x, int y) {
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

    @Override
    protected List<Section> sections(EntityEncyclopedia.Entry entry) {
        List<Section> sections = new ArrayList<>();
        List<PocketList.Row> size = new ArrayList<>();
        size.add(previewRow(entry));
        addMetrics(size, entry, EntityMetric.Group.SIZE);
        sections.add(new Section(UiText.mark("Size"), size));

        shownDrops = null;
        dropsHeader = null;
        List<PocketList.Row> drops = new ArrayList<>();
        if (entry.living()) {
            shownDrops = EncyclopediaDrops.State.of(minecraft, entry.type());
            dropsHeader = EncyclopediaDrops.addRows(drops, font, details, width, shownDrops);
        } else
            drops.add(
                    EncyclopediaRows.text(
                            font, details, UiText.mark("Not a living entity."), MUTED));
        sections.add(new Section(UiText.mark("Drops"), drops));

        List<PocketList.Row> attributes = new ArrayList<>();
        if (!entry.living())
            attributes.add(
                    EncyclopediaRows.text(
                            font, details, UiText.mark("Not a living entity."), MUTED));
        else {
            List<EncyclopediaRows.Cell> cells = new ArrayList<>();
            for (var attribute : entry.attributeList()) {
                String note = EntityNotes.attribute(entry.type(), attribute);
                String value = MetricValue.format(EntityMetric.round(entry.attribute(attribute)));
                cells.add(
                        new EncyclopediaRows.Cell(
                                Component.translatable(attribute.value().getDescriptionId())
                                        .getString(),
                                note.isEmpty() ? value : value + " ~",
                                TEXT,
                                attribute.key().identifier()
                                        + (note.isEmpty() ? "" : "\n" + note)));
            }
            EncyclopediaRows.addCells(attributes, font, details, cells, width);
        }
        sections.add(new Section(UiText.mark("Attributes"), attributes));

        List<PocketList.Row> traits = new ArrayList<>();
        addMetrics(traits, entry, EntityMetric.Group.TRAITS);
        sections.add(new Section(UiText.mark("Traits"), traits));

        List<PocketList.Row> spawning = new ArrayList<>();
        addMetrics(spawning, entry, EntityMetric.Group.SPAWNING);
        sections.add(new Section(UiText.mark("Spawning"), spawning));

        sections.add(
                new Section(
                        UiText.mark("Tags"),
                        EncyclopediaRows.tags(font, details, entry.tags(), this::searchTag)));
        return sections;
    }

    private void addMetrics(
            List<PocketList.Row> rows, EntityEncyclopedia.Entry entry, EntityMetric.Group group) {
        List<EncyclopediaRows.Cell> cells = new ArrayList<>();
        for (EntityMetric metric : EntityMetric.values())
            // Length always equals width, which the row before it shows.
            if (metric.section() == group && metric != EntityMetric.LENGTH)
                cells.add(cell(metric, entry.value(metric), metric.note(entry), true));
        EncyclopediaRows.addCells(rows, font, details, cells, width);
    }

    @Override
    protected void drawDetailsOverlay(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (dropsHeader == null || details == null) return;
        double scroll = details.scrollAmount();
        int headerStart = -1, dropsEnd = -1, y = 0;
        for (var row : details.children()) {
            Object key = row.focusKey();
            if (EncyclopediaDrops.HEADER_KEY.equals(key)) headerStart = y;
            else if (headerStart >= 0
                    && key instanceof String text
                    && text.startsWith("section:")) {
                dropsEnd = y;
                break;
            }
            y += row.height();
        }
        if (dropsEnd < 0) dropsEnd = y;
        if (headerStart < 0 || scroll <= headerStart || scroll >= dropsEnd - 18) return;
        int top = details.getY() + 1;
        int height = EncyclopediaDrops.HEADER_HEIGHT + 2;
        graphics.fill(
                details.getX() + 1,
                top,
                details.getRight() - 7,
                top + height,
                PocketStyle.SURFACE | 0xFF000000);
        graphics.fill(
                details.getX() + 1,
                top + height - 1,
                details.getRight() - 7,
                top + height,
                PocketStyle.LINE);
        boolean hovered =
                mouseX >= details.getX() + 1
                        && mouseX < details.getRight() - 7
                        && mouseY >= top
                        && mouseY < top + height;
        dropsHeader.draw(
                graphics,
                font,
                width,
                details.getRowLeft(),
                top + 3,
                details.getRowWidth(),
                hovered,
                mouseX,
                mouseY);
    }

    @Override
    protected void tickDetails() {
        if (selected != null
                && selected.living()
                && details != null
                && !EncyclopediaDrops.State.of(minecraft, selected.type()).equals(shownDrops))
            refreshDetailsInPlace();
    }

    /** The hitbox next to a one-block cube, with the eye height marked. */
    private PocketList.Row previewRow(EntityEncyclopedia.Entry entry) {
        // At most half the details, so short windows still show the values below it.
        int height =
                Math.max(
                        60,
                        Math.min(Math.clamp(detailWidth / 3, 90, 150), details.getHeight() / 2));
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
                    int legendX = x + row.getContentWidth() - 3;
                    for (int i = 1; i >= 0; i--) {
                        String label = UiText.text(i == 0 ? "Hitbox" : "Eyes");
                        legendX -= font.width(label);
                        if (legendX < x + 12) break;
                        graphics.text(font, label, legendX, legendY, MUTED);
                        graphics.fill(
                                legendX - 8, legendY + 1, legendX - 2, legendY + 7, colors[i]);
                        legendX -= 14;
                    }
                });
    }

    // For tests.

    public EntityEncyclopedia.Entry selectedEntity() {
        return selected;
    }
}
