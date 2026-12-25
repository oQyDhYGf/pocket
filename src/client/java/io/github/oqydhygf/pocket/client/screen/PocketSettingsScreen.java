package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.map.MapClientService;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.config.SettingsUndo;
import io.github.oqydhygf.pocket.map.MapTileStore;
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
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/** Sidebar, sections, and controls are generated from registered setting metadata. */
public final class PocketSettingsScreen extends Screen {
    private static final int TEXT = PocketStyle.TEXT;
    private static final int MUTED = PocketStyle.MUTED;
    private Screen parent;
    private Screen lastScreen = this;
    private SavedScansScreen savedScans;
    private BlockEncyclopediaScreen blocks;
    private EntityEncyclopediaScreen entities;
    private final PocketSettings settings;
    private final List<String> categories = new ArrayList<>(List.of(UiText.mark("All settings")));
    private final Map<String, Double> scrollPositions = new LinkedHashMap<>();
    private final Set<SectionKey> collapsedSections = new HashSet<>();
    private final Set<SectionKey> knownSubsections = new HashSet<>();
    private String query = "";
    private String category = "Projectiles";
    private String error = "";
    private SettingsList list;
    private SettingsRows rowBuilder;
    private EditBox search;
    private Button reset;
    private Button searchScope;
    private Button sectionNavigation;
    private final SettingsUndo resetUndo = new SettingsUndo();
    private final Map<String, String> numberDrafts = new LinkedHashMap<>();
    private boolean globalSearch;
    private boolean compact;
    private int listTop;
    private int searchY;
    private Button closeWithoutSaving;
    private Button done;
    private ReadableText saveFeedback;
    private ServerModStatus serverStatus;
    private int panelLeft;
    private int panelWidth;
    private int sidebarWidth;
    private int categoryRowHeight;
    private int contentLeft;
    private int contentWidth;
    private int bodyBottom;
    private int matchingCount;

    public PocketSettingsScreen(Screen parent, PocketSettings settings) {
        super(UiText.component("Pocket"));
        this.parent = parent;
        this.settings = settings;
        List<String> registered =
                settings.store.settings().stream().map(Setting::category).distinct().toList();
        PocketSettings.CATEGORY_ORDER.stream()
                .filter(registered::contains)
                .forEach(categories::add);
        registered.stream().filter(name -> !categories.contains(name)).forEach(categories::add);
        if (!categories.contains(category)) category = categories.getFirst();
    }

    /** Restore this menu's place while returning to the screen that opened it this time. */
    public void reopen(Screen parent) {
        if (parent != null
                && (parent == this
                        || parent == savedScans
                        || parent == blocks
                        || parent == entities)) return;
        this.parent = parent;
        // A map kept from a world that has since closed would show and request that world.
        if (lastScreen instanceof MapScreen map && map.fromClosedWorld()) lastScreen = this;
        Minecraft.getInstance().gui.setScreen(lastScreen);
    }

    @Override
    public void added() {
        remember(this);
    }

    /**
     * Leaves the menu from one of its tabs, back to where the menu was opened from (usually the
     * game), saving settings like Done does. When saving fails the settings tab shows the error.
     */
    void exit() {
        saveAndLeave();
    }

    void remember(Screen screen) {
        lastScreen = screen;
    }

    void openSavedScans() {
        minecraft.gui.setScreen(savedScans());
    }

    /** The saved scans tab, kept between visits like the other tabs. */
    SavedScansScreen savedScans() {
        if (savedScans == null)
            savedScans = new SavedScansScreen(this, PocketClient.scans(), settings);
        return savedScans;
    }

    void openBlocks() {
        if (blocks == null) blocks = new BlockEncyclopediaScreen(this);
        minecraft.gui.setScreen(blocks);
    }

    void openEntities() {
        if (entities == null) entities = new EntityEncyclopediaScreen(this);
        minecraft.gui.setScreen(entities);
    }

