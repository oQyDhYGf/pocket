package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.checkLayout;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.fullscreenShots;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.encyclopedia.BlockMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.EntityEncyclopedia;
import io.github.oqydhygf.pocket.client.encyclopedia.EntityMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.PropertyFilter;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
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

    public static void blocks(ClientGameTestContext context) {
        context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
        context.clickScreenButton("Blocks");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        waitIndexed(context);
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    check(!screen.detailsOpen(), "The table starts without details");
                    check(
                            screen.visibleColumns().isEmpty(),
                            "No column shows before a filter, sort or pick asks for one");
                    checkLayout(screen);
                });
        fullscreenShots(context, "encyclopedia-table");

        // Description search: "piston" finds Movable, whose label does not say it.
        context.clickScreenButton("+ Filter");
        context.waitForScreen(PropertyPickerScreen.class);
        context.runOnClient(
                client -> {
                    check(
                            PropertyPickerScreen.matches(BlockMetric.MOVABLE, "piston")
                                    && PropertyPickerScreen.matches(BlockMetric.FLUSHED, "water")
                                    && !PropertyPickerScreen.matches(BlockMetric.LIGHT, "piston"),
                            "The property search must read descriptions");
                    GameTestSupport.search(client.gui.screen()).setValue("piston");
                });
        GameTestSupport.clickButton(context, BlockMetric.MOVABLE.label());
        context.waitForScreen(PropertyFilterScreen.class);
        context.clickScreenButton("Yes");
        context.runOnClient(
                client -> {
                    var screen = (PropertyFilterScreen<?>) client.gui.screen();
                    checkLayout(screen);
                });
        context.takeScreenshot("encyclopedia-filter-editor");
        context.clickScreenButton("Done");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        waitIndexed(context);
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    check(
                            screen.filter(BlockMetric.MOVABLE).flag() == Boolean.TRUE,
                            "The editor must apply its choice");
                    check(
                            screen.visibleColumns().isEmpty(),
                            "A yes/no filter pins one value, so it adds no column");
                    screen.setFilter(BlockMetric.MOVABLE, PropertyFilter.any());
                    // Ranges tell rows apart, so each one adds a column in front.
                    screen.setFilter(BlockMetric.HARDNESS, new PropertyFilter(null, 30.0, null));
                    screen.setFilter(BlockMetric.LIGHT, new PropertyFilter(null, 0.0, 10.0));
                });
        waitIndexed(context);
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    check(
                            screen.visibleColumns()
                                    .equals(
                                            java.util.List.of(
                                                    BlockMetric.LIGHT, BlockMetric.HARDNESS)),
                            "Newer filter columns come first: " + screen.visibleColumns());
                    check(
                            screen.shownRows().stream()
                                    .allMatch(
                                            row ->
                                                    row.report().value(BlockMetric.HARDNESS).max()
                                                            >= 30),
                            "Every row must pass the filter");
                    screen.setSort(BlockMetric.HARDNESS, true);
                    check(
                            screen.visibleColumns().getFirst() == BlockMetric.HARDNESS,
                            "The sort column moves to the front");
                    checkLayout(screen);
                });
        fullscreenShots(context, "encyclopedia-filter-columns");

        // More range filters than fit: the rest scroll, and every column can be hidden.
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    for (BlockMetric metric :
                            new BlockMetric[] {
                                BlockMetric.BLAST_RESISTANCE,
                                BlockMetric.OPACITY,
                                BlockMetric.WIDTH,
                                BlockMetric.HEIGHT,
                                BlockMetric.DEPTH,
                                BlockMetric.TOP_GAP,
                                BlockMetric.SIDE_GAP
                            }) screen.setFilter(metric, new PropertyFilter(null, 0.0, null));
                });
        waitIndexed(context);
        context.runOnClient(
                client -> {
                    var screen = blocks(client);
                    int shown = screen.visibleColumns().size();
                    int fits = screen.fittingColumns();
                    check(shown == 9 && fits < shown, "Nine columns must overflow: " + fits);
                    screen.showColumn(BlockMetric.HARDNESS, false);
                    check(
                            !screen.visibleColumns().contains(BlockMetric.HARDNESS)
                                    && screen.filter(BlockMetric.HARDNESS).active(),
                            "Hiding a column keeps its filter");
                    check(
                            screen.wantsColumn(BlockMetric.HARDNESS),
                            "Even the sort column can be hidden");
                    screen.showColumn(BlockMetric.HARDNESS, true);
                    int index = screen.visibleColumns().indexOf(BlockMetric.HARDNESS);
                    screen.moveColumn(BlockMetric.HARDNESS, 1);
                    check(
                            screen.visibleColumns().indexOf(BlockMetric.HARDNESS) == index + 1,
                            "Columns can be moved");
                });
        String columns =
                context.computeOnClient(
                        client ->
                                io.github.oqydhygf.pocket.text.UiText.format(
                                        "Columns %s/%s",
                                        blocks(client).fittingColumns(),
                                        blocks(client).visibleColumns().size()));
        context.clickScreenButton(columns);
        context.waitForScreen(EncyclopediaColumnsScreen.class);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("encyclopedia-columns-panel");
        context.clickScreenButton("Done");
        context.waitForScreen(BlockEncyclopediaScreen.class);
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
                    screen.anyState = false;
                    screen.setSort(null, false);
                    GameTestSupport.search(screen).setValue("redstone_lamp");
                    screen.setFilter(BlockMetric.LIGHT, new PropertyFilter(null, 15.0, null));
                });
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
        context.clickScreenButton("Redstone");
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
    }

    /** At the narrowest GUI the details replace the table, and Escape returns to it. */
    private static void compact(ClientGameTestContext context) {
        context.getInput().resizeWindow(640, 480);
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
