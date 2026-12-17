package io.github.oqydhygf.pocket.client.encyclopedia;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.client.screen.BlockEncyclopediaScreen;
import io.github.oqydhygf.pocket.client.screen.ComplexStateGameTest;
import io.github.oqydhygf.pocket.client.screen.EncyclopediaInteractionGameTest;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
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
            BlockPropertyAuditGameTest.worldSupport(context, game);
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
                            // Tag values wait for a world; the world checks require them.
                            if (metric == BlockMetric.TOP_GAP
                                    || metric == BlockMetric.BOTTOM_GAP
                                    || metric == BlockMetric.SIDE_GAP
                                    || metric.needsWorld()) continue;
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
        context.runOnClient(client -> familyData());
        io.github.oqydhygf.pocket.client.screen.EncyclopediaUiGameTest.blocks(context);
    }

    private static void familyData() {
        {
            {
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
                            {"oak_door", "birch_door"},
                            {"crimson_door", "warped_door"},
                            {"copper_block", "weathered_copper"},
                            {"waxed_copper_block", "waxed_oxidized_copper"},
                            {"tube_coral_fan", "brain_coral_fan"},
                            {"dead_tube_coral_fan", "dead_brain_coral_fan"},
                            {"oak_fence", "spruce_fence"},
                            {"oak_fence_gate", "spruce_fence_gate"},
                            {"oak_button", "warped_button"},
                            {"oak_shelf", "birch_shelf"},
                            {"iron_ore", "lapis_ore"},
                            {"deepslate_iron_ore", "deepslate_lapis_ore"},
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
                            // Lava can set an oak door alight but not a crimson one.
                            {"oak_door", "crimson_door"},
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
            }
        }
    }

    static void inWorld(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    BlockEncyclopedia index = BlockEncyclopedia.instance();
                    // Ask vanilla's survival rule in an isolated, otherwise valid cactus placement.
                    BlockPropertyAuditGameTest.examples(index);
                    BlockPropertyAuditGameTest.worldExamples(index);
                    BlockPropertyAuditGameTest.supportExamples(index);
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
        context.runOnClient(
                client -> {
                    var screen = (BlockEncyclopediaScreen) client.gui.screen();
                    screen.openRow(screen.shownRows().getFirst());
                });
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
        context.runOnClient(client -> client.gui.screen().onClose());
    }

    private static Block block(String path) {
        return BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(path));
    }

    static EditBox query(Screen screen) {
        return (EditBox)
                screen.children().stream()
                        .filter(EditBox.class::isInstance)
                        .findFirst()
                        .orElseThrow();
    }
}
