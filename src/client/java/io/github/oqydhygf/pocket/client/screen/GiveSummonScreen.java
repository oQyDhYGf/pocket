package io.github.oqydhygf.pocket.client.screen;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.client.command.CommandSlot;
import io.github.oqydhygf.pocket.client.command.CommandStructure;
import io.github.oqydhygf.pocket.client.command.SummonOptions;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;

/**
 * An inventory-style menu for {@code /give} and {@code /summon}. Browse every item by creative tab
 * or every entity by kind on the left; the right side holds every attribute the chosen entry
 * supports, grouped into sections you can jump between. The command it builds is always shown in
 * full at the bottom.
 */
public final class GiveSummonScreen extends Screen {
    private static final int ACCENT = PocketStyle.SIGNAL;
    private static final int CONTROL = PocketStyle.CONTROL_HEIGHT, ICON = 20;
    private static final List<String> TARGETS = List.of("@s", "@p", "@a");

    /**
     * Choices that persist while browsing, like a creative inventory's tab and scroll. The give and
     * summon menu keeps one for the whole session; a picker for a command argument starts its own.
     */
    private static final class Session {
        boolean mobs, blocks, atCrosshair;

        /** Whether a spawn egg's entity form is open instead of the egg's own attribute */
        boolean eggEntity;

        String itemCategory = "all", mobCategory = "all", blockCategory = "all";
        String itemKey, mobKey, blockKey;
        String query = "";
        int count = 1, target;
        final Map<String, ItemForm.State> itemStates = new HashMap<>();
        final Map<String, EntityForm.State> mobStates = new HashMap<>();
        final Map<String, BlockForm.State> blockStates = new HashMap<>();

        /** Which rider's form is open, as indices into each entity's rider */
        final List<Integer> riderPath = new ArrayList<>();
    }

    private static final Session RUN = new Session();
    private static final Set<EntityType<?>> BROKEN_PREVIEWS = new HashSet<>();

    private final Screen parent;
    private List<GiveSummonCatalog.Category> categories = List.of();

    /** What the grid shows, filtered and sorted once per search or category change. */
    private List<GiveSummonCatalog.Entry> shownEntries = List.of();

    private GiveSummonCatalog.Entry selected;
    private ItemStack result = ItemStack.EMPTY;
    private String command = "";
    private Component problem;
    private String status;
    private int statusTicks;
    private SlotGrid grid;
    private EditBox search;
    private PocketList details;
    private WrappedTextField bar;
    private Button itemsTab, mobsTab, copy, editor, run, reset, back;
    private final List<IconTab> iconTabs = new ArrayList<>();

    /**
     * Closed sections by their stable English IDs (not their translated titles), shared across
     * entries so the form keeps its shape while browsing.
     */
    private static final Set<String> CLOSED_ITEM_SECTIONS =
            new HashSet<>(Set.of("Enchantments", "Durability", "Look", "Behavior", "Attributes"));

    private static final Set<String> CLOSED_MOB_SECTIONS = new HashSet<>();
    private int left, contentWidth, paneTop, paneBottom, gridWidth, detailX, detailWidth;
    private int headerHeight, categoryLabelX, gridTop, formTopY;

    /** What a picker hands back to the command editor. */
    enum Pick {
        ITEM,
        BLOCK
    }

    private final Session s;
    private final Pick pick;
    private final boolean filter;
    private final Consumer<String> accept;

    /** In a picker, the value it opened with, kept whole so unknown parts survive editing. */
    private ItemStack pickBase = ItemStack.EMPTY;

    private String pickKey;

    private GiveSummonScreen(Screen parent) {
        super(UiText.component("Give & summon"));
        this.parent = parent;
        this.s = RUN;
        this.pick = null;
        this.filter = false;
        this.accept = null;
    }

    private GiveSummonScreen(
            Screen parent, Component title, Pick pick, boolean filter, Consumer<String> accept) {
        super(title);
        this.parent = parent;
        this.s = new Session();
        this.pick = pick;
        this.filter = filter;
        this.accept = accept;
        s.blocks = pick == Pick.BLOCK;
    }

    /**
     * The item editor for a command argument: the same grid and attributes as the give menu,
     * starting from the item already in the command. {@code filter} is for item predicates.
     */
    static GiveSummonScreen pickItem(
            Screen parent,
            Component title,
            String current,
            boolean filter,
            Consumer<String> accept) {
        var screen = new GiveSummonScreen(parent, title, Pick.ITEM, filter, accept);
        var client = Minecraft.getInstance();
        try {
            var input =
                    new ItemParser(client.player.connection.registryAccess())
                            .parse(new StringReader(current.strip()));
            ItemStack stack = input.createItemStack(1);
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            List<GiveSummonCatalog.Entry> entries =
                    GiveSummonCatalog.items(client).getFirst().entries().stream()
                            .filter(entry -> entry.id().equals(id))
                            .toList();
            // Its own variant, such as which potion, else the first one.
            entries.stream()
                    .filter(entry -> ItemStack.isSameItemSameComponents(entry.stack(), stack))
                    .findFirst()
                    .or(() -> entries.stream().findFirst())
                    .ifPresent(
                            entry -> {
                                screen.s.itemKey = entry.key();
                                screen.pickKey = entry.key();
                                screen.pickBase = stack;
                            });
        } catch (CommandSyntaxException | RuntimeException ignored) {
            // Tags, wildcards and half-typed values start from an empty choice.
        }
        return screen;
    }

