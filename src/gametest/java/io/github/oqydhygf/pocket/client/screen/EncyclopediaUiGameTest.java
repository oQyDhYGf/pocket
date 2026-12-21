package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.checkLayout;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.fullscreenShots;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.encyclopedia.BlockMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.CollisionGeometry;
import io.github.oqydhygf.pocket.client.encyclopedia.EntityEncyclopedia;
import io.github.oqydhygf.pocket.client.encyclopedia.EntityMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.PropertyFilter;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.config.PocketSettings;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.components.Button;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.lwjgl.glfw.GLFW;

/** The shared encyclopedia table: filters, columns, details and their memory, on both screens. */
@SuppressWarnings("UnstableApiUsage")
public final class EncyclopediaUiGameTest {
    private EncyclopediaUiGameTest() {}

    private static BlockEncyclopediaScreen blocks(net.minecraft.client.Minecraft client) {
        return (BlockEncyclopediaScreen) client.gui.screen();
    }

    private static void waitIndexed(ClientGameTestContext context) {
        context.waitFor(client -> blocks(client).indexingComplete(), 1200);
    }

    private static void hoverShot(ClientGameTestContext context, String label, String shot) {
        context.waitTick();
        var point =
                context.computeOnClient(
                        client -> {
                            var controls = GameTestSupport.controls(client.gui.screen());
                            for (var child : client.gui.screen().children())
                                if (child instanceof Button button) controls.add(button);
                            var button =
                                    controls.stream()
                                            .filter(
                                                    widget ->
                                                            widget.visible
                                                                    && widget.getMessage()
                                                                            .getString()
                                                                            .equals(label))
                                            .findFirst()
                                            .orElseThrow(
                                                    () ->
                                                            new AssertionError(
                                                                    "Missing hover target: "
                                                                            + label));
                            var window = client.getWindow();
                            return new double[] {
                                (button.getX() + button.getWidth() * 0.5)
                                        * window.getScreenWidth()
                                        / window.getGuiScaledWidth(),
                                (button.getY() + button.getHeight() * 0.5)
                                        * window.getScreenHeight()
                                        / window.getGuiScaledHeight()
                            };
                        });
        context.getInput().setCursorPos(point[0], point[1]);
        context.waitTick();
        context.takeScreenshot(shot);
        context.getInput().setCursorPos(0, 0);
    }

