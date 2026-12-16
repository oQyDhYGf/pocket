package io.github.oqydhygf.pocket.client.encyclopedia;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.fullscreenShots;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.client.screen.BlockEncyclopediaScreen;
import io.github.oqydhygf.pocket.client.screen.BlockFilterScreen;
import io.github.oqydhygf.pocket.client.screen.CategoryDropdownScreen;
import io.github.oqydhygf.pocket.client.screen.ComplexStateGameTest;
import io.github.oqydhygf.pocket.client.screen.EncyclopediaInteractionGameTest;
import io.github.oqydhygf.pocket.client.screen.PocketSettingsScreen;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.lwjgl.glfw.GLFW;

/** Integration checks use the running game's registry, predicates, mixins, and real UI events. */
@SuppressWarnings("UnstableApiUsage")
public final class BlockEncyclopediaGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    verifyMovementSampling();
                    VoxelCellsGameTest.fixtures();
                });
        run(context);
        var titleValues = BlockPropertyAuditGameTest.titleValues(context);
        try (TestSingleplayerContext game = GameTestSupport.createWorld(context)) {
            BlockPropertyAuditGameTest.checkTitleValues(context, titleValues);
            inWorld(context);
            BlockPropertyAuditGameTest.pistonAdhesion(context, game);
            BlockPropertyAuditGameTest.worldMechanics(context, game);
        }
    }

    private static void verifyMovementSampling() {
        var state = ComplexStateGameTest.movementFixture(false).defaultBlockState();
        try {
            var report =
                    new BlockReport(state, new BlockCodeInspector(), new IdentityHashMap<>(), null);
            check(
                    ComplexStateGameTest.movementReads() == 1
                            && report.note(BlockMetric.MOVEMENT).contains("Speed 1"),
                    "Movement value and note must use one sample of each factor");
            ComplexStateGameTest.movementFixture(true);
            var unavailable =
                    new BlockReport(state, new BlockCodeInspector(), new IdentityHashMap<>(), null);
            check(
                    !unavailable.value(BlockMetric.MOVEMENT).available()
                            && unavailable
                                    .note(BlockMetric.MOVEMENT)
                                    .contains("IllegalStateException"),
                    "A failed movement getter must yield N/A rather than escaping while building its note");
        } finally {
            ComplexStateGameTest.movementFixture(false);
        }
    }

    static void run(ClientGameTestContext context) {
        EncyclopediaInteractionGameTest.verify(context);
        ComplexStateGameTest.verify(context);
        context.runOnClient(
                client -> {
                    BlockEncyclopedia index = BlockEncyclopedia.instance();
                    BlockPropertyAuditGameTest.examples(index);
                    var honey = index.report(Blocks.HONEY_BLOCK.defaultBlockState());
                    check(honey.value(BlockMetric.STICKY).yes(), "Honey is piston-sticky");
                    check(honey.value(BlockMetric.MOVABLE).yes(), "Honey is piston-movable");
                    check(honey.value(BlockMetric.MOVEMENT).yes(), "Honey affects movement");
                    check(
                            honey.value(BlockMetric.WIDTH).min() == 14,
                            "Honey collision width must be 14px");
                    check(
                            honey.value(BlockMetric.TOP_GAP).min() == 1
                                    && honey.value(BlockMetric.BOTTOM_GAP).min() == 0,
                            "Honey top/bottom gaps must be 1/0px");
                    check(
                            honey.value(BlockMetric.SIDE_GAP).min() == 1
                                    && honey.value(BlockMetric.SIDE_GAP).max() == 1,
                            "Honey side gaps must be 1px");
                    var cauldron = index.report(Blocks.CAULDRON.defaultBlockState());
                    check(
                            cauldron.geometry().boxes().size() > 1
                                    && cauldron.geometry()
                                            .face(Direction.UP)
                                            .pixels()
                                            .contains(12.0),
                            "Cauldron cavity must be included");
                    check(
                            cauldron.geometry().face(Direction.DOWN).pixels().contains(3.0),
                            "Cauldron undercut must be included");
                    check(
                            index.report(Blocks.COMPOSTER.defaultBlockState())
                                            .geometry()
                                            .face(Direction.UP)
                                            .pixels()
                                            .size()
                                    > 1,
                            "Composter inner floor must be included");
                    check(
                            index.report(Blocks.GRINDSTONE.defaultBlockState())
                                            .geometry()
                                            .boxes()
                                            .size()
                                    > 1,
                            "All grindstone boxes must be retained");
                    check(
                            !index.report(Blocks.OBSIDIAN.defaultBlockState())
                                    .value(BlockMetric.MOVABLE)
                                    .yes(),
                            "Obsidian cannot move");
                    check(
                            !index.report(Blocks.CHEST.defaultBlockState())
                                    .value(BlockMetric.MOVABLE)
                                    .yes(),
                            "Block entities cannot move in vanilla");
                    check(
                            !index.report(
                                            Blocks.PISTON
                                                    .defaultBlockState()
                                                    .setValue(BlockStateProperties.EXTENDED, true))
                                    .value(BlockMetric.MOVABLE)
                                    .yes(),
                            "Extended pistons cannot move");
                    check(
                            index.report(Blocks.REDSTONE_WIRE.defaultBlockState())
                                    .value(BlockMetric.REDIRECTS_REDSTONE)
                                    .yes(),
                            "Wire redirects redstone");
                    check(
                            index.report(Blocks.CHEST.defaultBlockState())
                                    .value(BlockMetric.COMPARATOR)
                                    .yes(),
                            "Chest has comparator output");
                    check(
                            index.report(Blocks.OAK_SLAB.defaultBlockState())
                                    .value(BlockMetric.WATERLOGGABLE)
                                    .yes(),
                            "Slab is waterloggable");
                    check(
                            !index.report(
                                            Blocks.OAK_SLAB
                                                    .defaultBlockState()
                                                    .setValue(
                                                            BlockStateProperties.WATERLOGGED, true))
                                    .value(BlockMetric.FLAMMABLE)
                                    .yes(),
                            "Waterlogged slab is not flammable");
                    check(
                            index.report(Blocks.OAK_PLANKS.defaultBlockState())
                                    .value(BlockMetric.FLAMMABLE)
                                    .yes(),
                            "Wood is flammable");
                    check(
                            index.report(Blocks.TORCH.defaultBlockState())
                                    .value(BlockMetric.FLUSHED)
                                    .yes(),
                            "Torch gets flushed");
                    check(
                            !index.report(Blocks.OAK_DOOR.defaultBlockState())
                                    .value(BlockMetric.FLUSHED)
                                    .yes(),
                            "Door rejects water");
                    check(
                            index.report(Blocks.COBWEB.defaultBlockState())
                                    .value(BlockMetric.MOVEMENT)
                                    .yes(),
                            "Cobweb movement call must be discovered from code");
                    check(
                            !index.report(Blocks.CACTUS.defaultBlockState())
                                    .value(BlockMetric.MOVEMENT)
                                    .yes(),
                            "Damage-only contact handlers must not count as movement");
                    check(
                            !index.report(Blocks.STONE.defaultBlockState())
                                    .value(BlockMetric.BLOCK_UPDATER)
                                    .yes(),
                            "Stone only has the empty base neighbor handler");
                    check(
                            index.report(Blocks.REDSTONE_WIRE.defaultBlockState())
                                    .value(BlockMetric.BLOCK_UPDATER)
                                    .yes(),
                            "Wire implements neighborChanged");
                    var search =
                            index.search(
                                    "redstone_lamp",
                                    Map.of(BlockMetric.LIGHT, new PropertyFilter(null, 15.0, 15.0)),
                                    true);
                    while (!search.complete()) search.advance();
                    check(
                            search.matches().size() == 1
                                    && search.matches()
                                            .getFirst()
                                            .report()
                                            .state()
                                            .getValue(BlockStateProperties.LIT),
                            "Any-state search must find lit lamp even though default is unlit");
                    EnumMap<BlockMetric, PropertyFilter> incompatible =
                            new EnumMap<>(BlockMetric.class);
                    incompatible.put(BlockMetric.LIGHT, new PropertyFilter(null, 15.0, 15.0));
                    incompatible.put(BlockMetric.FLAMMABLE, new PropertyFilter(true, null, null));
                    var impossible = index.search("redstone_lamp", incompatible, true);
                    while (!impossible.complete()) impossible.advance();
                    check(impossible.matches().isEmpty(), "Every filter must match the same state");
                    // Exercise all registered defaults: unavailable geometry/predicates must not
                    // silently ship.
                    for (var entry : index.entries()) {
                        var report = index.report(entry.block().defaultBlockState());
                        check(report.geometry() != null, "Missing collision query: " + entry.id());
                        for (BlockMetric metric : BlockMetric.values()) {
                            if (metric == BlockMetric.TOP_GAP
                                    || metric == BlockMetric.BOTTOM_GAP
                                    || metric == BlockMetric.SIDE_GAP) continue;
                            check(
                                    report.value(metric).available(),
                                    "Missing "
                                            + metric
                                            + " for "
                                            + entry.id()
                                            + ": "
                                            + report.note(metric));
                        }
                    }
                });
        testLampFilter(context);
        context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
        context.clickScreenButton("Blocks");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        testFamilies(context);
        testPlacementVariants(context);
        context.runOnClient(client -> query(client.gui.screen()).setValue("honey_block"));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(
                client ->
                        check(
                                ((BlockEncyclopediaScreen) client.gui.screen()).matchingCount()
                                        == 1,
                                "Name/ID search must find honey"));
        context.runOnClient(
                client -> {
                    var screen = client.gui.screen();
                    check(
                            screen.children().stream()
                                    .filter(Button.class::isInstance)
                                    .map(Button.class::cast)
                                    .noneMatch(
                                            button ->
                                                    button.getMessage()
                                                            .getString()
                                                            .equals("State")),
                            "State must be part of the Shape tab");
                    Button sort =
                            screen.children().stream()
                                    .filter(Button.class::isInstance)
                                    .map(Button.class::cast)
                                    .filter(
                                            button ->
                                                    button.getMessage().getString().equals("Sort"))
                                    .findFirst()
                                    .orElseThrow();
                    check(sort.getWidth() <= 56, "Sort must stay compact");
                    check(
                            sort.getHeight() == 18,
                            "Controls share the mod's 18-pixel control height");
                });
        checkFilterToolbar(context, false);
        context.takeScreenshot("block-encyclopedia-honey");
        context.clickScreenButton("Shape");
        context.takeScreenshot("block-encyclopedia-honey-shape");
        fullscreenShots(context, "block-encyclopedia-honey-shape");
        context.runOnClient(client -> query(client.gui.screen()).setValue("cauldron"));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.takeScreenshot("block-encyclopedia-cauldron");
        context.clickScreenButton("Filters (0)");
        context.waitForScreen(BlockFilterScreen.class);
        testFilterCategoriesAndColumns(context);
        context.runOnClient(client -> query(client.gui.screen()).setValue("Hardness"));
        context.runOnClient(
                client -> {
                    var widgets = nested(client.gui.screen());
                    EditBox min =
                            widgets.stream()
                                    .filter(EditBox.class::isInstance)
                                    .map(EditBox.class::cast)
                                    .filter(
                                            field ->
                                                    field.getMessage()
                                                            .getString()
                                                            .equals("Hardness minimum"))
                                    .findFirst()
                                    .orElseThrow();
                    min.setValue("2");
                    min.setValue("NaN");
                    min.setValue("2");
                });
        context.takeScreenshot("block-encyclopedia-filters");
        fullscreenShots(context, "block-encyclopedia-filters");
        context.clickScreenButton("Done");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        checkFilterToolbar(context, true);
        context.takeScreenshot("block-encyclopedia-active-filters");
        context.clickScreenButton("Clear");
        checkFilterToolbar(context, false);
        context.runOnClient(client -> query(client.gui.screen()).setValue("grindstone"));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.getInput().resizeWindow(854, 480);
        context.waitTicks(2);
        context.takeScreenshot("block-encyclopedia-small");
        context.getInput().resizeWindow(1600, 900);
        context.waitTicks(2);
        context.takeScreenshot("block-encyclopedia-wide");
        fullscreenShots(context, "block-encyclopedia-wide");
        context.clickScreenButton("Shape");
        var before =
                context.computeOnClient(
                        client ->
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                        .selectedBlock()
                                        .report()
                                        .state());
        GameTestSupport.clickButton(context, "face: wall");
        context.runOnClient(
                client ->
                        check(
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                                .selectedBlock()
                                                .report()
                                                .state()
                                        != before,
                                "State property click must select a different shape/state"));
        context.takeScreenshot("block-encyclopedia-state");
        GameTestSupport.clickButton(context, "Reset");
        context.runOnClient(
                client ->
                        check(
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                                .selectedBlock()
                                                .report()
                                                .state()
                                        == before,
                                "Reset must restore the default shape and state"));
        context.clickScreenButton("Properties");
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.clickScreenButton("All");
        context.waitForScreen(CategoryDropdownScreen.class);
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.takeScreenshot("block-properties-category-dropdown");
        context.getInput().pressKey(GLFW.GLFW_KEY_DOWN);
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.runOnClient(
                client ->
                        check(
                                client.gui.screen().children().stream()
                                        .filter(Button.class::isInstance)
                                        .anyMatch(
                                                widget ->
                                                        ((Button) widget)
                                                                .getMessage()
                                                                .getString()
                                                                .equals("Physics")),
                                "Dropdown categories must support keyboard selection"));
        context.takeScreenshot("block-encyclopedia-physics");
        context.clickScreenButton("Sort");
        context.waitForScreen(BlockFilterScreen.class);
        context.runOnClient(client -> query(client.gui.screen()).setValue("Hardness"));
        GameTestSupport.clickButton(context, "Hardness");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.clickScreenButton("Filters (0)");
        context.waitForScreen(BlockFilterScreen.class);
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.takeScreenshot("block-encyclopedia-filter-grid");
        context.runOnClient(client -> query(client.gui.screen()).setValue("Obstructs cactus"));
        GameTestSupport.clickButton(context, "Any");
        context.takeScreenshot("block-encyclopedia-cactus-filter");
        context.clickScreenButton("Done");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.runOnClient(
                client -> query(client.gui.screen()).setValue("minecraft:netherite_block"));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(
                client ->
                        check(
                                ((BlockEncyclopediaScreen) client.gui.screen()).matchingCount()
                                        == 1,
                                "Yes must include a solid cactus obstruction"));
        context.clickScreenButton("Filters (1)");
        context.waitForScreen(BlockFilterScreen.class);
        context.runOnClient(client -> query(client.gui.screen()).setValue("Obstructs cactus"));
        GameTestSupport.clickButton(context, "Yes");
        context.clickScreenButton("Done");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(
                client ->
                        check(
                                ((BlockEncyclopediaScreen) client.gui.screen()).matchingCount()
                                        == 0,
                                "No must exclude a solid cactus obstruction"));
        context.clickScreenButton("Clear");
        context.runOnClient(client -> query(client.gui.screen()).setValue("grindstone"));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.clickScreenButton("Filters (0)");
        context.waitForScreen(BlockFilterScreen.class);
        context.runOnClient(client -> query(client.gui.screen()).setValue("Movable"));
        GameTestSupport.clickButton(context, "Any");
        context.takeScreenshot("block-encyclopedia-filter-toggle");
        context.clickScreenButton("Done");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.getInput().resizeWindow(640, 480);
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.waitTicks(2);
        checkFilterToolbar(context, true);
        int filteredSearchWidth =
                context.computeOnClient(client -> query(client.gui.screen()).getWidth());
        context.takeScreenshot("block-encyclopedia-minimum-active-filters");
        context.clickScreenButton("Clear");
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        checkFilterToolbar(context, false);
        context.runOnClient(
                client -> {
                    check(
                            query(client.gui.screen()).getWidth() >= filteredSearchWidth,
                            "Compact search must retain its full width when filters change");
                    check(
                            query(client.gui.screen()).getValue().equals("grindstone"),
                            "Clearing metric filters must preserve the search");
                    check(
                            ((BlockEncyclopediaScreen) client.gui.screen()).matchingCount() == 1,
                            "Clear must immediately restore the matching block");
                });
        context.clickScreenButton("Shape");
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.takeScreenshot("block-encyclopedia-minimum");
        context.getInput().resizeWindow(1600, 900);
        context.waitTicks(2);
        context.clickScreenButton("Done");
        context.waitForScreen(PocketSettingsScreen.class);
        context.clickScreenButton("Done");
    }

    private static Block block(String path) {
        return BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(path));
    }

    private static void testFamilies(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    BlockEncyclopedia index = BlockEncyclopedia.instance();
                    BlockPropertyAuditGameTest.familyProperties(index);
                    Function<Block, String> family =
                            block ->
                                    index.families()
                                            .of(
                                                    index.entries().stream()
                                                            .filter(entry -> entry.block() == block)
                                                            .findFirst()
                                                            .orElseThrow())
                                            .key();
                    for (String[] pair :
                            new String[][] {
                                {"white_wool", "red_wool"},
                                {"candle", "red_candle"},
                                {"flower_pot", "potted_dandelion"},
                                {"dandelion", "poppy"},
                                {"sunflower", "lilac"},
                                {"water_cauldron", "powder_snow_cauldron"},
                                {"stone_stairs", "andesite_stairs"},
                                {"sandstone_stairs", "red_sandstone_stairs"},
                                {"oak_planks", "birch_planks"},
                                {"crimson_planks", "warped_planks"},
                                {"oak_door", "crimson_door"},
                                {"copper_block", "weathered_copper"},
                                {"waxed_copper_block", "waxed_oxidized_copper"},
                                {"tube_coral_fan", "brain_coral_fan"},
                                {"dead_tube_coral_fan", "dead_brain_coral_fan"},
                                {"oak_fence", "spruce_fence"},
                                {"oak_fence_gate", "spruce_fence_gate"},
                                {"oak_button", "warped_button"},
                                {"oak_shelf", "birch_shelf"},
                                {"coal_ore", "iron_ore"},
                                {"deepslate_coal_ore", "deepslate_iron_ore"},
                                {"creeper_head", "zombie_head"},
                                {"furnace", "smoker"},
                                {"infested_stone", "infested_stone_bricks"},
                                {"ochre_froglight", "verdant_froglight"},
                                {"crimson_stem", "stripped_warped_stem"},
                                {"wheat", "carrots"}
                            })
                        check(
                                family.apply(block(pair[0])).equals(family.apply(block(pair[1]))),
                                "Matching blocks must share a family: " + String.join(", ", pair));
                    for (String[] pair :
                            new String[][] {
                                {"white_wool", "white_concrete"},
                                {"flower_pot", "decorated_pot"},
                                {"dandelion", "sunflower"},
                                {"stone_stairs", "oak_stairs"},
                                {"oak_planks", "crimson_planks"},
                                {"oak_door", "copper_door"},
                                {"copper_block", "waxed_copper_block"},
                                {"tube_coral_fan", "dead_tube_coral_fan"},
                                {"tube_coral", "tube_coral_fan"},
                                {"oak_button", "stone_button"},
                                {"oak_pressure_plate", "stone_pressure_plate"},
                                {"torch", "redstone_torch"},
                                {"coal_ore", "deepslate_coal_ore"},
                                {"oak_fence", "nether_brick_fence"}
                            })
                        check(
                                !family.apply(block(pair[0])).equals(family.apply(block(pair[1]))),
                                "Different blocks must keep separate families: "
                                        + String.join(", ", pair));
                    for (String id :
                            List.of(
                                    "iron_door",
                                    "iron_trapdoor",
                                    "lava_cauldron",
                                    "oxidized_copper",
                                    "blue_ice",
                                    "bamboo_sapling",
                                    "redstone_ore",
                                    "light_weighted_pressure_plate",
                                    "heavy_weighted_pressure_plate"))
                        check(
                                family.apply(block(id)).startsWith("block/"),
                                "Blocks unlike their candidates must stay ungrouped: " + id);
                    query(client.gui.screen()).setValue("wool");
                });
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(
                client -> {
                    check(
                            ((BlockEncyclopediaScreen) client.gui.screen()).matchingCount() == 16,
                            "Grouping must preserve every searchable wool color");
                    check(
                            nested(client.gui.screen()).stream()
                                            .filter(Button.class::isInstance)
                                            .count()
                                    == 1,
                            "Wool colors must start collapsed into one family row");
                });
        context.takeScreenshot("block-encyclopedia-grouped-colors");
        String selectedId =
                context.computeOnClient(
                        client ->
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                        .selectedBlock()
                                        .entry()
                                        .id());
        context.takeScreenshot("block-encyclopedia-family-preview-first");
        context.waitTicks(40);
        context.takeScreenshot("block-encyclopedia-family-preview-next");
        context.runOnClient(
                client ->
                        check(
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                        .selectedBlock()
                                        .entry()
                                        .id()
                                        .equals(selectedId),
                                "Cycling family previews must not change the selected block's details"));
        GameTestSupport.clickButton(context, "▸ Wool (16)");
        context.runOnClient(
                client -> {
                    check(
                            nested(client.gui.screen()).stream()
                                            .filter(Button.class::isInstance)
                                            .count()
                                    == 17,
                            "Expanding a family must show all 16 searchable colors");
                    check(
                            nested(client.gui.screen()).stream()
                                    .filter(Button.class::isInstance)
                                    .allMatch(widget -> widget.getHeight() == 31),
                            "Family and individual block rows must share the same height");
                });
        context.takeScreenshot("block-encyclopedia-expanded-colors");
        GameTestSupport.clickButton(context, "Red Wool");
        context.runOnClient(
                client ->
                        check(
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                        .selectedBlock()
                                        .report()
                                        .state()
                                        .is(block("red_wool")),
                                "Grouped variants must still open their own details"));
        context.getInput().resizeWindow(640, 480);
        context.waitTicks(2);
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.takeScreenshot("block-encyclopedia-grouped-minimum");
        context.getInput().resizeWindow(1280, 720);
        context.waitTicks(2);
        GameTestSupport.clickButton(context, "▾ Wool (16)");
        context.runOnClient(
                client ->
                        check(
                                nested(client.gui.screen()).stream()
                                                .filter(Button.class::isInstance)
                                                .count()
                                        == 1,
                                "Collapsing an expanded family must hide its variants"));
        GameTestSupport.clickButton(context, "▸ Wool (16)");
        context.runOnClient(client -> query(client.gui.screen()).setValue("wool "));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(
                client ->
                        check(
                                nested(client.gui.screen()).stream()
                                                .filter(Button.class::isInstance)
                                                .count()
                                        == 1,
                                "A new search must start with matching families collapsed"));
    }

    static void inWorld(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    BlockEncyclopedia index = BlockEncyclopedia.instance();
                    // Ask vanilla's survival rule in an isolated, otherwise valid cactus placement.
                    BlockPropertyAuditGameTest.examples(index);
                    BlockState[] neighbor = {Blocks.AIR.defaultBlockState()};
                    Function<BlockPos, BlockState> placement =
                            pos ->
                                    pos.equals(BlockPos.ZERO.east())
                                            ? neighbor[0]
                                            : pos.equals(BlockPos.ZERO.below())
                                                    ? Blocks.SAND.defaultBlockState()
                                                    : pos.equals(BlockPos.ZERO)
                                                            ? Blocks.CACTUS.defaultBlockState()
                                                            : Blocks.AIR.defaultBlockState();
                    LevelReader cactusView =
                            (LevelReader)
                                    Proxy.newProxyInstance(
                                            LevelReader.class.getClassLoader(),
                                            new Class<?>[] {LevelReader.class},
                                            (proxy, method, arguments) ->
                                                    switch (method.getName()) {
                                                        case "getBlockState" ->
                                                                placement.apply(
                                                                        (BlockPos) arguments[0]);
                                                        case "getFluidState" ->
                                                                placement
                                                                        .apply(
                                                                                (BlockPos)
                                                                                        arguments[
                                                                                                0])
                                                                        .getFluidState();
                                                        default ->
                                                                method.invoke(
                                                                        client.level, arguments);
                                                    });
                    int states = 0;
                    var checkedGeometry =
                            Collections.newSetFromMap(
                                    new IdentityHashMap<CollisionGeometry, Boolean>());
                    for (var entry : index.entries()) {
                        for (var state : entry.states()) {
                            var report = index.report(state);
                            check(
                                    report.geometry() != null,
                                    "Every registry state must have a collision measurement: "
                                            + state);
                            if (checkedGeometry.add(report.geometry()))
                                VoxelCellsGameTest.verify(state, report.geometry());
                            for (BlockMetric metric : BlockMetric.values()) {
                                if (metric == BlockMetric.TOP_GAP
                                        || metric == BlockMetric.BOTTOM_GAP
                                        || metric == BlockMetric.SIDE_GAP) continue;
                                check(
                                        report.value(metric).available(),
                                        "Missing "
                                                + metric
                                                + " for "
                                                + state
                                                + ": "
                                                + report.note(metric));
                            }
                            check(
                                    report.value(BlockMetric.MOVABLE).yes()
                                            == PistonBaseBlock.isPushable(
                                                    state,
                                                    client.level,
                                                    BlockPos.ZERO,
                                                    Direction.EAST,
                                                    false,
                                                    Direction.EAST),
                                    "Piston index must agree with the live vanilla predicate: "
                                            + state);
                            neighbor[0] = state;
                            check(
                                    report.value(BlockMetric.OBSTRUCTS_CACTUS).yes()
                                            == !Blocks.CACTUS
                                                    .defaultBlockState()
                                                    .canSurvive(cactusView, BlockPos.ZERO),
                                    "Cactus obstruction must agree with vanilla survival for every state: "
                                            + state);
                            states++;
                        }
                    }
                    Pocket.LOGGER.info(
                            "Block encyclopedia verified {} blocks and {} states",
                            index.entries().size(),
                            states);
                    client.player.connection.sendCommand("pocket blocks");
                });
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(client -> query(client.gui.screen()).setValue("minecraft:oak_stairs"));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.clickScreenButton("Shape");
        int internalBoxes =
                context.computeOnClient(
                        client ->
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                        .selectedBlock()
                                        .report()
                                        .geometry()
                                        .internalBoxes()
                                        .size());
        GameTestSupport.clickButton(context, "Internal hitboxes (" + internalBoxes + ")");
        context.runOnClient(
                client ->
                        check(
                                internalBoxes > 1,
                                "The stair hitbox list must expose the native internal cells"));
        context.takeScreenshot("block-encyclopedia-internal-hitboxes");
        context.takeScreenshot("block-encyclopedia-in-world");
        context.clickScreenButton("Done");
    }

    /** Follow the guide's lamp search through both state modes. */
    private static void testLampFilter(ClientGameTestContext context) {
        context.setScreen(() -> new BlockEncyclopediaScreen(null));
        context.runOnClient(client -> query(client.gui.screen()).setValue("redstone_lamp"));
        context.clickScreenButton("Filters (0)");
        context.waitForScreen(BlockFilterScreen.class);
        context.runOnClient(client -> query(client.gui.screen()).setValue("Light level"));
        context.waitTick();
        context.runOnClient(
                client ->
                        GameTestSupport.field(client.gui.screen(), "Light level minimum")
                                .setValue("15"));
        context.takeScreenshot("lamp-filter");
        context.clickScreenButton("Done");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        for (int expected : new int[] {0, 1}) {
            if (expected == 1) context.clickScreenButton("Defaults");
            context.waitFor(
                    client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
            context.runOnClient(
                    client ->
                            check(
                                    ((BlockEncyclopediaScreen) client.gui.screen()).matchingCount()
                                            == expected,
                                    "Only Any state should find the lit lamp"));
            if (expected == 1) context.clickScreenButton("Shape");
            fullscreenShots(context, expected == 0 ? "lamp-default" : "lamp-lit");
        }
    }

    private static EditBox query(Screen screen) {
        return (EditBox)
                screen.children().stream()
                        .filter(EditBox.class::isInstance)
                        .findFirst()
                        .orElseThrow();
    }

    private static void checkFilterToolbar(ClientGameTestContext context, boolean active) {
        context.runOnClient(
                client -> {
                    Screen screen = client.gui.screen();
                    var buttons =
                            screen.children().stream()
                                    .filter(Button.class::isInstance)
                                    .map(Button.class::cast)
                                    .toList();
                    Button clear =
                            buttons.stream()
                                    .filter(
                                            button ->
                                                    button.getMessage().getString().equals("Clear"))
                                    .findFirst()
                                    .orElseThrow();
                    Button filters =
                            buttons.stream()
                                    .filter(
                                            button ->
                                                    button.getMessage()
                                                            .getString()
                                                            .startsWith("Filters ("))
                                    .findFirst()
                                    .orElseThrow();
                    check(
                            clear.visible == active && clear.active == active,
                            "Clear should only be available when filters are active");
                    check(
                            query(screen).getRight() < filters.getX()
                                    || query(screen).getBottom() <= filters.getY(),
                            "Search and Filters must not overlap");
                    if (active) {
                        check(
                                clear.getX() > filters.getRight()
                                        && clear.getX() - filters.getRight() <= 6,
                                "Clear must be immediately beside Filters");
                        check(
                                clear.getY() == filters.getY()
                                        && clear.getHeight() == filters.getHeight(),
                                "Filter actions must align");
                        check(clear.getRight() <= screen.width, "Clear must fit in the screen");
                    }
                });
    }

    private static void testPlacementVariants(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var index = BlockEncyclopedia.instance();
                    for (String[] pair :
                            new String[][] {
                                {"torch", "wall_torch"},
                                {"redstone_torch", "redstone_wall_torch"},
                                {"soul_torch", "soul_wall_torch"},
                                {"copper_torch", "copper_wall_torch"},
                                {"skeleton_skull", "skeleton_wall_skull"},
                                {"player_head", "player_wall_head"},
                                {"oak_sign", "oak_wall_sign"},
                                {"oak_hanging_sign", "oak_wall_hanging_sign"},
                                {"tube_coral_fan", "tube_coral_wall_fan"},
                                {"dead_tube_coral_fan", "dead_tube_coral_wall_fan"},
                                {"white_banner", "white_wall_banner"}
                            }) {
                        var base =
                                index.entries().stream()
                                        .filter(entry -> entry.block() == block(pair[0]))
                                        .findFirst()
                                        .orElseThrow();
                        var wall =
                                index.entries().stream()
                                        .filter(entry -> entry.block() == block(pair[1]))
                                        .findFirst()
                                        .orElseThrow();
                        check(
                                index.variants().primary(wall).equals(base),
                                "Placement counterparts must share a primary catalog entry: "
                                        + pair[1]);
                        check(
                                index.variants().forms(base).equals(List.of(base, wall)),
                                "Both placements must retain their own states: " + pair[0]);
                    }
                    query(client.gui.screen()).setValue("tube coral fan");
                });
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(
                client ->
                        check(
                                ((BlockEncyclopediaScreen) client.gui.screen()).matchingCount()
                                        == 2,
                                "Living and dead coral fans must each have one row, combining their wall counterparts"));
        context.runOnClient(client -> query(client.gui.screen()).setValue("minecraft:wall_torch"));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(
                client -> {
                    check(
                            ((BlockEncyclopediaScreen) client.gui.screen()).matchingCount() == 1,
                            "A wall placement ID must remain searchable without adding a duplicate row");
                    check(
                            nested(client.gui.screen()).stream()
                                    .filter(Button.class::isInstance)
                                    .anyMatch(
                                            widget ->
                                                    widget.getMessage()
                                                            .getString()
                                                            .equals("Torch")),
                            "Wall-only searches must still use the primary block's catalog row");
                });
        context.clickScreenButton("Shape");
        context.takeScreenshot("block-encyclopedia-wall-placement");
        GameTestSupport.clickButton(context, "Placement: Wall");
        context.runOnClient(
                client ->
                        check(
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                        .selectedBlock()
                                        .report()
                                        .state()
                                        .is(Blocks.TORCH),
                                "Placement switch must select the primary block's state"));
        GameTestSupport.clickButton(context, "Placement: Default");
        context.runOnClient(
                client ->
                        check(
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                        .selectedBlock()
                                        .report()
                                        .state()
                                        .is(Blocks.WALL_TORCH),
                                "Placement switch must select the wall block's state"));
        context.clickScreenButton("Properties");
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.takeScreenshot("block-encyclopedia-wall-properties");
        context.getInput().resizeWindow(640, 480);
        context.waitTicks(2);
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.takeScreenshot("block-properties-minimum");
        context.clickScreenButton("All");
        context.waitForScreen(CategoryDropdownScreen.class);
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.takeScreenshot("block-properties-dropdown-minimum");
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.getInput().resizeWindow(1280, 720);
        context.waitTicks(2);
    }

    private static void testFilterCategoriesAndColumns(ClientGameTestContext context) {
        context.clickScreenButton("All");
        context.waitForScreen(CategoryDropdownScreen.class);
        context.runOnClient(
                client -> {
                    var labels =
                            nested(client.gui.screen()).stream()
                                    .map(widget -> widget.getMessage().getString())
                                    .toList();
                    check(
                            labels.equals(
                                    List.of(
                                            "All",
                                            "Geometry",
                                            "Physics",
                                            "Redstone",
                                            "Updates",
                                            "Light",
                                            "Material")),
                            "The category dropdown must follow the requested order");
                });
        context.takeScreenshot("block-filter-category-dropdown");
        GameTestSupport.clickButton(context, "Geometry");
        context.waitForScreen(BlockFilterScreen.class);
        int originalScale = context.computeOnClient(client -> client.options.guiScale().get());
        context.getInput().resizeWindow(1920, 1080);
        context.runOnClient(client -> client.options.guiScale().set(2));
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    GameTestSupport.checkLayout(client.gui.screen());
                    ContainerObjectSelectionList<?> list =
                            (ContainerObjectSelectionList<?>)
                                    client.gui.screen().children().stream()
                                            .filter(ContainerObjectSelectionList.class::isInstance)
                                            .findFirst()
                                            .orElseThrow();
                    int widest = 0;
                    for (var row : list.children()) {
                        var controls = new ArrayList<AbstractWidget>();
                        row.visitWidgets(controls::add);
                        widest = Math.max(widest, controls.size());
                        for (int i = 0; i < controls.size(); i++) {
                            var widget = controls.get(i);
                            check(
                                    widget.getX() >= list.getX()
                                            && widget.getRight() <= list.getRight(),
                                    "Filter controls must fit their columns");
                            if (i > 0)
                                check(
                                        controls.get(i - 1).getRight() <= widget.getX(),
                                        "Filter inputs must not overlap within a row");
                        }
                    }
                    check(
                            widest >= 6,
                            "Wide screens must show at least three numeric filters per row");
                    check(
                            nested(client.gui.screen()).stream()
                                    .noneMatch(
                                            widget ->
                                                    widget.getMessage()
                                                            .getString()
                                                            .equals("Hardness minimum")),
                            "Dropdown selection must limit the displayed category");
                });
        context.takeScreenshot("block-filter-three-columns");
        context.runOnClient(client -> client.options.guiScale().set(originalScale));
        context.getInput().resizeWindow(640, 480);
        context.waitTicks(2);
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.clickScreenButton("Geometry");
        context.waitForScreen(CategoryDropdownScreen.class);
        context.takeScreenshot("block-filter-dropdown-minimum");
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitForScreen(BlockFilterScreen.class);
        context.clickScreenButton("Geometry");
        context.waitForScreen(CategoryDropdownScreen.class);
        GameTestSupport.clickButton(context, "All");
        context.waitForScreen(BlockFilterScreen.class);
        context.getInput().resizeWindow(1280, 720);
        context.waitTicks(2);
    }

    private static List<AbstractWidget> nested(Screen screen) {
        List<AbstractWidget> widgets = new ArrayList<>();
        for (var child : screen.children())
            if (child instanceof ContainerObjectSelectionList<?> list)
                list.children().forEach(entry -> entry.visitWidgets(widgets::add));
        return widgets;
    }
}