    /** The block editor for a command argument, starting from the block already there. */
    static GiveSummonScreen pickBlock(
            Screen parent,
            Component title,
            String current,
            boolean filter,
            Consumer<String> accept) {
        var screen = new GiveSummonScreen(parent, title, Pick.BLOCK, filter, accept);
        var client = Minecraft.getInstance();
        try {
            var result =
                    BlockStateParser.parseForBlock(
                            client.player
                                    .connection
                                    .registryAccess()
                                    .lookupOrThrow(Registries.BLOCK),
                            current.strip(),
                            true);
            String id = BuiltInRegistries.BLOCK.getKey(result.blockState().getBlock()).toString();
            screen.s.blockKey = id;
            screen.s.blockStates.put(id, BlockForm.from(result));
        } catch (CommandSyntaxException | RuntimeException ignored) {
            // Tags and half-typed values start from an empty choice.
        }
        return screen;
    }

    /** Forgets world-specific previews after leaving a world. */
    public static void worldClosed() {
        GiveSummonCatalog.clear();
        RUN.mobStates.clear();
        RUN.itemStates.clear();
        RUN.riderPath.clear();
        RUN.eggEntity = false;
    }

    /** Opens the menu on the item or entity side; null keeps the last side used. */
    public static void open(Minecraft client, Screen parent, Boolean showMobs) {
        if (client.player == null) return;
        if (showMobs != null) RUN.mobs = showMobs;
        client.gui.setScreen(new GiveSummonScreen(parent));
    }

    String command() {
        return command;
    }

    boolean mobsShown() {
        return s.mobs;
    }

    GiveSummonCatalog.Entry selected() {
        return selected;
    }

    ItemStack result() {
        return result;
    }

    /** How many riders deep the open form is; 0 is the summoned entity itself. */
    int riderDepth() {
        return s.riderPath.size();
    }

    boolean canRun() {
        return run != null && run.active;
    }

    /** Whether the form shows an entity: the summoned one, a rider, or a spawn egg's entity. */
    boolean entityFormOpen() {
        return editingEntity();
    }

    // ---- Layout ----