    public static void blocks(ClientGameTestContext context) {
        context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
        context.clickScreenButton("Blocks");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        waitIndexed(context);
        var defaults =
                java.util.List.of(
                        BlockMetric.HARDNESS, BlockMetric.BLAST_RESISTANCE, BlockMetric.LIGHT);
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    check(
                            EncyclopediaStyle.tooltipText("", " ", "In blocks.", "", "Sort")
                                    .equals("In blocks.\nSort"),
                            "Missing descriptions leave no empty tooltip lines");
                    var unit = PocketClient.settings().blockLengthUnit;
                    String before = unit.get();
                    try {
                        unit.edit(PocketSettings.UNIT_BLOCKS);
                        var gaps =
                                new CollisionGeometry.FaceGaps(
                                        java.util.List.of(0.0, 4.0, 12.0), 0);
                        check(
                                EncyclopediaScreen.display(BlockMetric.TOP_GAP, gaps.value())
                                        .equals("0, 0.25, 0.75"),
                                "Changing units preserves individual surfaces");
                    } finally {
                        unit.edit(before);
                    }
                    check(!screen.detailsOpen(), "The table starts without details");
                    check(
                            screen.visibleColumns().equals(defaults),
                            "A new table starts with a few useful columns: "
                                    + screen.visibleColumns());
                    checkLayout(screen);
                });
        fullscreenShots(context, "encyclopedia-table");

        // Sorting orders the rows and never moves a column.
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    screen.setSort(BlockMetric.LIGHT, true);
                    check(
                            screen.visibleColumns().equals(defaults),
                            "Sorting must leave the column order alone");
                });

        // "Properties" opens the unified multi-column picker: checkbox toggles the column without
        // closing; clicking a property label jumps straight to its filter editor.
        // Description search: "piston" finds Movable, whose label does not say it.
        context.clickScreenButton("Properties");
        context.waitForScreen(PropertyPickerScreen.class);
        context.runOnClient(
                client -> {
                    check(
                            PropertyPickerScreen.matches(BlockMetric.MOVABLE, "piston")
                                    && PropertyPickerScreen.matches(BlockMetric.FLUSHED, "water")
                                    && !PropertyPickerScreen.matches(BlockMetric.LIGHT, "piston"),
                            "The property search must read descriptions");
                    check(
                            GameTestSupport.controls(client.gui.screen()).stream()
                                    .noneMatch(
                                            widget ->
                                                    widget.getMessage()
                                                            .getString()
                                                            .equals("Most used")),
                            "The picker must use balanced categories instead of Most used");
                    checkLayout(client.gui.screen());
                });
        context.takeScreenshot("encyclopedia-picker");
        hoverShot(context, BlockMetric.HARDNESS.label(), "encyclopedia-picker-tooltip");
        fullscreenShots(context, "encyclopedia-picker");
        context.clickScreenButton("Mining");
        context.runOnClient(
                client -> {
                    var controls = GameTestSupport.controls(client.gui.screen());
                    check(
                            controls.stream()
                                            .anyMatch(
                                                    widget ->
                                                            widget.getMessage()
                                                                    .getString()
                                                                    .equals(
                                                                            BlockMetric.HARDNESS
                                                                                    .label()))
                                    && controls.stream()
                                            .noneMatch(
                                                    widget ->
                                                            widget.getMessage()
                                                                    .getString()
                                                                    .equals(
                                                                            BlockMetric.LIGHT
                                                                                    .label())),
                            "Selecting the Mining chip must show only Mining properties");
                });
        context.clickScreenButton("All");
        context.runOnClient(
                client -> GameTestSupport.search(client.gui.screen()).setValue("piston"));
        context.clickScreenButton("Mining");
        context.runOnClient(
                client ->
                        check(
                                GameTestSupport.controls(client.gui.screen()).stream()
                                        .noneMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                .getString()
                                                                .equals(
                                                                        BlockMetric.MOVABLE
                                                                                .label())),
                                "Category chips still narrow an active search"));
        context.clickScreenButton("All");
        String toggleMovable = "Show " + BlockMetric.MOVABLE.label() + " column";
        GameTestSupport.clickButton(context, toggleMovable);
        context.runOnClient(
                client -> {
                    check(
                            client.gui.screen() instanceof PropertyPickerScreen<?>,
                            "Toggling a column checkbox keeps the picker open");
                    var screen = (BlockEncyclopediaScreen) OverlayScreen.root(client.gui.screen());
                    check(screen.isColumn(BlockMetric.MOVABLE), "Checking adds the column at once");
                });
        GameTestSupport.clickButton(context, toggleMovable);
        context.runOnClient(
                client ->
                        check(
                                !((BlockEncyclopediaScreen) OverlayScreen.root(client.gui.screen()))
                                        .chosen.containsKey(BlockMetric.MOVABLE),
                                "Unchecking takes it out again"));
        GameTestSupport.clickButton(context, toggleMovable);
        context.takeScreenshot("encyclopedia-picker-search");
        context.clickScreenButton("Done");
        context.waitForScreen(BlockEncyclopediaScreen.class);

        // Clicking a property label in "Properties" opens its filter editor directly.
        context.clickScreenButton("Properties");
        context.waitForScreen(PropertyPickerScreen.class);
        context.runOnClient(
                client -> GameTestSupport.search(client.gui.screen()).setValue("flammable"));
        GameTestSupport.clickButton(context, BlockMetric.FLAMMABLE.label());
        context.waitForScreen(PropertyEditorScreen.class);
        context.clickScreenButton("Yes");
        context.runOnClient(
                client -> {
                    var screen = (BlockEncyclopediaScreen) OverlayScreen.root(client.gui.screen());
                    check(
                            screen.filter(BlockMetric.FLAMMABLE).flag() == Boolean.TRUE
                                    && !screen.isColumn(BlockMetric.FLAMMABLE),
                            "A new flag filter stays chip-only until shown as a column");
                });
        context.clickScreenButton("Remove");
        context.waitForScreen(BlockEncyclopediaScreen.class);

        // A plain column has no chip: the always-visible filter icon opens its editor, and both
        // header buttons are keyboard-focusable.
        double[] menu =
                context.computeOnClient(
                        client -> {
                            check(
                                    client.gui.screen().children().stream()
                                            .noneMatch(
                                                    widget ->
                                                            widget instanceof PropertyChip chip
                                                                    && chip.property()
                                                                            == BlockMetric.MOVABLE),
                                    "A plain column repeats as no chip");
                            // First, so it shows however narrow the table is.
                            blocks(client).moveProperty(BlockMetric.MOVABLE, -3);
                            check(
                                    client.gui.screen().children().stream()
                                            .anyMatch(
                                                    widget ->
                                                            widget instanceof Button button
                                                                    && button.visible
                                                                    && button.getMessage()
                                                                            .getString()
                                                                            .equals(
                                                                                    "Filter "
                                                                                            + BlockMetric
                                                                                                    .MOVABLE
                                                                                                    .label())),
                                    "Every visible column has a focusable filter icon button");
                            var point = blocks(client).headerMenu(BlockMetric.MOVABLE);
                            var window = client.getWindow();
                            return new double[] {
                                point[0] * window.getScreenWidth() / window.getGuiScaledWidth(),
                                point[1] * window.getScreenHeight() / window.getGuiScaledHeight()
                            };
                        });
        context.getInput().setCursorPos(menu[0], menu[1]);
        context.waitTick();
        context.takeScreenshot("encyclopedia-header-menu");
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.getInput().setCursorPos(0, 0);
        context.waitForScreen(PropertyEditorScreen.class);
        context.clickScreenButton("Yes");
        context.runOnClient(
                client -> {
                    checkLayout(client.gui.screen());
                    check(
                            client.gui.screen().children().stream()
                                    .noneMatch(
                                            widget ->
                                                    widget instanceof Button button
                                                            && (button.getMessage()
                                                                            .getString()
                                                                            .equals("No first")
                                                                    || button.getMessage()
                                                                            .getString()
                                                                            .equals("Yes first"))),
                            "Sort controls live on the column headers, not inside the editor");
                    var screen = (BlockEncyclopediaScreen) OverlayScreen.root(client.gui.screen());
                    check(
                            screen.filter(BlockMetric.MOVABLE).flag() == Boolean.TRUE
                                    && screen.isColumn(BlockMetric.MOVABLE),
                            "The filter applies at once");
                });
        context.takeScreenshot("encyclopedia-property-editor");
        // A yes/no filter makes a column of identical values; hide it but keep the filter.
        context.clickScreenButton("Show");
        context.runOnClient(
                client -> {
                    var screen = (BlockEncyclopediaScreen) OverlayScreen.root(client.gui.screen());
                    check(
                            !screen.isColumn(BlockMetric.MOVABLE)
                                    && screen.filter(BlockMetric.MOVABLE).active(),
                            "Hiding the column keeps the filter");
                });
        context.clickScreenButton("Done");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        waitIndexed(context);
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    screen.setFilter(BlockMetric.HARDNESS, new PropertyFilter(null, 30.0, null));
                    // A property chosen earlier keeps its place when it starts filtering.
                    check(
                            screen.visibleColumns().equals(defaults),
                            "Filtering keeps the column order");
                    check(
                            screen.shownRows().stream()
                                    .allMatch(
                                            row ->
                                                    row.report().value(BlockMetric.HARDNESS).max()
                                                                    >= 30
                                                            && row.report()
                                                                    .value(BlockMetric.MOVABLE)
                                                                    .yes()),
                            "Every row must pass the filters");
                    screen.moveProperty(BlockMetric.LIGHT, -2);
                    screen.moveProperty(BlockMetric.LIGHT, -1);
                    check(
                            screen.visibleColumns().getFirst() == BlockMetric.LIGHT,
                            "Chips, and so columns, can be moved");
                    screen.replaceProperty(BlockMetric.BLAST_RESISTANCE, BlockMetric.FRICTION);
                    check(
                            screen.visibleColumns().get(2) == BlockMetric.FRICTION,
                            "A replacement takes the old column's place: "
                                    + screen.visibleColumns());
                    checkLayout(screen);
                });
        fullscreenShots(context, "encyclopedia-filter-columns");
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    screen.editProperty(BlockMetric.HARDNESS);
                });
        context.waitForScreen(PropertyEditorScreen.class);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("encyclopedia-number-editor");
        context.clickScreenButton("Done");
        // Long option lists, such as the 62 map colors, scroll inside the editor.
        context.runOnClient(client -> blocks(client).editProperty(BlockMetric.MAP_COLOR));
        context.waitForScreen(PropertyEditorScreen.class);
        context.runOnClient(
                client -> {
                    checkLayout(client.gui.screen());
                    check(
                            client.gui.screen().children().stream()
                                    .anyMatch(
                                            widget ->
                                                    widget instanceof Button button
                                                            && button.getMessage()
                                                                    .getString()
                                                                    .equals("Hide these instead")),
                            "Long choice lists use the same 'Hide these instead' label");
                });
        context.takeScreenshot("encyclopedia-choice-editor");
        hoverShot(context, "Grass", "encyclopedia-choice-hover");
        fullscreenShots(context, "encyclopedia-choice-editor");
        context.clickScreenButton("Remove");

        // Tool needed for drops: check compact choice editor without description prose or Sort.
        context.runOnClient(client -> blocks(client).editProperty(BlockMetric.TIER));
        context.waitForScreen(PropertyEditorScreen.class);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        fullscreenShots(context, "encyclopedia-tier-editor");
        context.clickScreenButton("Remove");

        // More columns than fit: the rest scroll sideways.
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    for (BlockMetric metric :
                            new BlockMetric[] {
                                BlockMetric.OPACITY,
                                BlockMetric.WIDTH,
                                BlockMetric.HEIGHT,
                                BlockMetric.DEPTH,
                                BlockMetric.TOP_GAP,
                                BlockMetric.SIDE_GAP
                            }) screen.showColumn(metric, true);
                    int shown = screen.visibleColumns().size();
                    int fits = screen.fittingColumns();
                    check(shown == 9 && fits < shown, "Nine columns must overflow: " + fits);
                    screen.removeProperty(BlockMetric.HARDNESS);
                    check(
                            !screen.chosen.containsKey(BlockMetric.HARDNESS)
                                    && !screen.filter(BlockMetric.HARDNESS).active(),
                            "Removing a property drops its column and filter");
                });
        waitIndexed(context);
        fullscreenShots(context, "encyclopedia-overflow");

        lamp(context);
        details(context);
        families(context);
        compact(context);
    }

    /** A default-state search for a lit lamp finds nothing and offers Any state. */
    private static void lamp(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    screen.filters().clear();
                    screen.chosen.clear();
                    screen.anyState = false;
                    screen.setSort(null, false);
                    GameTestSupport.search(screen).setValue("redstone_lamp");
                    screen.setFilter(BlockMetric.LIGHT, new PropertyFilter(null, 15.0, null));
                });
        waitIndexed(context);
        context.runOnClient(client -> blocks(client).editProperty(BlockMetric.LIGHT));
        context.waitForScreen(PropertyEditorScreen.class);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("lamp-filter");
        context.clickScreenButton("Done");
        waitIndexed(context);
        context.waitFor(
                client ->
                        GameTestSupport.controls(client.gui.screen()).stream()
                                .anyMatch(
                                        widget ->
                                                widget instanceof Button button
                                                        && button.getMessage()
                                                                .getString()
                                                                .equals(
                                                                        "Match any state: 1 block")),
                600);
        fullscreenShots(context, "encyclopedia-lamp-empty");
        GameTestSupport.clickButton(context, "Match any state: 1 block");
        waitIndexed(context);
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    check(
                            screen.anyState && screen.matchingCount() == 1,
                            "Any state finds the lamp");
                    var lamp = screen.shownRows().getFirst();
                    check(
                            lamp.report().state().getValue(BlockStateProperties.LIT),
                            "The match is the lit state");
                    screen.openRow(lamp);
                });
        fullscreenShots(context, "lamp-lit");
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    var lamp = screen.selectedBlock();
                    // Turning it off leaves the filters, which every section must say.
                    screen.selectState(
                            lamp.report().state().setValue(BlockStateProperties.LIT, false));
                    check(screen.warning(screen.selectedBlock()) != null, "Unlit lamp is outside");
                });
        fullscreenShots(context, "encyclopedia-outside-filters");
        context.clickScreenButton("Back to match");
        context.runOnClient(
                client ->
                        check(
                                blocks(client)
                                        .selectedBlock()
                                        .report()
                                        .state()
                                        .getValue(BlockStateProperties.LIT),
                                "Back to match restores the matching state"));
        context.runOnClient(
                client ->
                        blocks(client)
                                .setFilter(BlockMetric.LIGHT, new PropertyFilter(null, null, 0.0)));
        waitIndexed(context);
        context.clickScreenButton("Back to match");
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    check(
                            !screen.selectedBlock()
                                            .report()
                                            .state()
                                            .getValue(BlockStateProperties.LIT)
                                    && screen.warning(screen.selectedBlock()) == null,
                            "Back to match follows the new filter while details stay open");
                });
    }

    /** The section the reader is in stays when another entry opens; long state lists use menus. */
    private static void details(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    screen.filters().clear();
                    screen.anyState = false;
                    GameTestSupport.search(screen).setValue("sign");
                });
        waitIndexed(context);
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    var sign =
                            screen.shownRows().stream()
                                    .filter(row -> row.entry().block() == Blocks.OAK_SIGN)
                                    .findFirst()
                                    .orElseThrow();
                    screen.openRow(sign);
                    check(screen.section().equals("Shape"), "Details open on Shape");
                    check(
                            GameTestSupport.controls(screen).stream()
                                    .anyMatch(
                                            widget ->
                                                    widget.getMessage()
                                                                    .getString()
                                                                    .startsWith("rotation: ")
                                                            && widget instanceof Button button
                                                            && !button.getMessage()
                                                                    .getString()
                                                                    .contains("Next")),
                            "Sixteen rotations pick from a menu: "
                                    + GameTestSupport.controls(screen).stream()
                                            .map(widget -> widget.getMessage().getString())
                                            .filter(text -> text.contains(":"))
                                            .toList()
                                    + " "
                                    + screen.selectedBlock().report().state());
                });
        fullscreenShots(context, "encyclopedia-details");
        context.clickScreenButton("Copy ID");
        context.runOnClient(
                client ->
                        check(
                                client.keyboardHandler.getClipboard().equals("minecraft:oak_sign"),
                                "Copy ID puts the registry ID on the clipboard"));
        GameTestSupport.jumpToSection(context, "Redstone");
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    var other =
                            screen.shownRows().stream()
                                    .filter(row -> row.entry().block() != Blocks.OAK_SIGN)
                                    .findFirst()
                                    .orElseThrow();
                    screen.openRow(other);
                    check(
                            screen.section().equals("Redstone"),
                            "The section must stay when another entry opens: " + screen.section());
                    check(screen.details.scrollAmount() > 0, "And the list scrolls to it");
                });
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.runOnClient(
                client -> {
                    check(
                            client.gui.screen() instanceof BlockEncyclopediaScreen screen
                                    && !screen.detailsOpen(),
                            "Escape first closes the details");
                });
    }

    private static void families(ClientGameTestContext context) {
        context.runOnClient(client -> GameTestSupport.search(client.gui.screen()).setValue("wool"));
        waitIndexed(context);
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    check(screen.matchingCount() == 16, "Every wool color matches");
                    long rows =
                            GameTestSupport.controls(screen).stream()
                                    .filter(Button.class::isInstance)
                                    .filter(
                                            widget ->
                                                    widget.getMessage()
                                                            .getString()
                                                            .startsWith("Wool ("))
                                    .count();
                    check(rows == 1, "Wool colors fold into one family row");
                });
        GameTestSupport.clickButton(context, "Wool (16)");
        context.runOnClient(
                client ->
                        check(
                                GameTestSupport.controls(client.gui.screen()).stream()
                                        .anyMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                .getString()
                                                                .equals("Red Wool")),
                                "Opening a family lists its members"));
        context.runOnClient(
                client ->
                        check(
                                blocks(client).compactLayout()
                                        ? !blocks(client).detailsOpen()
                                        : blocks(client).detailsOpen()
                                                && blocks(client)
                                                        .selectedBlock()
                                                        .entry()
                                                        .block()
                                                        .asItem()
                                                        .getDescriptionId()
                                                        .endsWith("black_wool"),
                                "Opening a family shows its first member beside the table, and"
                                        + " only the members when compact"));
        GameTestSupport.clickButton(context, "Red Wool");
        context.runOnClient(
                client ->
                        check(
                                blocks(client).detailsOpen()
                                        && blocks(client)
                                                .selectedBlock()
                                                .entry()
                                                .block()
                                                .asItem()
                                                .getDescriptionId()
                                                .endsWith("red_wool"),
                                "Clicking a member opens it"));
        context.runOnClient(
                client ->
                        check(
                                blocks(client).section().equals("Redstone")
                                        && blocks(client).details.scrollAmount() > 0,
                                "Reopening the details lands on the remembered section"));
        fullscreenShots(context, "encyclopedia-family");
        context.runOnClient(
                client -> GameTestSupport.search(client.gui.screen()).setValue("anvil"));
        waitIndexed(context);
        GameTestSupport.clickButton(context, "Anvil (3)");
        context.runOnClient(
                client ->
                        check(
                                blocks(client).compactLayout()
                                        || blocks(client)
                                                .selectedBlock()
                                                .entry()
                                                .block()
                                                .getDescriptionId()
                                                .equals("block.minecraft.anvil"),
                                "A family opens the member named like it"));
    }

    /** At the narrowest GUI the details replace the table, and Escape returns to it. */
    private static void compact(ClientGameTestContext context) {
        context.getInput().resizeWindow(640, 480);
        context.waitTick();
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    if (!screen.detailsOpen()) screen.openRow(screen.shownRows().getFirst());
                });
        context.waitTick();
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    checkLayout(screen);
                    check(!screen.table.visible, "Details replace the table when narrow");
                });
        context.takeScreenshot("encyclopedia-compact-details");
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    check(screen.table.visible && !screen.detailsOpen(), "Escape shows the table");
                    checkLayout(screen);
                });
        context.takeScreenshot("encyclopedia-compact-table");
        context.getInput().resizeWindow(1280, 720);
        context.runOnClient(client -> client.gui.setScreen(null));
    }

    /** Entity filters work like block ones, including choices such as the kind of entity. */
    public static void entities(ClientGameTestContext context) {
        context.setScreen(() -> new EntityEncyclopediaScreen(PocketClient.settingsHub()));
        hoverShot(context, EntityMetric.WIDTH.label(), "encyclopedia-width-tooltip");
        context.runOnClient(
                client -> {
                    var screen = (EntityEncyclopediaScreen) client.gui.screen();
                    screen.setFilter(
                            EntityMetric.KIND,
                            PropertyFilter.choices(
                                    Set.of(EntityEncyclopedia.Kind.HOSTILE.ordinal())));
                    screen.setFilter(
                            EntityMetric.FIRE_IMMUNE, new PropertyFilter(true, null, null));
                    screen.setFilter(EntityMetric.HEIGHT, new PropertyFilter(null, null, 1.0));
                    check(
                            screen.shownRows().stream()
                                    .allMatch(
                                            entry ->
                                                    entry.kind() == EntityEncyclopedia.Kind.HOSTILE
                                                            && entry.type().fireImmune()
                                                            && entry.height() <= 1),
                            "Every row passes every entity filter");
                    check(
                            screen.shownRows().stream()
                                    .anyMatch(entry -> entry.id().equals("minecraft:magma_cube")),
                            "Magma cubes are short, hostile and fire immune");
                    check(
                            screen.visibleColumns().contains(EntityMetric.HEIGHT),
                            "The height range adds its column");
                    screen.openRow(screen.shownRows().getFirst());
                    checkLayout(screen);
                });
        fullscreenShots(context, "entity-encyclopedia-filters");
        context.runOnClient(client -> client.gui.setScreen(null));
    }
}