    @Override
    protected void init() {
        if (list != null) scrollPositions.put(category, list.scrollAmount());
        AppTabs.add(this::addRenderableWidget, AppTabs.Tab.SETTINGS, this);
        panelWidth = Math.min(width - 16, 900);
        panelLeft = (width - panelWidth) / 2;
        int top = PocketStyle.CONTENT_TOP;
        bodyBottom = height - 30;
        // Rows give up a little height before the sidebar collapses into a dropdown.
        categoryRowHeight = Math.min(18, (bodyBottom - top - 8) / categories.size());
        compact = panelWidth < 400 || categoryRowHeight < 14;
        int longest =
                categories.stream()
                        .mapToInt(name -> font.width(UiText.text(name)))
                        .max()
                        .orElse(60);
        sidebarWidth = compact ? 0 : Math.clamp(longest + 32, 96, 150);
        contentLeft = compact ? panelLeft : panelLeft + sidebarWidth + 8;
        contentWidth = compact ? panelWidth : panelWidth - sidebarWidth - 8;
        // Inside the content panel: a header row, the search row, then the list.
        searchY = top + 26;
        listTop = searchY + 24;
        int sectionsWidth = Math.min(110, contentWidth / 3);
        if (compact) {
            addRenderableWidget(
                    CategoryDropdownScreen.button(
                            this,
                            UiText.mark("Settings category"),
                            categories,
                            category,
                            this::selectCategory,
                            contentLeft + 6,
                            top + 4,
                            contentWidth - sectionsWidth - 16));
        } else {
            CategoryList sidebar =
                    addRenderableWidget(
                            new CategoryList(
                                    sidebarWidth - 8, Math.max(32, bodyBottom - top - 8), top + 4));
            sidebar.updateSizeAndPosition(
                    sidebarWidth - 8, sidebar.getHeight(), panelLeft + 4, top + 4);
            categories.forEach(name -> sidebar.addCategory(new CategoryRow(name)));
            sidebar.revealCategory();
        }
        addSectionNavigation(
                contentLeft + contentWidth - 6 - sectionsWidth, top + 4, sectionsWidth);
        search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                contentLeft + 6,
                                searchY,
                                contentWidth - 12 - 20 - 4 - 64 - 4,
                                PocketStyle.CONTROL_HEIGHT,
                                UiText.component("Search settings")));
        search.setMaxLength(100);
        search.setValue(query);
        search.setResponder(
                value -> {
                    query = value;
                    refreshList(false);
                });
        SearchClearButton clearSearch = addRenderableWidget(new SearchClearButton(search));
        searchScope =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("This tab"),
                                        button -> {
                                            globalSearch = !globalSearch;
                                            updateSearchHint();
                                            refreshList(false);
                                        })
                                .bounds(
                                        clearSearch.getRight() + 4,
                                        searchY,
                                        64,
                                        PocketStyle.CONTROL_HEIGHT)
                                .createNarration(
                                        ignored ->
                                                UiText.component(
                                                        globalSearch
                                                                        || category.equals(
                                                                                "All settings")
                                                                ? "Search scope: all categories"
                                                                : "Search scope: this category"))
                                .build());
        PocketStyle.selected(searchScope, () -> globalSearch || category.equals("All settings"));
        updateSearchHint();
        list =
                addRenderableWidget(
                        new SettingsList(
                                contentWidth, Math.max(32, bodyBottom - listTop), listTop));
        list.updateSizeAndPosition(contentWidth, list.getHeight(), contentLeft, listTop);
        rowBuilder = new SettingsRows(this, minecraft, font);
        refreshList(true);

        // The status sits at the left, as wide as its own text, so its tooltip covers only it.
        serverStatus = addRenderableWidget(new ServerModStatus(font));
        serverStatus.setPosition(panelLeft, height - 24);
        serverStatus.fitWithin(panelWidth - 178);
        // One button resets the tab; right after a reset that changed something it offers to
        // undo it instead, until the undo is used or another tab is chosen.
        reset =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("Reset tab"),
                                        button -> {
                                            double scroll = list.scrollAmount();
                                            if (resetUndo.available()) resetUndo.restore();
                                            else
                                                resetUndo.reset(
                                                        settings.store.settings().stream()
                                                                .filter(this::matchesCategory)
                                                                .toList());
                                            numberDrafts.clear();
                                            refreshList(false);
                                            list.setScrollAmount(scroll);
                                            updateResetLabel();
                                        })
                                .bounds(
                                        panelLeft + panelWidth - 170,
                                        height - 24,
                                        86,
                                        PocketStyle.CONTROL_HEIGHT)
                                .build());
        updateResetLabel();
        done =
                addRenderableWidget(
                        PocketStyle.button(
                                        Component.translatable(
                                                error.isEmpty()
                                                        ? "gui.done"
                                                        : "pocket.settings.retry"),
                                        button -> onClose())
                                .bounds(
                                        panelLeft + panelWidth - 80,
                                        height - 24,
                                        80,
                                        PocketStyle.CONTROL_HEIGHT)
                                .primary()
                                .build());
        closeWithoutSaving =
                addRenderableWidget(
                        PocketStyle.button(
                                        Component.translatable(
                                                "pocket.settings.close_without_saving"),
                                        button -> {
                                            // A later save may work; this screen is reused.
                                            error = "";
                                            minecraft.gui.setScreen(parent);
                                        })
                                .tooltip(
                                        Tooltip.create(
                                                Component.translatable(
                                                        "pocket.settings.close_without_saving.hint")))
                                .bounds(
                                        contentLeft + 6,
                                        bodyBottom - 24,
                                        Math.min(180, contentWidth - 16),
                                        PocketStyle.CONTROL_HEIGHT)
                                .build());
        closeWithoutSaving.visible = !error.isEmpty();
        saveFeedback = addRenderableWidget(new ReadableText(Component.literal(error)).alert());
        updateSaveFeedback();
    }

    @Override
    protected void setInitialFocus() {
        if (saveFeedback != null && saveFeedback.visible) setInitialFocus(saveFeedback);
        else super.setInitialFocus();
    }

    private void updateSaveFeedback() {
        saveFeedback.visible = !error.isEmpty();
        saveFeedback.setMessage(Component.literal(error));
        int errorHeight = font.split(Component.literal(error), contentWidth - 16).size() * 9;
        saveFeedback.setRectangle(
                contentWidth - 12, errorHeight + 4, contentLeft + 6, bodyBottom - 40 - errorHeight);
        list.updateSizeAndPosition(
                contentWidth,
                Math.max(32, bodyBottom - listTop - (error.isEmpty() ? 0 : errorHeight + 44)),
                contentLeft,
                listTop);
    }

    private void addSectionNavigation(int x, int y, int width) {
        Map<String, SectionKey> sections = new LinkedHashMap<>();
        settings.store.settings().stream()
                .filter(this::matchesCategory)
                .sorted(
                        Comparator.<Setting<?>>comparingInt(Setting::sectionOrder)
                                .thenComparingInt(Setting::subsectionOrder))
                .forEach(
                        setting -> {
                            String section = UiText.text(setting.section());
                            String prefix =
                                    category.equals("All settings")
                                            ? UiText.format(
                                                    "%s / %s",
                                                    UiText.text(setting.category()), section)
                                            : section;
                            sections.putIfAbsent(
                                    prefix,
                                    new SectionKey(setting.category(), setting.section(), ""));
                            if (!setting.subsection().isEmpty())
                                sections.putIfAbsent(
                                        UiText.format(
                                                "%s / %s",
                                                prefix, UiText.text(setting.subsection())),
                                        new SectionKey(
                                                setting.category(),
                                                setting.section(),
                                                setting.subsection()));
                        });
        Button navigation =
                CategoryDropdownScreen.button(
                        this,
                        UiText.mark("Jump to section"),
                        new ArrayList<>(sections.keySet()),
                        UiText.mark("Sections"),
                        value -> jumpToSection(sections.get(value)),
                        x,
                        y,
                        width);
        navigation.setTooltip(Tooltip.create(UiText.component("Jump to a section.")));
        addRenderableWidget(navigation);
        sectionNavigation = navigation;
    }

    private void jumpToSection(SectionKey key) {
        if (key == null) return;
        if (!category.equals(key.category())) selectCategory(key.category());
        globalSearch = false;
        query = "";
        search.setValue("");
        collapsedSections.remove(new SectionKey(key.category(), key.section(), ""));
        collapsedSections.remove(key);
        if (!key.subsection().isEmpty()) knownSubsections.add(key);
        updateSearchHint();
        refreshList(false);
        list.children().stream()
                .filter(row -> key.equals(row.focusKey()))
                .findFirst()
                .ifPresent(
                        row ->
                                list.setScrollAmount(
                                        list.scrollAmount() + row.getY() - list.getY() - 4));
    }

    boolean compact() {
        return compact;
    }

    String numberDraft(Setting<?> setting) {
        return numberDrafts.getOrDefault(setting.key(), setting.displayValue());
    }

    boolean hasNumberDraft(Setting<?> setting) {
        return numberDrafts.containsKey(setting.key());
    }

    void numberDraft(Setting<?> setting, String text, boolean valid) {
        if (valid) numberDrafts.remove(setting.key());
        else numberDrafts.put(setting.key(), text);
    }

    private boolean searchingAll() {
        return category.equals("All settings") || globalSearch && !query.isBlank();
    }

    private boolean matchesCategory(Setting<?> setting) {
        return category.equals("All settings") || category.equals(setting.category());
    }

    private void selectCategory(String next) {
        if (category.equals(next)) return;
        scrollPositions.put(category, list.scrollAmount());
        category = next;
        resetUndo.clear();
        if (sectionNavigation != null) {
            int x = sectionNavigation.getX(),
                    y = sectionNavigation.getY(),
                    w = sectionNavigation.getWidth();
            removeWidget(sectionNavigation);
            addSectionNavigation(x, y, w);
        }
        globalSearch = false;
        query = "";
        search.setValue("");
        updateSearchHint();
        updateResetLabel();
        refreshList(true);
    }

    private void updateSearchHint() {
        search.setHint(
                UiText.component(
                        category.equals("All settings") || globalSearch
                                ? "Search all settings…"
                                : "Search this category…"));
        searchScope.active = !category.equals("All settings");
        searchScope.setMessage(
                UiText.component(
                        globalSearch || category.equals("All settings") ? "All tabs" : "This tab"));
        searchScope.setTooltip(
                category.equals("All settings")
                        ? null
                        : Tooltip.create(
                                UiText.component(
                                        globalSearch
                                                ? "Limit search to this category."
                                                : "Search all categories.")));
    }

    private void updateResetLabel() {
        if (reset == null) return;
        reset.setMessage(
                UiText.component(
                        resetUndo.available()
                                ? "Undo reset"
                                : category.equals("All settings") ? "Reset all" : "Reset tab"));
        reset.setTooltip(
                resetUndo.available()
                        ? Tooltip.create(UiText.component("Undo the last reset; keep later edits."))
                        : null);
    }

    record SectionKey(String category, String section, String subsection) {}

    /** Rows a section shows after its settings: Map → Recording ends with the saved map. */
    private List<SettingsRows.Row> extraRows(SectionKey group) {
        if (!group.category().equals("Map") || !group.section().equals("Recording"))
            return List.of();
        Button clear =
                PocketStyle.button(UiText.component("Clear…"), button -> confirmClearMap())
                        .tooltip(
                                Tooltip.create(
                                        UiText.component(
                                                "Delete the map saved for this world, in every dimension.")))
                        .bounds(0, 0, 64, PocketStyle.CONTROL_HEIGHT)
                        .build();
        return List.of(
                rowBuilder.action(
                        "map storage",
                        UiText.mark("Saved map for this world"),
                        () -> {
                            // Worked out as the row is drawn, so the button follows it.
                            MapTileStore.DiskUsage usage = mapUsage();
                            clear.active = usage != null && usage.files() > 0;
                            return mapUsageStatus(usage);
                        },
                        clear));
    }

    /** The current world's map size on disk, or null when it is unknown or being cleared. */
    private static MapTileStore.@Nullable DiskUsage mapUsage() {
        MapClientService map = PocketClient.map();
        if (map == null || !map.inWorld() || map.clearing()) return null;
        return map.diskUsage();
    }

    private static String mapUsageStatus(MapTileStore.@Nullable DiskUsage usage) {
        MapClientService map = PocketClient.map();
        if (map == null || !map.inWorld())
            return UiText.text("Join a world to see the space its map takes.");
        if (map.clearing()) return UiText.text("Clearing…");
        if (usage == null) return UiText.text("Measuring…");
        if (usage.files() == 0) return UiText.text("Nothing saved yet.");
        return UiText.format("%s on disk", diskSize(usage.bytes()));
    }

    /** A size in KiB, MiB or GiB, matching the units of the cache settings. */
    static String diskSize(long bytes) {
        double kib = bytes / 1024.0;
        if (kib < 1024) return UiText.format("%s KiB", (long) Math.ceil(kib));
        double mib = kib / 1024;
        if (mib < 1024) return UiText.format("%s MiB", String.format(Locale.ROOT, "%.1f", mib));
        return UiText.format("%s GiB", String.format(Locale.ROOT, "%.2f", mib / 1024));
    }

    private void confirmClearMap() {
        MapClientService map = PocketClient.map();
        MapTileStore.DiskUsage usage = mapUsage();
        if (map == null || usage == null) return;
        String size = diskSize(usage.bytes());
        minecraft.gui.setScreen(
                new ConfirmPopupScreen(
                        this,
                        UiText.component("Clear this world's map?"),
                        map.recording()
                                ? UiText.component(
                                        "Deletes the map saved for this world (%s), in every dimension. Waypoints and scans stay. This can't be undone, and while Record map is on, the chunks around you are recorded again right away.",
                                        size)
                                : UiText.component(
                                        "Deletes the map saved for this world (%s), in every dimension. Waypoints and scans stay. This can't be undone.",
                                        size),
                        UiText.component("Clear map"),
                        map::clearMap));
    }

    String query() {
        return query;
    }

    int rowWidth() {
        return list.getRowWidth();
    }

    boolean sectionExpanded(SectionKey key) {
        return !collapsedSections.contains(key) || !query.isBlank();
    }

    void toggleSection(SectionKey key) {
        double scroll = list.scrollAmount();
        boolean opening = !collapsedSections.add(key);
        if (opening) collapsedSections.remove(key);
        refreshList(false);
        list.setScrollAmount(scroll);
    }

    private void refreshList(boolean restoreScroll) {
        if (list == null) return;
        String term = query.toLowerCase(Locale.ROOT).strip();
        Map<SectionKey, List<Setting<?>>> groups = new LinkedHashMap<>();
        Map<SectionKey, Setting<?>> subsectionToggles = new LinkedHashMap<>();
        for (Setting<?> setting : settings.store.settings())
            if (setting.isSubsectionToggle())
                subsectionToggles.put(
                        new SectionKey(setting.category(), setting.section(), setting.subsection()),
                        setting);
        matchingCount = 0;
        for (Setting<?> setting :
                settings.store.settings().stream()
                        .sorted(
                                Comparator.<Setting<?>>comparingInt(
                                                setting -> {
                                                    int order =
                                                            categories.indexOf(setting.category());
                                                    return order < 0 ? categories.size() : order;
                                                })
                                        .thenComparingInt(Setting::sectionOrder)
                                        .thenComparingInt(Setting::subsectionOrder))
                        .toList()) {
            if (!searchingAll() && !matchesCategory(setting)) continue;
            if (setting.parentSetting() != null) continue;
            String searchable =
                    setting.label()
                            + " "
                            + UiText.text(setting.section())
                            + " "
                            + UiText.text(setting.subsection())
                            + " "
                            + setting.description()
                            + " "
                            + UiText.text(setting.category());
            for (Setting.Option option : setting.options())
                searchable += " " + option.setting().label() + " " + option.setting().description();
            if (!PocketSearch.matches(term, searchable)) continue;
            SectionKey group = new SectionKey(setting.category(), setting.section(), "");
            groups.computeIfAbsent(group, ignored -> new ArrayList<>()).add(setting);
            matchingCount++;
        }
        List<SettingsRows.Row> rows = new ArrayList<>();
        groups.forEach(
                (group, entries) -> {
                    String heading =
                            searchingAll()
                                    ? UiText.format(
                                            "%s / %s",
                                            UiText.text(group.category()),
                                            UiText.text(group.section()))
                                    : entries.getFirst().section();
                    rows.add(rowBuilder.heading(heading, group));
                    if (collapsedSections.contains(group) && term.isEmpty()) return;
                    String previousSubsection = "";
                    for (Setting<?> setting : entries) {
                        String subsection = setting.subsection();
                        SectionKey key =
                                new SectionKey(group.category(), group.section(), subsection);
                        if (!subsection.isEmpty() && !subsection.equals(previousSubsection)) {
                            if (knownSubsections.add(key)) collapsedSections.add(key);
                            rows.add(
                                    rowBuilder.heading(
                                            subsection,
                                            key,
                                            SettingsRows.SUBSECTION_INDENT,
                                            subsectionToggles.get(key)));
                        }
                        if (!setting.isSubsectionToggle()
                                && (subsection.isEmpty()
                                        || !collapsedSections.contains(key)
                                        || !term.isEmpty())) rows.add(rowBuilder.setting(setting));
                        previousSubsection = subsection;
                    }
                    rows.addAll(extraRows(group));
                });
        list.populate(rows);
        list.setScrollAmount(restoreScroll ? scrollPositions.getOrDefault(category, 0.0) : 0);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        AppTabs.extractBar(graphics, width);
        int top = PocketStyle.CONTENT_TOP;
        if (!compact) PocketStyle.panel(graphics, panelLeft, top, sidebarWidth, bodyBottom - top);
        PocketStyle.panel(graphics, contentLeft, top, contentWidth, bodyBottom - top);
        graphics.fill(
                contentLeft + 1,
                listTop - 3,
                contentLeft + contentWidth - 1,
                listTop - 2,
                PocketStyle.LINE);
        if (!compact) {
            String heading =
                    searchingAll()
                            ? UiText.text("All categories")
                            : category.equals("Ranges")
                                    // Range labels use * in both layouts; explain it here too.
                                    ? UiText.format(
                                            "%s (%s)",
                                            UiText.text(category),
                                            UiText.text("* = search padding"))
                                    : UiText.text(category);
            // The count only matters while searching, where it is the number of matches.
            String count =
                    query.isBlank()
                            ? ""
                            : UiText.format(
                                    matchingCount == 1 ? "%s setting" : "%s settings",
                                    matchingCount);
            int room = contentWidth - Math.min(110, contentWidth / 3) - 24 - font.width(count) - 8;
            String shown = PocketStyle.fit(font, heading, room);
            graphics.text(font, shown, contentLeft + 8, top + 9, TEXT, false);
            if (!count.isEmpty())
                graphics.text(
                        font, count, contentLeft + 16 + font.width(shown), top + 9, MUTED, false);
        }

        super.extractRenderState(graphics, mouseX, mouseY, delta);
        if (list.children().isEmpty())
            graphics.centeredText(
                    font,
                    UiText.text("No matching settings"),
                    contentLeft + contentWidth / 2,
                    listTop + 16,
                    MUTED);
        int errorY = saveFeedback.getY() + 2;
        for (var line : font.split(Component.literal(error), contentWidth - 16)) {
            graphics.text(font, line, contentLeft + 8, errorY, PocketStyle.RED);
            errorY += 9;
        }
    }

    @Override
    public void onClose() {
        saveAndLeave();
    }

    /**
     * Saves and returns to where the menu was opened from. When saving fails, shows the settings
     * tab with the error, Retry and Close without saving instead.
     */
    private void saveAndLeave() {
        if (settings.store.save()) {
            error = "";
            minecraft.gui.setScreen(parent);
            return;
        }
        error =
                Component.translatable(
                                "pocket.settings.save_failed",
                                Objects.requireNonNullElse(
                                        settings.store.lastFailure(), "unknown error"))
                        .getString();
        // Opening this tab builds its controls for the error; an open one updates them.
        if (minecraft.gui.screen() != this) minecraft.gui.setScreen(this);
        closeWithoutSaving.visible = true;
        done.setMessage(Component.translatable("pocket.settings.retry"));
        updateSaveFeedback();
        setFocused(saveFeedback);
    }

    private final class SettingsList extends StyledList<SettingsRows.Row> {
        SettingsList(int width, int height, int top) {
            super(PocketSettingsScreen.this.minecraft, width, height, top, 52);
        }

        void populate(List<SettingsRows.Row> rows) {
            var focus = new ListFocus<>(this, SettingsRows.Row::focusKey);
            clearEntries();
            rows.forEach(row -> addEntry(row, row.rowHeight()));
            focus.restore(this, SettingsRows.Row::focusKey);
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
            boolean handled = super.mouseClicked(event, doubleClick);
            ListFocus.repair(this, SettingsRows.Row::focusKey);
            return handled;
        }

        @Override
        public int getRowLeft() {
            return getX() + 4;
        }

        @Override
        public int getRowWidth() {
            return Math.max(80, getWidth() - 16);
        }

        @Override
        protected int scrollBarX() {
            return getRight() - 7;
        }
    }

    private final class CategoryList extends StyledList<CategoryRow> {
        CategoryList(int width, int height, int top) {
            super(PocketSettingsScreen.this.minecraft, width, height, top, categoryRowHeight);
        }

        void addCategory(CategoryRow row) {
            addEntry(row);
        }

        void revealCategory() {
            children().stream()
                    .filter(row -> row.name.equals(category))
                    .findFirst()
                    .ifPresent(this::scrollToEntry);
        }

        @Override
        public int getRowLeft() {
            return getX() + 4;
        }

        @Override
        public int getRowWidth() {
            return getWidth() - 8;
        }

        @Override
        protected int scrollBarX() {
            return getRight() - 5;
        }
    }

    private final class CategoryRow extends WidgetRow<CategoryRow> {
        private final String name;
        private final Button button;

        CategoryRow(String name) {
            this.name = name;
            button =
                    new PocketButton(
                            0,
                            0,
                            100,
                            PocketStyle.CONTROL_HEIGHT,
                            UiText.component(name),
                            ignored -> selectCategory(name),
                            n -> n.get()) {
                        @Override
                        protected void extractContents(
                                GuiGraphicsExtractor graphics,
                                int mouseX,
                                int mouseY,
                                float delta) {
                            boolean chosen = isSelected();
                            boolean hover = isHovered() || keyboardFocused();
                            if (chosen)
                                graphics.fill(
                                        getX(),
                                        getY(),
                                        getRight(),
                                        getBottom(),
                                        PocketStyle.SIGNAL_TINT);
                            else if (hover)
                                graphics.fill(
                                        getX(),
                                        getY(),
                                        getRight(),
                                        getBottom(),
                                        PocketStyle.HOVER_WASH);
                            if (keyboardFocused())
                                graphics.outline(
                                        getX(),
                                        getY(),
                                        getWidth(),
                                        getHeight(),
                                        PocketStyle.SIGNAL);
                            graphics.text(
                                    font,
                                    PocketStyle.fit(
                                            font, getMessage().getString(), getWidth() - 12),
                                    getX() + 6,
                                    getY() + (getHeight() - 8) / 2,
                                    chosen || hover ? PocketStyle.TEXT : PocketStyle.MUTED,
                                    false);
                        }
                    };
            PocketStyle.selected(button, () -> category.equals(name));
        }

        @Override
        protected void position() {
            button.setX(getContentX());
            button.setY(getContentY());
            button.setWidth(getContentWidth());
            button.setHeight(Math.clamp(getContentHeight(), 12, PocketStyle.CONTROL_HEIGHT));
        }

        @Override
        public void extractContent(
                GuiGraphicsExtractor graphics,
                int mouseX,
                int mouseY,
                boolean hovered,
                float delta) {
            position();
            button.extractRenderState(graphics, mouseX, mouseY, delta);
        }

        @Override
        protected List<? extends AbstractWidget> widgets() {
            return List.of(button);
        }
    }
}