    @Override
    protected void init() {
        if (minecraft.player == null) return;
        details = null;
        iconTabs.clear();
        if (pick == null) AppTabs.add(this::addRenderableWidget, AppTabs.Tab.GIVE, parent);
        left = 8;
        contentWidth = width - 16;
        paneTop = pick == null ? PocketStyle.CONTENT_TOP : 24;
        detailWidth = Math.clamp(contentWidth * 11 / 20, 180, 460);
        gridWidth = contentWidth - detailWidth - 8;
        detailX = left + gridWidth + 8;

        // Left column: what to browse, a search, the categories, then the grid.
        Component itemsLabel = UiText.component("Items"), mobsLabel = UiText.component("Entities");
        int segment = Math.max(font.width(itemsLabel), font.width(mobsLabel)) + 16;
        boolean oneRow = gridWidth - 8 >= segment * 2 + 90;
        itemsTab =
                PocketStyle.button(itemsLabel, button -> switchTab(false))
                        .bounds(left + 4, paneTop + 4, segment, CONTROL)
                        .segment()
                        .build();
        mobsTab =
                PocketStyle.button(mobsLabel, button -> switchTab(true))
                        .bounds(left + 3 + segment, paneTop + 4, segment, CONTROL)
                        .segment()
                        .build();
        PocketStyle.selected(itemsTab, () -> !s.mobs);
        PocketStyle.selected(mobsTab, () -> s.mobs);
        if (pick == null) {
            addRenderableWidget(itemsTab);
            addRenderableWidget(mobsTab);
        } else oneRow = true;
        int searchX =
                pick != null ? left + 4 : oneRow ? mobsTab.getRight() + PocketStyle.GAP : left + 4;
        int searchY = oneRow ? paneTop + 4 : paneTop + 4 + CONTROL + PocketStyle.GAP;
        search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                searchX,
                                searchY,
                                left + gridWidth - 4 - searchX,
                                CONTROL,
                                UiText.component("Search")));
        search.setMaxLength(100);
        search.setHint(
                s.blocks
                        ? UiText.component("Search blocks…")
                        : s.mobs
                                ? UiText.component("Search entities…")
                                : UiText.component("Search items…"));
        search.setValue(s.query);
        search.setResponder(
                value -> {
                    s.query = value;
                    refreshGrid(true);
                });
        categories =
                s.blocks
                        ? GiveSummonCatalog.blocks(minecraft)
                        : s.mobs
                                ? GiveSummonCatalog.mobs(minecraft)
                                : GiveSummonCatalog.items(minecraft);
        if (categories.stream().noneMatch(category -> category.key().equals(categoryKey())))
            setCategoryKey("all");
        int x = left + 4, y = search.getBottom() + PocketStyle.GAP;
        for (var category : categories) {
            if (x + ICON > left + gridWidth - 4) {
                x = left + 4;
                y += ICON + 2;
            }
            iconTabs.add(addRenderableWidget(new IconTab(category, x, y)));
            x += ICON + 2;
        }
        categoryLabelX = x + 4;
        gridTop = y + ICON + PocketStyle.GAP;

        // The command bar at the bottom grows to show the whole command.
        int buttonsWidth = 0;
        copy =
                PocketStyle.button(UiText.component("Copy"), button -> copy())
                        .tooltip(
                                Tooltip.create(
                                        UiText.component(
                                                "Copy with a leading slash, for chat or command blocks.")))
                        .build();
        editor =
                PocketStyle.button(UiText.component("Edit as text"), button -> openEditor())
                        .tooltip(
                                Tooltip.create(
                                        UiText.component(
                                                "Open this command in the command editor to change anything by hand.")))
                        .build();
        run =
                PocketStyle.button(
                                pick == Pick.BLOCK
                                        ? UiText.component("Use block")
                                        : pick == Pick.ITEM
                                                ? UiText.component("Use item")
                                                : s.mobs
                                                        ? UiText.component("Summon")
                                                        : UiText.component("Give"),
                                button -> run())
                        .primary()
                        .build();
        if (pick != null) {
            // A picker returns its value instead: Cancel and Use, like other choosers.
            copy = PocketStyle.button(UiText.component("Cancel"), button -> onClose()).build();
            editor.visible = false;
        }
        for (Button button : footerButtons()) buttonsWidth += button.getWidth() + PocketStyle.GAP;
        bar = new WrappedTextField(font, UiText.component("Command"));
        if (pick == null) bar.prefix("/");
        // A picker's value is colored as it reads inside a command.
        String context =
                pick == Pick.BLOCK ? "setblock ~ ~ ~ " : pick == Pick.ITEM ? "give @s " : "";
        bar.readOnly()
                .lines(2, Math.clamp(height / 6 / WrappedTextField.LINE, 2, 10))
                .colorizer(
                        text ->
                                Arrays.copyOfRange(
                                        CommandColors.forClient(context + text),
                                        context.length(),
                                        context.length() + text.length()));
        bar.setRectangle(contentWidth - buttonsWidth, 28, left, height - 34);
        addRenderableWidget(bar);
        for (Button button : footerButtons().reversed()) addRenderableWidget(button);
        grid =
                addRenderableWidget(
                        new SlotGrid(
                                font,
                                entry -> {
                                    select(entry);
                                    rebuildDetails(true);
                                },
                                entry -> {
                                    select(entry);
                                    rebuildDetails(true);
                                    run();
                                }));
        layoutBar();

        String key = s.blocks ? s.blockKey : s.mobs ? s.mobKey : s.itemKey;
        selected = null;
        refreshGrid(false);
        if (key != null)
            categories.stream()
                    .flatMap(category -> category.entries().stream())
                    .filter(entry -> entry.key().equals(key))
                    .findFirst()
                    .ifPresent(this::select);
        grid.setSelectedKey(selected == null ? null : selected.key());
        grid.reveal();
        if (selected == null || !editingEntity()) {
            s.riderPath.clear();
            if (selected == null || s.mobs || !ItemForm.spawnEgg(baseStack())) s.eggEntity = false;
        } else trimRiderPath();

        // Right column: the chosen entry's header, then its collapsible attribute sections.
        headerHeight =
                selected == null ? 0 : editingEntity() && currentInfo().living() != null ? 58 : 42;
        reset =
                addRenderableWidget(
                        PocketStyle.button(UiText.component("Reset"), button -> resetEntry())
                                .tooltip(
                                        Tooltip.create(
                                                UiText.component(
                                                        "Clear every attribute you set here.")))
                                .build());
        reset.setPosition(detailX + detailWidth - 4 - reset.getWidth(), paneTop + 4);
        reset.visible = selected != null;
        back =
                addRenderableWidget(
                        PocketStyle.button(UiText.component("Back"), button -> leaveRider())
                                .tooltip(
                                        Tooltip.create(
                                                s.riderPath.isEmpty()
                                                        ? UiText.component(
                                                                "Return to the spawn egg.")
                                                        : UiText.component(
                                                                "Return to the entity this one rides.")))
                                .build());
        back.setPosition(reset.getX() - PocketStyle.GAP - back.getWidth(), paneTop + 4);
        back.visible = selected != null && nested();
        formTopY = paneTop + headerHeight;
        details =
                addRenderableWidget(
                        new PocketList(
                                        minecraft,
                                        detailX,
                                        formTopY,
                                        detailWidth,
                                        Math.max(30, paneBottom - formTopY))
                                .unframed());
        rebuildDetails(false);
    }

    /**
     * The command bar is as tall as the command needs (up to a quarter of the screen), and the
     * panes above shrink to make room, so the whole command is always readable.
     */
    private void layoutBar() {
        int barWidth = bar.getWidth();
        int barHeight = Math.max(PocketStyle.CONTROL_HEIGHT + 4, bar.preferredHeight(barWidth));
        bar.setRectangle(barWidth, barHeight, left, height - 6 - barHeight);
        int bx = left + contentWidth;
        for (Button button : footerButtons().reversed()) {
            bx -= button.getWidth();
            button.setRectangle(button.getWidth(), PocketStyle.CONTROL_HEIGHT, bx, bar.getY());
            bx -= PocketStyle.GAP;
        }
        paneBottom = bar.getY() - 6;
        grid.setRectangle(
                gridWidth - 8,
                Math.max(SlotGrid.SLOT + 2, paneBottom - 4 - gridTop),
                left + 4,
                gridTop);
        if (details != null)
            details.updateSizeAndPosition(
                    detailWidth, Math.max(30, paneBottom - formTopY), detailX, formTopY);
    }

    /** The buttons beside the command bar, left to right. */
    private List<Button> footerButtons() {
        return pick == null ? List.of(copy, editor, run) : List.of(copy, run);
    }

    /** Leaves a rider's form, or a spawn egg's entity form, for the one it belongs to. */
    private void leaveRider() {
        if (!s.riderPath.isEmpty()) s.riderPath.removeLast();
        else if (s.eggEntity) s.eggEntity = false;
        else return;
        rebuildLater(false);
    }

    /** Whether the form shows an entity: a summoned one, or what a spawn egg spawns. */
    private boolean editingEntity() {
        return selected != null
                && (s.mobs || (!s.blocks && s.eggEntity && ItemForm.spawnEgg(baseStack())));
    }

    /** Whether the open form belongs to something else, so Back has somewhere to go. */
    private boolean nested() {
        return !s.riderPath.isEmpty() || (editingEntity() && !s.mobs);
    }

    private EntityType<?> rootType() {
        return s.mobs ? selected.type() : ItemForm.spawnType(baseStack(), itemState());
    }

    private EntityForm.State rootState() {
        return s.mobs ? mobState() : itemState().spawn;
    }

    /** The item an entry starts from: in a picker, the one from the command when it is chosen. */
    private ItemStack baseStack() {
        return selected != null && selected.key().equals(pickKey) && !pickBase.isEmpty()
                ? pickBase
                : selected.stack();
    }

    private BlockForm.State blockState() {
        return s.blockStates.computeIfAbsent(selected.key(), key -> new BlockForm.State());
    }

    /** Drops path steps that no longer exist, such as riders removed or reset meanwhile. */
    private void trimRiderPath() {
        EntityForm.State state = rootState();
        for (int depth = 0; depth < s.riderPath.size(); depth++) {
            int index = s.riderPath.get(depth);
            if (index < 0 || index >= state.passengers.size()) {
                s.riderPath.subList(depth, s.riderPath.size()).clear();
                return;
            }
            state = state.passengers.get(index).state();
        }
    }

    /**
     * Rebuilds after the current click finishes, so focus lands on live widgets rather than ones
     * the rebuild removed.
     */
    private void rebuildLater(boolean focusGrid) {
        minecraft.schedule(
                () -> {
                    if (minecraft.gui.screen() != this) return;
                    int firstRow = grid == null ? 0 : grid.firstRow();
                    rebuildWidgets();
                    grid.setFirstRow(firstRow);
                    grid.reveal();
                    if (focusGrid) setFocused(grid);
                });
    }

    /** The entity whose form is shown: the chosen one, or a rider of it. */
    private EntityType<?> currentType() {
        EntityType<?> type = rootType();
        EntityForm.State state = rootState();
        for (int index : s.riderPath) {
            if (index >= state.passengers.size()) break;
            var rider = state.passengers.get(index);
            type = rider.type();
            state = rider.state();
        }
        return type;
    }

    private EntityForm.State currentState() {
        EntityForm.State state = rootState();
        for (int index : s.riderPath) {
            if (index >= state.passengers.size()) break;
            state = state.passengers.get(index).state();
        }
        return state;
    }

    private GiveSummonCatalog.MobInfo currentInfo() {
        return GiveSummonCatalog.info(minecraft, currentType());
    }

    @Override
    protected void setInitialFocus() {
        setInitialFocus(search);
    }

    private String categoryKey() {
        return s.blocks ? s.blockCategory : s.mobs ? s.mobCategory : s.itemCategory;
    }

    private void setCategoryKey(String key) {
        if (s.blocks) s.blockCategory = key;
        else if (s.mobs) s.mobCategory = key;
        else s.itemCategory = key;
    }

    private GiveSummonCatalog.Category category() {
        return categories.stream()
                .filter(category -> category.key().equals(categoryKey()))
                .findFirst()
                .orElse(categories.isEmpty() ? null : categories.getFirst());
    }

    private void switchTab(boolean showMobs) {
        if (s.mobs == showMobs) return;
        // Switch after the click finishes, so nothing draws the old entry in the new mode.
        minecraft.schedule(
                () -> {
                    if (minecraft.gui.screen() != this) return;
                    s.mobs = showMobs;
                    status = null;
                    rebuildWidgets();
                    setFocused(search);
                });
    }

    private void refreshGrid(boolean resetScroll) {
        shownEntries = shown();
        grid.setEntries(shownEntries, resetScroll);
    }

    /** Entries matching the search; exact names, then names starting with it, come first. */
    private List<GiveSummonCatalog.Entry> shown() {
        var category = category();
        return category == null ? List.of() : GiveSummonCatalog.filter(category.entries(), s.query);
    }

    private void select(GiveSummonCatalog.Entry entry) {
        boolean changed = selected == null || !selected.key().equals(entry.key());
        // Re-selecting the remembered entry (as init does) keeps the open rider.
        if (!entry.key().equals(s.blocks ? s.blockKey : s.mobs ? s.mobKey : s.itemKey)) {
            s.riderPath.clear();
            s.eggEntity = false;
        }
        selected = entry;
        if (s.blocks) s.blockKey = entry.key();
        else if (s.mobs) s.mobKey = entry.key();
        else s.itemKey = entry.key();
        grid.setSelectedKey(entry.key());
        if (changed && details != null) {
            // The header and form depend on the entry; keep the grid in place.
            rebuildLater(getFocused() == grid || grid.isFocused());
            update();
            return;
        }
        update();
    }

    private GiveSummonCatalog.MobInfo info() {
        return GiveSummonCatalog.info(minecraft, selected.type());
    }

    private ItemForm.State itemState() {
        return s.itemStates.computeIfAbsent(selected.key(), key -> new ItemForm.State(baseStack()));
    }

    private EntityForm.State mobState() {
        return s.mobStates.computeIfAbsent(selected.key(), key -> new EntityForm.State());
    }

    /** Clears what was set on the open form: the entry itself, or the rider being edited. */
    private void resetEntry() {
        if (selected == null) return;
        trimRiderPath();
        if (editingEntity() && !s.riderPath.isEmpty()) {
            EntityForm.State state = rootState();
            for (int i = 0; i < s.riderPath.size() - 1; i++)
                state = state.passengers.get(s.riderPath.get(i)).state();
            int index = s.riderPath.getLast();
            var rider = state.passengers.get(index);
            state.passengers.set(
                    index, new EntityForm.Passenger(rider.type(), new EntityForm.State()));
        } else if (s.mobs) s.mobStates.remove(selected.key());
        else if (editingEntity()) itemState().spawn = new EntityForm.State();
        else if (s.blocks) s.blockStates.remove(selected.key());
        else s.itemStates.remove(selected.key());
        rebuildDetails(false);
    }

    // ---- Command building ----

    private void update() {
        result = ItemStack.EMPTY;
        if (selected == null) {
            command = "";
            problem =
                    s.blocks
                            ? UiText.component("Choose a block on the left.")
                            : s.mobs
                                    ? UiText.component("Choose an entity on the left.")
                                    : UiText.component("Choose an item on the left.");
        } else if (s.blocks) {
            Block block = BlockForm.block(selected.id());
            command = block == null ? "" : BlockForm.argument(block, blockState());
            problem = null;
        } else if (pick == Pick.ITEM) {
            result = ItemForm.apply(baseStack(), itemState(), registries());
            command = ItemCommandText.argument(result, registries());
            problem = null;
        } else if (s.mobs) {
            var nbt = EntityForm.nbt(info(), mobState(), registries());
            String id = ItemCommandText.shortId(selected.id());
            String position = position();
            command =
                    nbt.isEmpty()
                            ? position.equals("~ ~ ~")
                                    ? "summon " + id
                                    : "summon " + id + " " + position
                            : "summon " + id + " " + position + " " + nbt;
            problem =
                    s.atCrosshair && crosshairBlock() == null
                            ? UiText.component(
                                    "Aim at a block within 64 blocks, or spawn at your feet.")
                            : check(command, "summon");
        } else {
            result = ItemForm.apply(baseStack(), itemState(), registries());
            command =
                    SummonOptions.give(
                            TARGETS.get(s.target),
                            ItemCommandText.argument(result, registries()),
                            s.count);
            // Like /give, count stacks of the item as given, whose stack size may be changed.
            int max = result.getMaxStackSize() * 100;
            problem =
                    s.count > max
                            ? UiText.component("At most %s at once (100 stacks).", max)
                            : check(command, "give");
        }
        if (run != null) {
            run.active = problem == null;
            run.setTooltip(
                    Tooltip.create(
                            problem != null
                                    ? problem
                                    : pick != null
                                            ? UiText.component("Put this into the command.")
                                            : s.mobs
                                                    ? UiText.component(
                                                            "Summon now. Double-click or Shift-click a slot to summon at once.")
                                                    : UiText.component(
                                                            "Give now. Double-click or Shift-click a slot to give at once.")));
            editor.active = !command.isEmpty();
            copy.active = pick != null || !command.isEmpty();
        }
        if (bar != null) {
            bar.setValue(command.isEmpty() ? "" : command);
            bar.hint(problem == null ? Component.empty() : problem);
            if (grid != null
                    && bar.getHeight()
                            != Math.max(
                                    PocketStyle.CONTROL_HEIGHT + 4,
                                    bar.preferredHeight(bar.getWidth()))) layoutBar();
        }
    }

    private Component check(String text, String root) {
        var connection = minecraft.player.connection;
        if (connection.getCommands().getRoot().getChild(root) == null)
            return UiText.component(
                    "You cannot use /%s here. It needs cheats or operator permission.", root);
        var structure =
                CommandStructure.parse(
                        connection.getCommands(), text, connection.getSuggestionsProvider());
        if (structure.error() != null) return CommandSlot.describe(structure.error());
        if (!structure.executable()) return UiText.component("This command is not complete.");
        return null;
    }

    private HolderLookup.Provider registries() {
        return minecraft.player.connection.registryAccess();
    }

    /** Where a summoned entity appears: your feet, or the block face under the crosshair. */
    private String position() {
        if (!s.atCrosshair) return "~ ~ ~";
        BlockPos block = crosshairBlock();
        return block == null ? "~ ~ ~" : block.getX() + " " + block.getY() + " " + block.getZ();
    }

    private BlockPos crosshairBlock() {
        HitResult hit = minecraft.player.pick(64, 1, false);
        if (!(hit instanceof BlockHitResult block) || hit.getType() == HitResult.Type.MISS)
            return null;
        return block.getBlockPos().relative(block.getDirection());
    }

    private void run() {
        update();
        if (problem != null || command.isEmpty()) return;
        if (pick != null) {
            accept.accept(command);
            minecraft.gui.setScreen(parent);
            return;
        }
        minecraft.gui.hud.getChat().addRecentChat("/" + command);
        minecraft.player.connection.sendCommand(command);
        status =
                s.mobs
                        ? UiText.format("Summoned %s", selected.name().getString())
                        : UiText.format("Gave %s × %s", s.count, result.getHoverName().getString());
        statusTicks = 60;
    }

    private void copy() {
        if (command.isEmpty()) return;
        minecraft.keyboardHandler.setClipboard("/" + command);
        status = UiText.text("Copied to clipboard");
        statusTicks = 40;
    }

    private void openEditor() {
        if (!command.isEmpty()) CommandEditorScreen.open(minecraft, this, command);
    }

    // ---- Details ----

    private void rebuildDetails(boolean resetScroll) {
        if (details == null) return;
        double scroll = resetScroll ? 0 : details.scrollAmount();
        List<PocketList.Row> rows = new ArrayList<>();
        if (selected != null) {
            FormRows form =
                    new FormRows(
                            font,
                            this::update,
                            editingEntity() ? CLOSED_MOB_SECTIONS : CLOSED_ITEM_SECTIONS,
                            () -> rebuildDetails(false));
            int width = details.getRowWidth();
            if (s.blocks) {
                Block block = BlockForm.block(selected.id());
                if (block != null) {
                    List<PocketList.Row> body = new ArrayList<>();
                    BlockForm.rows(body, form, block, blockState(), filter, width);
                    rows.addAll(form.visible(body));
                }
            } else if (editingEntity()) {
                List<PocketList.Row> body = new ArrayList<>();
                EntityForm.rows(
                        body,
                        form,
                        this,
                        currentType(),
                        currentInfo(),
                        currentState(),
                        registries(),
                        width,
                        () -> rebuildDetails(false),
                        index -> {
                            s.riderPath.add(index);
                            rebuildLater(false);
                        });
                // Where to spawn belongs at the top of Basics, for the entity being summoned.
                if (s.mobs && s.riderPath.isEmpty())
                    body.add(
                            1,
                            form.segmented(
                                    "position",
                                    UiText.component("Spawn"),
                                    UiText.component(
                                            "At your feet, or on the block face you are looking at (up to 64 blocks)."),
                                    List.of(
                                            UiText.component("At my feet"),
                                            UiText.component("Crosshair")),
                                    () -> s.atCrosshair ? 1 : 0,
                                    value -> s.atCrosshair = value == 1));
                rows.addAll(form.visible(body));
            } else {
                List<PocketList.Row> body = new ArrayList<>();
                ItemForm.rows(
                        body,
                        form,
                        baseStack(),
                        itemState(),
                        registries(),
                        width,
                        () -> rebuildDetails(false),
                        this,
                        () -> {
                            s.eggEntity = true;
                            rebuildLater(false);
                        });
                // The stack size can change without rebuilding this row, so allow the most any
                // stack size allows and let the command's check report the actual limit.
                int stack = Item.ABSOLUTE_MAX_STACK_SIZE;
                if (pick == null)
                    body.add(
                            1,
                            form.stepper(
                                    "count",
                                    UiText.component("Count"),
                                    () -> PocketStyle.MUTED,
                                    UiText.component(
                                            "How many to give. More than a stack is split into several."),
                                    () -> s.count,
                                    value -> s.count = Math.max(1, value),
                                    1,
                                    stack * 100,
                                    Component.literal("1")));
                if (pick == null)
                    body.add(
                            2,
                            form.segmented(
                                    "target",
                                    UiText.component("Give to"),
                                    UiText.component(
                                            "You (@s), the nearest player (@p) or everyone (@a)."),
                                    List.of(
                                            UiText.component("Me"),
                                            UiText.component("Nearest"),
                                            UiText.component("All")),
                                    () -> s.target,
                                    value -> s.target = value));
                rows.addAll(form.visible(body));
            }
        }
        details.populate(rows);
        details.setScrollAmount(scroll);
        update();
    }

    // ---- Screen ----

    @Override
    public void tick() {
        if (minecraft.player == null) {
            onClose();
            return;
        }
        if (statusTicks > 0 && --statusTicks == 0) status = null;
        // The crosshair target and permissions can change while the menu is open.
        if (minecraft.player.tickCount % 10 == 0) update();
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        // Escape first leaves a rider's form, like the Back button.
        if (event.key() == GLFW.GLFW_KEY_ESCAPE && selected != null && nested()) {
            leaveRider();
            return true;
        }
        if (search != null
                && search.isFocused()
                && (event.key() == GLFW.GLFW_KEY_DOWN || event.isConfirmation())) {
            setFocused(grid);
            if (selected == null || !s.query.isBlank()) {
                if (!shownEntries.isEmpty()) {
                    select(shownEntries.getFirst());
                    setFocused(grid);
                    grid.reveal();
                }
            }
            return true;
        }
        if (grid != null && grid.isFocused() && event.key() == GLFW.GLFW_KEY_UP) {
            if (grid.keyPressed(event)) return true;
            setFocused(search);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (pick == null) AppTabs.extractBar(graphics, width);
        else PocketStyle.title(graphics, font, getTitle(), 0, 0, width);
        PocketStyle.panel(graphics, left, paneTop, gridWidth, paneBottom - paneTop);
        PocketStyle.panel(graphics, detailX, paneTop, detailWidth, paneBottom - paneTop);
        if (selected != null)
            graphics.fill(
                    detailX + 1,
                    formTopY - 1,
                    detailX + detailWidth - 1,
                    formTopY,
                    PocketStyle.LINE);
        // The header is sized when the layout is rebuilt for the entry; skip the frame before.
        if (selected != null && headerHeight > 0) header(graphics, mouseX, mouseY);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        var category = category();
        if (category != null
                && !iconTabs.isEmpty()
                && iconTabs.getLast().getY() == iconTabs.getFirst().getY()
                && categoryLabelX < left + gridWidth - 40) {
            String label =
                    UiText.format("%s (%s)", category.name().getString(), shownEntries.size());
            int room = left + gridWidth - 4 - categoryLabelX;
            if (room > 40)
                graphics.text(
                        font,
                        PocketStyle.fit(font, label, room),
                        categoryLabelX,
                        iconTabs.getFirst().getY() + (ICON - 8) / 2,
                        PocketStyle.MUTED,
                        false);
        }
        if (grid.getHeight() > 0 && shownEntries.isEmpty())
            drawLines(
                    graphics,
                    s.query.isBlank()
                            ? UiText.text("Nothing here.")
                            : categoryKey().equals("all")
                                    ? UiText.text("Nothing matches your search.")
                                    : UiText.text(
                                            "No matches in this tab. The first tab searches everything."),
                    left + 6,
                    gridTop + 8,
                    gridWidth - 12);
        if (selected == null)
            drawLines(
                    graphics,
                    s.blocks
                            ? UiText.text(
                                    "Pick a block to choose its properties. Double-click to use it right away.")
                            : pick != null
                                    ? UiText.text(
                                            "Pick an item to see everything you can set on it. Double-click to use it right away.")
                                    : s.mobs
                                            ? UiText.text(
                                                    "Pick an entity to see everything you can set on it. Double-click to summon it right away.")
                                            : UiText.text(
                                                    "Pick an item to see everything you can set on it. Double-click to give it right away."),
                    detailX + 8,
                    paneTop + 8,
                    detailWidth - 16);
        if (status != null) {
            // Under the buttons, beside the command it refers to.
            int width = left + contentWidth - copy.getX();
            String text = PocketStyle.fit(font, status, width);
            graphics.text(
                    font,
                    text,
                    left + contentWidth - font.width(text),
                    run.getBottom() + 1,
                    PocketStyle.GREEN,
                    false);
        }
    }

    /** The chosen entry: a large icon or live model, its name and ID. */
    private void header(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int x = detailX + 4, y = paneTop + 4;
        int box = Math.max(24, headerHeight - 8);
        boolean model = false;
        boolean entity = editingEntity();
        var living = entity ? currentInfo().living() : null;
        int boxWidth = living == null ? 32 : 44;
        graphics.fill(x, y, x + boxWidth, y + box, PocketStyle.WELL);
        graphics.outline(x, y, boxWidth, box, PocketStyle.LINE);
        if (living != null && !BROKEN_PREVIEWS.contains(currentType())) {
            if (living instanceof Mob mob
                    && currentInfo().support().baby() != SummonOptions.Baby.NONE)
                mob.setBaby(currentState().baby);
            // Show chosen equipment on the model.
            for (var slot : EquipmentSlot.values()) {
                ItemStack wanted = currentState().equipment.getOrDefault(slot, ItemStack.EMPTY);
                try {
                    if (!ItemStack.matches(living.getItemBySlot(slot), wanted))
                        living.setItemSlot(slot, wanted.copy());
                } catch (RuntimeException ignored) {
                    // Some entities reject slots they do not have.
                }
            }
            float size =
                    Math.min(
                            (box - 12) / Math.max(0.3F, living.getBbHeight()),
                            (boxWidth - 8) / Math.max(0.3F, living.getBbWidth()));
            boolean over = mouseX >= x && mouseX < x + boxWidth && mouseY >= y && mouseY < y + box;
            try {
                InventoryScreen.extractEntityInInventoryFollowsMouse(
                        graphics,
                        x + 1,
                        y + 1,
                        x + boxWidth - 1,
                        y + box - 1,
                        (int) Math.clamp(size, 3, 30),
                        0.0625F,
                        over ? mouseX : x - 6,
                        over ? mouseY : y + box / 2F - 10,
                        living);
                model = true;
            } catch (RuntimeException exception) {
                BROKEN_PREVIEWS.add(currentType());
            }
        }
        if (!model) {
            graphics.pose().pushMatrix();
            graphics.pose().translate(x, y);
            graphics.pose().scale(2, 2);
            graphics.item(
                    entity ? currentIcon() : result.isEmpty() ? selected.icon() : result, 0, 0);
            graphics.pose().popMatrix();
            if (!entity
                    && !s.blocks
                    && mouseX >= x
                    && mouseX < x + 32
                    && mouseY >= y
                    && mouseY < y + 32)
                graphics.setTooltipForNextFrame(font, result, mouseX, mouseY);
        }
        int textX = x + boxWidth + 8;
        int width = (back.visible ? back.getX() : reset.getX()) - 6 - textX;
        Component name =
                entity
                        ? currentType().getDescription()
                        : result.isEmpty() ? selected.name() : result.getStyledHoverName();
        graphics.text(
                font,
                PocketStyle.fit(font, name.getString(), width),
                textX,
                y + 5,
                entity || s.blocks ? PocketStyle.TEXT : 0xFF000000 | nameColor(name),
                false);
        String id =
                entity
                        ? BuiltInRegistries.ENTITY_TYPE.getKey(currentType()).toString()
                        : selected.id();
        graphics.text(
                font,
                PocketStyle.fit(font, id, detailX + detailWidth - 8 - textX),
                textX,
                y + 17,
                PocketStyle.MUTED,
                false);
        if (entity && nested())
            graphics.text(
                    font,
                    PocketStyle.fit(
                            font,
                            s.riderPath.isEmpty()
                                    ? UiText.format("Spawned by %s", selected.name().getString())
                                    : UiText.format("Riding %s", riddenName()),
                            detailX + detailWidth - 8 - textX),
                    textX,
                    y + 29,
                    PocketStyle.AMBER,
                    false);
    }

    /** The name of the entity the open rider sits on. */
    private String riddenName() {
        EntityType<?> type = rootType();
        EntityForm.State state = rootState();
        for (int i = 0; i < s.riderPath.size() - 1; i++) {
            var rider = state.passengers.get(s.riderPath.get(i));
            type = rider.type();
            state = rider.state();
        }
        return type.getDescription().getString();
    }

    private ItemStack currentIcon() {
        EntityType<?> type = currentType();
        return GiveSummonCatalog.mobs(minecraft).getFirst().entries().stream()
                .filter(entry -> entry.type() == type)
                .map(GiveSummonCatalog.Entry::icon)
                .findFirst()
                .orElse(selected.icon());
    }

    private static int nameColor(Component name) {
        var color = name.getStyle().getColor();
        return color == null ? 0xFFFFFF : color.getValue();
    }

    private void drawLines(GuiGraphicsExtractor graphics, String text, int x, int y, int width) {
        var lines = font.split(Component.literal(text), Math.max(20, width));
        for (int i = 0; i < lines.size(); i++)
            graphics.text(font, lines.get(i), x, y + i * 11, PocketStyle.MUTED, false);
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** A creative-tab style category button: an item icon with the name as its tooltip. */
    private final class IconTab extends PocketButton {
        private final GiveSummonCatalog.Category category;

        IconTab(GiveSummonCatalog.Category category, int x, int y) {
            super(
                    x,
                    y,
                    ICON,
                    ICON,
                    category.name(),
                    button -> {
                        setCategoryKey(category.key());
                        refreshGrid(true);
                    },
                    DEFAULT_NARRATION);
            this.category = category;
            setTooltip(
                    Tooltip.create(
                            UiText.component(
                                    "%s (%s)",
                                    category.name().getString(), category.entries().size())));
        }

        @Override
        protected void extractContents(
                GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            boolean chosen = category.key().equals(categoryKey());
            int x = getX(), y = getY();
            boolean hover = isHovered();
            graphics.fill(
                    x,
                    y,
                    x + ICON,
                    y + ICON,
                    chosen
                            ? PocketStyle.SIGNAL_TINT
                            : hover ? PocketStyle.RAISED_HOVER : PocketStyle.RAISED);
            graphics.outline(
                    x,
                    y,
                    ICON,
                    ICON,
                    chosen ? ACCENT : hover ? PocketStyle.LINE_STRONG : PocketStyle.LINE);
            if (keyboardFocused()) graphics.outline(x - 1, y - 1, ICON + 2, ICON + 2, ACCENT);
            graphics.item(category.icon(), x + 2, y + 2);
        }
    }
}
