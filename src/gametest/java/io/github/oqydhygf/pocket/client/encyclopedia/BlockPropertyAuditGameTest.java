package io.github.oqydhygf.pocket.client.encyclopedia;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import io.github.oqydhygf.pocket.Pocket;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonStructureResolver;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;

/**
 * Independent examples for every metric, plus vanilla piston resolution for every registry state.
 */
@SuppressWarnings("UnstableApiUsage")
final class BlockPropertyAuditGameTest {
    private BlockPropertyAuditGameTest() {}

    static Map<BlockState, Map<BlockMetric, MetricValue>> titleValues(
            ClientGameTestContext context) {
        return context.computeOnClient(
                client -> {
                    Map<BlockState, Map<BlockMetric, MetricValue>> values = new HashMap<>();
                    var index = BlockEncyclopedia.instance();
                    for (var entry : index.entries()) {
                        BlockState state = entry.block().defaultBlockState();
                        Map<BlockMetric, MetricValue> metrics = new EnumMap<>(BlockMetric.class);
                        for (var metric : BlockMetric.values())
                            metrics.put(metric, index.report(state).value(metric));
                        values.put(state, metrics);
                    }
                    return values;
                });
    }

    static void checkTitleValues(
            ClientGameTestContext context, Map<BlockState, Map<BlockMetric, MetricValue>> title) {
        context.runOnClient(
                client -> {
                    var index = BlockEncyclopedia.instance();
                    var mismatches = new ArrayList<String>();
                    title.forEach(
                            (state, metrics) ->
                                    metrics.forEach(
                                            (metric, before) -> {
                                                MetricValue after =
                                                        index.report(state).value(metric);
                                                // Tag values exist only in a world.
                                                if (metric.needsWorld()) {
                                                    if (before.available())
                                                        mismatches.add(
                                                                state
                                                                        + " "
                                                                        + metric
                                                                        + " has a value before tags are bound");
                                                } else if (!before.equals(after))
                                                    mismatches.add(
                                                            state
                                                                    + " "
                                                                    + metric
                                                                    + ": title "
                                                                    + before.display()
                                                                    + ", world "
                                                                    + after.display());
                                            }));
                    check(
                            mismatches.isEmpty(),
                            "Default properties must agree before and after binding vanilla tags: "
                                    + String.join("; ", mismatches));
                });
    }

    /** Every shared family must match in each aligned state and placement form. */
    static void familyProperties(BlockEncyclopedia index) {
        var groups = new LinkedHashMap<String, List<BlockEncyclopedia.Entry>>();
        var labels = new HashMap<String, String>();
        for (var entry : index.entries()) {
            if (!index.variants().primary(entry).equals(entry)) continue;
            var family = index.families().of(entry);
            groups.computeIfAbsent(family.key(), key -> new ArrayList<>()).add(entry);
            labels.put(family.key(), family.label());
        }
        var mismatches = new ArrayList<String>();
        var seen = new HashMap<String, String>();
        groups.forEach(
                (key, members) -> {
                    if (members.size() < 2) return;
                    if (seen.put(labels.get(key), key) != null)
                        mismatches.add("duplicate family label " + labels.get(key));
                    var expected = index.variants().forms(members.getFirst());
                    for (var member : members.subList(1, members.size())) {
                        var forms = index.variants().forms(member);
                        if (forms.size() != expected.size())
                            mismatches.add(member.id() + ": placement count");
                        else
                            for (int i = 0; i < forms.size(); i++)
                                compareStates(index, expected.get(i), forms.get(i), mismatches);
                    }
                });
        check(
                mismatches.isEmpty(),
                "Family members must show identical properties: " + String.join("; ", mismatches));
    }

    private static void compareStates(
            BlockEncyclopedia index,
            BlockEncyclopedia.Entry expected,
            BlockEncyclopedia.Entry actual,
            List<String> mismatches) {
        Map<String, BlockState> states = new HashMap<>();
        expected.states().forEach(state -> states.put(stateKey(state), state));
        if (states.size() != actual.states().size()) {
            mismatches.add(actual.id() + " vs " + expected.id() + ": state count");
            return;
        }
        for (BlockState state : actual.states()) {
            BlockState other = states.get(stateKey(state));
            if (other == null) {
                mismatches.add(actual.id() + " vs " + expected.id() + ": " + stateKey(state));
                return;
            }
            var left = index.report(other);
            var right = index.report(state);
            boolean shape =
                    left.geometry() == null
                            ? right.geometry() == null
                            : right.geometry() != null
                                    && left.geometry().boxes().equals(right.geometry().boxes());
            if (!shape) {
                mismatches.add(
                        actual.id() + " vs " + expected.id() + " " + stateKey(state) + ": shape");
                return;
            }
            for (var metric : BlockMetric.values())
                // Map colors and note block sounds may differ within a family.
                if (!metric.cosmetic()
                        && (!left.value(metric).equals(right.value(metric))
                                || !left.note(metric).equals(right.note(metric)))) {
                    mismatches.add(
                            actual.id()
                                    + " vs "
                                    + expected.id()
                                    + " "
                                    + stateKey(state)
                                    + " "
                                    + metric
                                    + ": "
                                    + right.value(metric).display()
                                    + " / "
                                    + left.value(metric).display());
                    return;
                }
        }
    }

    private static String stateKey(BlockState state) {
        String text = state.toString();
        int properties = text.indexOf('[');
        return properties < 0 ? "" : text.substring(properties);
    }

    static void examples(BlockEncyclopedia index) {
        flag(index, BlockMetric.SPAWNABLE, true, Blocks.STONE);
        flag(index, BlockMetric.SPAWNABLE, false, Blocks.GLASS);
        flag(index, BlockMetric.CONDUCTIVE, true, Blocks.STONE);
        flag(index, BlockMetric.CONDUCTIVE, false, Blocks.REDSTONE_BLOCK, Blocks.GLASS);
        flag(index, BlockMetric.MOVABLE, true, Blocks.REDSTONE_BLOCK, Blocks.MANGROVE_ROOTS);
        flag(index, BlockMetric.MOVABLE, false, Blocks.OBSIDIAN, Blocks.CHEST, Blocks.TORCH);
        flag(
                index,
                BlockMetric.STICKY,
                true,
                Blocks.REDSTONE_BLOCK,
                Blocks.MANGROVE_ROOTS,
                Blocks.MUDDY_MANGROVE_ROOTS,
                Blocks.STONE,
                Blocks.GLASS,
                Blocks.SLIME_BLOCK,
                Blocks.HONEY_BLOCK);
        flag(
                index,
                BlockMetric.STICKY,
                false,
                Blocks.AIR,
                Blocks.OBSIDIAN,
                Blocks.CHEST,
                Blocks.TORCH);
        for (Block block : Blocks.GLAZED_TERRACOTTA.asList()) {
            flag(index, BlockMetric.MOVABLE, true, block);
            flag(index, BlockMetric.STICKY, false, block);
        }
        flag(index, BlockMetric.WATERLOGGABLE, true, Blocks.OAK_SLAB, Blocks.MANGROVE_ROOTS);
        flag(
                index,
                BlockMetric.WATERLOGGABLE,
                false,
                Blocks.STONE,
                Blocks.OAK_DOOR,
                Blocks.WATER,
                Blocks.KELP);
        flag(index, BlockMetric.REDIRECTS_REDSTONE, true, Blocks.REDSTONE_BLOCK, Blocks.OBSERVER);
        flag(index, BlockMetric.REDIRECTS_REDSTONE, false, Blocks.STONE);
        flag(index, BlockMetric.COMPARATOR, true, Blocks.CHEST, Blocks.FURNACE);
        flag(index, BlockMetric.COMPARATOR, false, Blocks.REDSTONE_BLOCK);
        flag(index, BlockMetric.BLOCK_UPDATER, true, Blocks.REDSTONE_WIRE);
        flag(index, BlockMetric.BLOCK_UPDATER, false, Blocks.STONE);
        flag(index, BlockMetric.SHAPE_UPDATER, true, Blocks.OAK_FENCE);
        flag(index, BlockMetric.SHAPE_UPDATER, false, Blocks.STONE);
        flag(
                index,
                BlockMetric.MOVEMENT,
                true,
                Blocks.LADDER,
                Blocks.VINE,
                Blocks.SCAFFOLDING,
                Blocks.WEEPING_VINES,
                Blocks.WEEPING_VINES_PLANT,
                Blocks.TWISTING_VINES,
                Blocks.TWISTING_VINES_PLANT,
                Blocks.CAVE_VINES,
                Blocks.CAVE_VINES_PLANT,
                Blocks.SOUL_SOIL,
                Blocks.SOUL_SAND,
                Blocks.ICE,
                Blocks.BLUE_ICE,
                Blocks.COBWEB,
                Blocks.POWDER_SNOW,
                Blocks.SWEET_BERRY_BUSH,
                Blocks.SLIME_BLOCK,
                Blocks.HONEY_BLOCK,
                Blocks.WATER,
                Blocks.LAVA);
        flag(index, BlockMetric.MOVEMENT, false, Blocks.STONE, Blocks.CACTUS);
        flag(index, BlockMetric.SUFFOCATES, true, Blocks.STONE);
        flag(index, BlockMetric.SUFFOCATES, false, Blocks.MANGROVE_ROOTS, Blocks.GLASS);
        flag(index, BlockMetric.OBSTRUCTS_CACTUS, true, Blocks.STONE, Blocks.GLASS, Blocks.LAVA);
        flag(index, BlockMetric.OBSTRUCTS_CACTUS, false, Blocks.TORCH, Blocks.WATER);
        flag(index, BlockMetric.RANDOM_TICKABLE, true, Blocks.WHEAT);
        flag(index, BlockMetric.RANDOM_TICKABLE, false, Blocks.STONE);
        flag(
                index,
                BlockMetric.FALLING,
                true,
                Blocks.SAND,
                Blocks.ANVIL,
                Blocks.SUSPICIOUS_SAND,
                Blocks.SUSPICIOUS_GRAVEL,
                Blocks.SCAFFOLDING);
        flag(index, BlockMetric.FALLING, false, Blocks.POINTED_DRIPSTONE);
        checkFlag(
                index,
                BlockMetric.FALLING,
                true,
                Blocks.POINTED_DRIPSTONE
                        .defaultBlockState()
                        .setValue(BlockStateProperties.VERTICAL_DIRECTION, Direction.DOWN));
        flag(index, BlockMetric.FALLING, false, Blocks.STONE);
        flag(index, BlockMetric.COLLISION, true, Blocks.STONE, Blocks.GLASS);
        flag(index, BlockMetric.COLLISION, false, Blocks.TORCH);
        flag(index, BlockMetric.FULL_CUBE, true, Blocks.GLASS);
        flag(index, BlockMetric.FULL_CUBE, false, Blocks.HONEY_BLOCK);
        flag(index, BlockMetric.FULL_TOP, true, Blocks.STONE);
        flag(index, BlockMetric.FULL_TOP, false, Blocks.HONEY_BLOCK);
        flag(index, BlockMetric.FULL_SIDE, true, Blocks.STONE);
        flag(index, BlockMetric.FULL_SIDE, false, Blocks.HONEY_BLOCK);
        flag(index, BlockMetric.OPAQUE, true, Blocks.STONE);
        flag(index, BlockMetric.OPAQUE, false, Blocks.GLASS, Blocks.TINTED_GLASS);
        flag(index, BlockMetric.FLAMMABLE, true, Blocks.OAK_PLANKS);
        flag(index, BlockMetric.FLAMMABLE, false, Blocks.STONE);
        flag(
                index,
                BlockMetric.FLUSHED,
                true,
                Blocks.TORCH,
                Blocks.DANDELION,
                Blocks.COBWEB,
                Blocks.CARROTS,
                Blocks.MOSS_CARPET);
        flag(
                index,
                BlockMetric.FLUSHED,
                false,
                Blocks.OAK_DOOR,
                Blocks.OAK_SLAB,
                Blocks.MANGROVE_ROOTS,
                Blocks.LADDER,
                Blocks.CHORUS_FLOWER,
                Blocks.WATER);
        flag(index, BlockMetric.BLOCKS_MOTION, true, Blocks.STONE);
        flag(index, BlockMetric.BLOCKS_MOTION, false, Blocks.COBWEB);
        number(index, BlockMetric.LIGHT, 0, Blocks.REDSTONE_LAMP.defaultBlockState());
        number(
                index,
                BlockMetric.LIGHT,
                15,
                Blocks.REDSTONE_LAMP.defaultBlockState().setValue(BlockStateProperties.LIT, true));
        number(index, BlockMetric.OPACITY, 15, Blocks.STONE.defaultBlockState());
        number(index, BlockMetric.OPACITY, 0, Blocks.GLASS.defaultBlockState());
        number(index, BlockMetric.OPACITY, 15, Blocks.TINTED_GLASS.defaultBlockState());
        number(index, BlockMetric.BLAST_RESISTANCE, 6, Blocks.REDSTONE_BLOCK.defaultBlockState());
        number(index, BlockMetric.BLAST_RESISTANCE, 1200, Blocks.OBSIDIAN.defaultBlockState());
        number(index, BlockMetric.HARDNESS, 5, Blocks.REDSTONE_BLOCK.defaultBlockState());
        number(index, BlockMetric.HARDNESS, -1, Blocks.BEDROCK.defaultBlockState());
        number(index, BlockMetric.WIDTH, 14, Blocks.HONEY_BLOCK.defaultBlockState());
        number(index, BlockMetric.HEIGHT, 15, Blocks.HONEY_BLOCK.defaultBlockState());
        number(index, BlockMetric.DEPTH, 14, Blocks.HONEY_BLOCK.defaultBlockState());
        number(index, BlockMetric.TOP_GAP, 1, Blocks.HONEY_BLOCK.defaultBlockState());
        number(index, BlockMetric.BOTTOM_GAP, 0, Blocks.HONEY_BLOCK.defaultBlockState());
        number(index, BlockMetric.SIDE_GAP, 1, Blocks.HONEY_BLOCK.defaultBlockState());
        number(index, BlockMetric.HEIGHT, 24, Blocks.OAK_FENCE.defaultBlockState());
        // Bamboo is offset by its position; it measures as if centered.
        number(index, BlockMetric.SIDE_GAP, 6.5, Blocks.BAMBOO.defaultBlockState());

        // Vanilla special cases found by reading each mechanic's code.
        flag(index, BlockMetric.SPAWNABLE, true, Blocks.SOUL_SAND, Blocks.MUD);
        flag(
                index,
                BlockMetric.SPAWNABLE,
                false,
                Blocks.MAGMA_BLOCK,
                Blocks.OAK_LEAVES,
                Blocks.ICE,
                Blocks.GLOWSTONE,
                Blocks.BARRIER,
                Blocks.OAK_SLAB);
        flag(index, BlockMetric.CONDUCTIVE, true, Blocks.SOUL_SAND, Blocks.MUD);
        flag(
                index,
                BlockMetric.CONDUCTIVE,
                false,
                Blocks.GLOWSTONE,
                Blocks.OBSERVER,
                Blocks.PISTON,
                Blocks.OAK_LEAVES);
        flag(
                index,
                BlockMetric.SUFFOCATES,
                true,
                Blocks.SOUL_SAND,
                Blocks.FARMLAND,
                Blocks.DIRT_PATH);
        flag(index, BlockMetric.OBSTRUCTS_CACTUS, true, Blocks.BAMBOO);
        flag(index, BlockMetric.OBSTRUCTS_CACTUS, false, Blocks.CHORUS_FLOWER);
        flag(
                index,
                BlockMetric.REDIRECTS_REDSTONE,
                true,
                Blocks.REPEATER,
                Blocks.COMPARATOR,
                Blocks.LEVER,
                Blocks.TARGET);
        checkFlag(
                index,
                BlockMetric.REDIRECTS_REDSTONE,
                false,
                Blocks.OBSERVER
                        .defaultBlockState()
                        .setValue(BlockStateProperties.FACING, Direction.UP));
        flag(index, BlockMetric.FLAMMABLE, true, Blocks.HAY_BLOCK, Blocks.COAL_BLOCK);
        flag(index, BlockMetric.FLAMMABLE, false, Blocks.OAK_DOOR, Blocks.CHEST);
        flag(index, BlockMetric.MOVABLE, true, Blocks.PISTON);
        flag(index, BlockMetric.MOVABLE, false, Blocks.BEDROCK, Blocks.RESPAWN_ANCHOR);
        flag(
                index,
                BlockMetric.MOVEMENT,
                true,
                Blocks.BED.asList().getFirst(),
                Blocks.PACKED_ICE,
                Blocks.FROSTED_ICE,
                Blocks.POTENT_SULFUR);

        BlockState wetRoots =
                Blocks.MANGROVE_ROOTS
                        .defaultBlockState()
                        .setValue(BlockStateProperties.WATERLOGGED, true);
        checkFlag(index, BlockMetric.STICKY, true, wetRoots);
        checkFlag(index, BlockMetric.WATERLOGGABLE, true, wetRoots);
        checkFlag(index, BlockMetric.FLAMMABLE, false, wetRoots);
        checkFlag(index, BlockMetric.FLUSHED, false, wetRoots);
        checkFlag(
                index,
                BlockMetric.RANDOM_TICKABLE,
                false,
                Blocks.WHEAT.defaultBlockState().setValue(BlockStateProperties.AGE_7, 7));
        checkFlag(
                index,
                BlockMetric.FULL_TOP,
                true,
                Blocks.OAK_SLAB
                        .defaultBlockState()
                        .setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP));
        checkFlag(index, BlockMetric.FULL_TOP, false, Blocks.OAK_SLAB.defaultBlockState());
        checkFlag(
                index,
                BlockMetric.MOVEMENT,
                true,
                Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(BlockStateProperties.OPEN, true));
        checkFlag(index, BlockMetric.MOVEMENT, false, Blocks.OAK_TRAPDOOR.defaultBlockState());
    }

    /** Tools, tags, fire odds and other values read from vanilla, checked in a world. */
    static void worldExamples(BlockEncyclopedia index) {
        choice(index, BlockMetric.TOOL, "Pickaxe", Blocks.STONE, Blocks.OBSIDIAN);
        choice(index, BlockMetric.TOOL, "Axe", Blocks.OAK_PLANKS, Blocks.CHEST);
        choice(index, BlockMetric.TOOL, "Shovel", Blocks.DIRT, Blocks.SAND);
        choice(index, BlockMetric.TOOL, "Hoe", Blocks.HAY_BLOCK, Blocks.SCULK);
        choice(index, BlockMetric.TOOL, "Sword", Blocks.COBWEB, Blocks.BAMBOO);
        choice(index, BlockMetric.TOOL, "Shears", Blocks.WOOL.white(), Blocks.OAK_LEAVES);
        choice(index, BlockMetric.TOOL, "Any", Blocks.TORCH, Blocks.GLASS, Blocks.BEDROCK);
        choice(index, BlockMetric.TIER, "None", Blocks.DIRT, Blocks.GLASS, Blocks.OAK_PLANKS);
        choice(index, BlockMetric.TIER, "Wooden", Blocks.STONE, Blocks.COAL_ORE, Blocks.COBWEB);
        choice(index, BlockMetric.TIER, "Stone", Blocks.IRON_ORE, Blocks.LAPIS_ORE);
        choice(index, BlockMetric.TIER, "Iron", Blocks.DIAMOND_ORE, Blocks.GOLD_ORE);
        choice(index, BlockMetric.TIER, "Diamond", Blocks.OBSIDIAN, Blocks.ANCIENT_DEBRIS);
        flag(
                index,
                BlockMetric.EMITS_POWER,
                true,
                Blocks.REDSTONE_TORCH,
                Blocks.LEVER,
                Blocks.REDSTONE_BLOCK,
                Blocks.DAYLIGHT_DETECTOR);
        flag(index, BlockMetric.EMITS_POWER, false, Blocks.STONE, Blocks.REDSTONE_LAMP);
        flag(index, BlockMetric.BLOCK_ENTITY, true, Blocks.CHEST, Blocks.OAK_SIGN, Blocks.BEACON);
        flag(index, BlockMetric.BLOCK_ENTITY, false, Blocks.STONE, Blocks.CRAFTING_TABLE);
        flag(index, BlockMetric.REPLACEABLE, true, Blocks.SHORT_GRASS, Blocks.WATER, Blocks.AIR);
        flag(index, BlockMetric.REPLACEABLE, false, Blocks.STONE, Blocks.OAK_SLAB);
        number(index, BlockMetric.IGNITE_ODDS, 5, Blocks.OAK_PLANKS.defaultBlockState());
        number(index, BlockMetric.BURN_ODDS, 20, Blocks.OAK_PLANKS.defaultBlockState());
        number(index, BlockMetric.IGNITE_ODDS, 30, Blocks.OAK_LEAVES.defaultBlockState());
        number(index, BlockMetric.BURN_ODDS, 60, Blocks.OAK_LEAVES.defaultBlockState());
        number(index, BlockMetric.BURN_ODDS, 0, Blocks.STONE.defaultBlockState());
        number(
                index,
                BlockMetric.BURN_ODDS,
                0,
                Blocks.OAK_LEAVES
                        .defaultBlockState()
                        .setValue(BlockStateProperties.WATERLOGGED, true));
        flag(index, BlockMetric.WITHER_IMMUNE, true, Blocks.BEDROCK, Blocks.END_PORTAL_FRAME);
        flag(index, BlockMetric.WITHER_IMMUNE, false, Blocks.STONE, Blocks.OBSIDIAN);
        flag(index, BlockMetric.DRAGON_IMMUNE, true, Blocks.OBSIDIAN, Blocks.END_STONE);
        flag(index, BlockMetric.DRAGON_IMMUNE, false, Blocks.STONE);
        choice(index, BlockMetric.INSTRUMENT, "Bass drum", Blocks.STONE);
        choice(index, BlockMetric.INSTRUMENT, "Bass", Blocks.OAK_PLANKS);
        choice(index, BlockMetric.INSTRUMENT, "Snare drum", Blocks.SAND);
        choice(index, BlockMetric.INSTRUMENT, "Clicks", Blocks.GLASS);
        choice(index, BlockMetric.INSTRUMENT, "Bell", Blocks.GOLD_BLOCK);
        choice(index, BlockMetric.INSTRUMENT, "Harp", Blocks.DIRT);
        choice(index, BlockMetric.INSTRUMENT, "Zombie", Blocks.ZOMBIE_HEAD);
        check(
                BlockMetric.INSTRUMENT.options().size() == NoteBlockInstrument.values().length,
                "Every note block instrument has a name");
        choice(index, BlockMetric.MAP_COLOR, "Stone", Blocks.STONE);
        choice(index, BlockMetric.MAP_COLOR, "Grass", Blocks.GRASS_BLOCK);
        choice(index, BlockMetric.MAP_COLOR, "None", Blocks.AIR);
        choice(index, BlockMetric.MAP_COLOR, "White terracotta", Blocks.DYED_TERRACOTTA.white());
        choice(index, BlockMetric.MAP_COLOR, "Glow lichen", Blocks.VERDANT_FROGLIGHT);
        check(
                index.report(Blocks.OAK_LOG.defaultBlockState()).tags().contains("#logs"),
                "Block tags list vanilla tags without their namespace");
        var logs = index.search("#logs_that_burn", Map.of(), false);
        while (!logs.complete()) logs.advance();
        check(
                logs.matches().stream().anyMatch(match -> match.entry().block() == Blocks.OAK_LOG)
                        && logs.matches().stream()
                                .noneMatch(match -> match.entry().block() == Blocks.CRIMSON_STEM),
                "#logs_that_burn finds burnable logs only");
        // #logs is a tag of its own, so it must not also pull in #logs_that_burn's members only.
        var exact = index.search("#logs", Map.of(), false);
        while (!exact.complete()) exact.advance();
        check(
                exact.matches().stream().anyMatch(match -> match.entry().block() == Blocks.OAK_LOG)
                        && exact.matches().stream()
                                .allMatch(match -> match.report().tags().contains("#logs")),
                "#logs matches the tag named exactly that");
        // Every state reads every new value, and every block that needs a tool has one.
        var missing = new ArrayList<String>();
        for (var entry : index.entries())
            for (var state : entry.states()) {
                var report = index.report(state);
                for (var metric :
                        List.of(
                                BlockMetric.TOOL,
                                BlockMetric.TIER,
                                BlockMetric.INSTRUMENT,
                                BlockMetric.MAP_COLOR,
                                BlockMetric.IGNITE_ODDS,
                                BlockMetric.WITHER_IMMUNE))
                    if (!report.value(metric).available()) missing.add(state + " " + metric);
                // Only unbreakable blocks may have no tool that drops them, like command blocks.
                if (report.value(BlockMetric.TIER).min() == BlockMetric.TIER.options().size() - 1
                        && report.value(BlockMetric.HARDNESS).min() != -1
                        && !missing.contains(entry.id() + " drops with no tool"))
                    missing.add(entry.id() + " drops with no tool");
            }
        check(
                missing.isEmpty(),
                "New values must be readable for every state: "
                        + String.join("; ", missing.subList(0, Math.min(20, missing.size()))));
    }

    /** Support, dust, lava, items and pathing, checked against what vanilla places on them. */
    static void supportExamples(BlockEncyclopedia index) {
        choice(index, BlockMetric.TOP_SUPPORT, "Full", Blocks.STONE, Blocks.GLASS);
        // A hopper's bowl is only a rim; redstone dust is allowed on it by name.
        choice(index, BlockMetric.TOP_SUPPORT, "Rim", Blocks.HOPPER);
        choice(index, BlockMetric.BOTTOM_SUPPORT, "Full", Blocks.STONE);
        // Leaves have no support shape: torches and lanterns do not attach to them.
        choice(index, BlockMetric.TOP_SUPPORT, "None", Blocks.OAK_LEAVES);
        choice(index, BlockMetric.BOTTOM_SUPPORT, "None", Blocks.OAK_LEAVES);
        choice(index, BlockMetric.TOP_SUPPORT, "Center", Blocks.OAK_FENCE, Blocks.COBBLESTONE_WALL);
        choice(index, BlockMetric.TOP_SUPPORT, "None", Blocks.AIR, Blocks.TORCH, Blocks.OAK_SIGN);
        choice(index, BlockMetric.SIDE_SUPPORT, "Full", Blocks.STONE);
        choice(index, BlockMetric.SIDE_SUPPORT, "None", Blocks.OAK_FENCE);
        // A bottom slab's top face sits mid-block, so nothing stands on it, but its underside is
        // full; a top slab is the reverse.
        var bottomSlab = Blocks.OAK_SLAB.defaultBlockState();
        var topSlab = bottomSlab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP);
        choiceState(index, BlockMetric.TOP_SUPPORT, "None", bottomSlab);
        choiceState(index, BlockMetric.BOTTOM_SUPPORT, "Full", bottomSlab);
        choiceState(index, BlockMetric.TOP_SUPPORT, "Full", topSlab);
        choiceState(index, BlockMetric.BOTTOM_SUPPORT, "None", topSlab);
        flag(index, BlockMetric.SUPPORTS_DUST, true, Blocks.STONE, Blocks.HOPPER, Blocks.GLASS);
        flag(index, BlockMetric.SUPPORTS_DUST, false, Blocks.AIR, Blocks.OAK_FENCE, Blocks.TORCH);
        flag(index, BlockMetric.IGNITED_BY_LAVA, true, Blocks.OAK_PLANKS, Blocks.OAK_DOOR);
        flag(index, BlockMetric.IGNITED_BY_LAVA, false, Blocks.STONE, Blocks.OBSIDIAN);
        flag(index, BlockMetric.HAS_ITEM, true, Blocks.STONE, Blocks.OAK_PLANKS);
        flag(index, BlockMetric.HAS_ITEM, false, Blocks.AIR, Blocks.WATER, Blocks.FIRE);
        flag(index, BlockMetric.PATHFINDABLE, true, Blocks.AIR, Blocks.SHORT_GRASS, Blocks.TORCH);
        flag(index, BlockMetric.PATHFINDABLE, false, Blocks.STONE, Blocks.OAK_FENCE);
    }

    private static void choiceState(
            BlockEncyclopedia index, BlockMetric metric, String expected, BlockState state) {
        var value = index.report(state).value(metric);
        check(
                value.available() && metric.options().get((int) value.min()).equals(expected),
                metric + " should be " + expected + " for " + state + ", got " + value.display());
    }

    /**
     * Places every registry state in the world and asks vanilla's own placement rules what it
     * holds: redstone dust and a torch on top, a rail on top, a lantern hanging below, and wall
     * torches on all four sides. Each answer must match the support properties.
     */
    static void worldSupport(ClientGameTestContext context, TestSingleplayerContext game) {
        record Holds(
                boolean dust, boolean torch, boolean rail, boolean lantern, boolean wallTorches) {}
        Map<BlockState, Holds> outcomes =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    var level = server.overworld();
                                    BlockPos target = new BlockPos(8, 168, 8);
                                    int quiet =
                                            Block.UPDATE_KNOWN_SHAPE
                                                    | Block.UPDATE_SKIP_ON_PLACE
                                                    | Block.UPDATE_SUPPRESS_DROPS
                                                    | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS;
                                    BlockState original = level.getBlockState(target);
                                    BlockState wire = Blocks.REDSTONE_WIRE.defaultBlockState();
                                    BlockState torch = Blocks.TORCH.defaultBlockState();
                                    BlockState rail = Blocks.RAIL.defaultBlockState();
                                    BlockState lantern =
                                            Blocks.LANTERN
                                                    .defaultBlockState()
                                                    .setValue(LanternBlock.HANGING, true);
                                    Map<BlockState, Holds> results = new HashMap<>();
                                    try {
                                        for (Block block : BuiltInRegistries.BLOCK)
                                            for (BlockState state :
                                                    block.getStateDefinition()
                                                            .getPossibleStates()) {
                                                level.setBlock(target, state, quiet);
                                                boolean walls = true;
                                                for (Direction side : Direction.Plane.HORIZONTAL)
                                                    walls &=
                                                            Blocks.WALL_TORCH
                                                                    .defaultBlockState()
                                                                    .setValue(
                                                                            WallTorchBlock.FACING,
                                                                            side)
                                                                    .canSurvive(
                                                                            level,
                                                                            target.relative(side));
                                                results.put(
                                                        state,
                                                        new Holds(
                                                                wire.canSurvive(
                                                                        level, target.above()),
                                                                torch.canSurvive(
                                                                        level, target.above()),
                                                                rail.canSurvive(
                                                                        level, target.above()),
                                                                lantern.canSurvive(
                                                                        level, target.below()),
                                                                walls));
                                            }
                                    } finally {
                                        level.setBlock(target, original, quiet);
                                    }
                                    return results;
                                });
        context.runOnClient(
                client -> {
                    var index = BlockEncyclopedia.instance();
                    var mismatches = new ArrayList<String>();
                    outcomes.forEach(
                            (state, holds) -> {
                                var report = index.report(state);
                                int top = (int) report.value(BlockMetric.TOP_SUPPORT).min();
                                int bottom = (int) report.value(BlockMetric.BOTTOM_SUPPORT).min();
                                int side = (int) report.value(BlockMetric.SIDE_SUPPORT).min();
                                // Options: None, Center, Rim, Rim and center, Full.
                                boolean topCenter = top == 1 || top == 3 || top == 4;
                                boolean topRim = top >= 2;
                                boolean bottomCenter =
                                        (bottom == 1 || bottom == 3 || bottom == 4)
                                                && !state.is(BlockTags.UNSTABLE_BOTTOM_CENTER);
                                if (report.value(BlockMetric.SUPPORTS_DUST).yes() != holds.dust())
                                    mismatches.add("dust " + state + " world=" + holds.dust());
                                if (topCenter != holds.torch())
                                    mismatches.add("torch " + state + " world=" + holds.torch());
                                if (topRim != holds.rail())
                                    mismatches.add("rail " + state + " world=" + holds.rail());
                                if (bottomCenter != holds.lantern())
                                    mismatches.add(
                                            "lantern " + state + " world=" + holds.lantern());
                                if ((side == 4) != holds.wallTorches())
                                    mismatches.add(
                                            "wall torches "
                                                    + state
                                                    + " world="
                                                    + holds.wallTorches());
                            });
                    mismatches.sort(null);
                    Pocket.LOGGER.info(
                            "World support: {} states, {} mismatches",
                            outcomes.size(),
                            mismatches.size());
                    mismatches.stream()
                            .limit(200)
                            .forEach(line -> Pocket.LOGGER.warn("  {}", line));
                    check(
                            mismatches.isEmpty(),
                            mismatches.size()
                                    + " states disagree with what vanilla places on them; first: "
                                    + String.join(
                                            "; ",
                                            mismatches.subList(
                                                    0, Math.min(20, mismatches.size()))));
                });
    }

    private static void choice(
            BlockEncyclopedia index, BlockMetric metric, String expected, Block... blocks) {
        for (Block block : blocks) {
            var value = index.report(block.defaultBlockState()).value(metric);
            check(
                    value.available() && metric.options().get((int) value.min()).equals(expected),
                    metric
                            + " should be "
                            + expected
                            + " for "
                            + block
                            + ", got "
                            + value.display());
        }
    }

    static void pistonAdhesion(ClientGameTestContext context, TestSingleplayerContext game) {
        Map<BlockState, Boolean> expected =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    var level = server.overworld();
                                    BlockPos adhesivePos = new BlockPos(8, 160, 8);
                                    BlockPos candidatePos = adhesivePos.above();
                                    BlockPos pistonPos = adhesivePos.west();
                                    LevelChunkSection section =
                                            level.getChunk(adhesivePos)
                                                    .getSection(
                                                            level.getSectionIndex(
                                                                    adhesivePos.getY()));
                                    Map<BlockPos, BlockState> original = new HashMap<>();
                                    // Mutate only the section palette, so
                                    // unsupported/extended/block-entity states retain
                                    // their exact registry values without placement callbacks,
                                    // scheduled ticks or packets.
                                    for (BlockPos pos :
                                            BlockPos.betweenClosed(5, 160, 5, 11, 164, 11)) {
                                        original.put(pos.immutable(), level.getBlockState(pos));
                                        put(section, pos, Blocks.AIR.defaultBlockState());
                                    }
                                    Map<BlockState, Boolean> results = new HashMap<>();
                                    try {
                                        for (Block block : BuiltInRegistries.BLOCK) {
                                            for (BlockState state :
                                                    block.getStateDefinition()
                                                            .getPossibleStates()) {
                                                put(section, candidatePos, state);
                                                boolean carried = false;
                                                for (Block adhesive :
                                                        new Block[] {
                                                            Blocks.SLIME_BLOCK, Blocks.HONEY_BLOCK
                                                        }) {
                                                    put(
                                                            section,
                                                            adhesivePos,
                                                            adhesive.defaultBlockState());
                                                    var resolver =
                                                            new PistonStructureResolver(
                                                                    level,
                                                                    pistonPos,
                                                                    Direction.EAST,
                                                                    true);
                                                    check(
                                                            resolver.resolve(),
                                                            "An isolated adhesive branch should resolve: "
                                                                    + state);
                                                    carried |=
                                                            resolver.getToPush()
                                                                    .contains(candidatePos);
                                                }
                                                results.put(state, carried);
                                            }
                                        }
                                    } finally {
                                        original.forEach((pos, state) -> put(section, pos, state));
                                    }
                                    return results;
                                });
        context.runOnClient(
                client -> {
                    var index = BlockEncyclopedia.instance();
                    expected.forEach(
                            (state, carried) ->
                                    checkFlag(index, BlockMetric.STICKY, carried, state));
                    Pocket.LOGGER.info(
                            "Verified slime/honey piston adhesion for {} registry states",
                            expected.size());
                });
    }

    /**
     * Runs real water and piston logic against every registry state, then compares the results with
     * "Gets flushed" and "Movable". Water is tried from each side and from above.
     */
    static void worldMechanics(ClientGameTestContext context, TestSingleplayerContext game) {
        record Outcome(boolean flushed, boolean pushed) {}
        Map<BlockState, Outcome> outcomes =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    var level = server.overworld();
                                    BlockPos target = new BlockPos(8, 168, 8);
                                    var box = new AABB(target).inflate(4);
                                    Map<BlockPos, BlockState> original = new HashMap<>();
                                    for (BlockPos pos :
                                            BlockPos.betweenClosed(
                                                    target.offset(-3, -3, -3),
                                                    target.offset(3, 3, 3)))
                                        original.put(pos.immutable(), level.getBlockState(pos));
                                    int quiet =
                                            Block.UPDATE_KNOWN_SHAPE
                                                    | Block.UPDATE_SKIP_ON_PLACE
                                                    | Block.UPDATE_SUPPRESS_DROPS
                                                    | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS;
                                    BlockState stone = Blocks.STONE.defaultBlockState();
                                    BlockState air = Blocks.AIR.defaultBlockState();
                                    BlockState water = Blocks.WATER.defaultBlockState();
                                    BlockState piston =
                                            Blocks.PISTON
                                                    .defaultBlockState()
                                                    .setValue(
                                                            PistonBaseBlock.FACING, Direction.EAST);
                                    Direction[] sources = {
                                        Direction.NORTH,
                                        Direction.SOUTH,
                                        Direction.EAST,
                                        Direction.WEST,
                                        Direction.UP
                                    };
                                    Map<BlockState, Outcome> results = new HashMap<>();
                                    try {
                                        for (BlockPos pos :
                                                BlockPos.betweenClosed(
                                                        target.offset(-2, -2, -2),
                                                        target.offset(2, 2, 2)))
                                            level.setBlock(pos, stone, quiet);
                                        for (Block block : BuiltInRegistries.BLOCK) {
                                            for (BlockState state :
                                                    block.getStateDefinition()
                                                            .getPossibleStates()) {
                                                if (state.isAir()
                                                        || !state.getFluidState().isEmpty())
                                                    continue;
                                                // Stone walls leave the target as the only way
                                                // the source can spread.
                                                boolean flushed = false;
                                                for (Direction side : sources) {
                                                    BlockPos source = target.relative(side);
                                                    level.setBlock(target, state, quiet);
                                                    level.setBlock(source, water, quiet);
                                                    level.getFluidState(source)
                                                            .tick(level, source, water);
                                                    BlockState after = level.getBlockState(target);
                                                    flushed =
                                                            !after.is(block)
                                                                    && after.getFluidState()
                                                                            .is(
                                                                                    Fluids
                                                                                            .FLOWING_WATER);
                                                    level.setBlock(source, stone, quiet);
                                                    level.setBlock(target, stone, quiet);
                                                    if (flushed) break;
                                                }
                                                // An empty neighborhood keeps slime and honey
                                                // from pulling stone into the push.
                                                for (Direction side : Direction.values())
                                                    level.setBlock(
                                                            target.relative(side),
                                                            side == Direction.WEST ? piston : air,
                                                            quiet);
                                                level.setBlock(target, state, quiet);
                                                var resolver =
                                                        new PistonStructureResolver(
                                                                level,
                                                                target.west(),
                                                                Direction.EAST,
                                                                true);
                                                boolean pushed =
                                                        resolver.resolve()
                                                                && resolver.getToPush()
                                                                        .contains(target);
                                                for (Direction side : Direction.values())
                                                    level.setBlock(
                                                            target.relative(side), stone, quiet);
                                                level.setBlock(target, stone, quiet);
                                                results.put(state, new Outcome(flushed, pushed));
                                                level.getEntitiesOfClass(ItemEntity.class, box)
                                                        .forEach(Entity::discard);
                                            }
                                        }
                                    } finally {
                                        original.forEach(
                                                (pos, state) -> level.setBlock(pos, state, quiet));
                                        level.getEntitiesOfClass(ItemEntity.class, box)
                                                .forEach(Entity::discard);
                                    }
                                    return results;
                                });
        context.runOnClient(
                client -> {
                    var index = BlockEncyclopedia.instance();
                    var mismatches = new ArrayList<String>();
                    outcomes.forEach(
                            (state, outcome) -> {
                                var report = index.report(state);
                                if (report.value(BlockMetric.FLUSHED).yes() != outcome.flushed())
                                    mismatches.add(
                                            "flushed " + state + " world=" + outcome.flushed());
                                if (report.value(BlockMetric.MOVABLE).yes() != outcome.pushed())
                                    mismatches.add(
                                            "movable " + state + " world=" + outcome.pushed());
                            });
                    mismatches.sort(null);
                    Pocket.LOGGER.info(
                            "World mechanics: {} states, {} mismatches",
                            outcomes.size(),
                            mismatches.size());
                    mismatches.stream()
                            .limit(400)
                            .forEach(line -> Pocket.LOGGER.warn("  {}", line));
                    check(
                            mismatches.isEmpty(),
                            mismatches.size()
                                    + " states disagree with real water or piston behavior; first: "
                                    + String.join(
                                            "; ",
                                            mismatches.subList(
                                                    0, Math.min(20, mismatches.size()))));
                });
    }

    private static void put(LevelChunkSection section, BlockPos pos, BlockState state) {
        section.setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, state);
    }

    private static void flag(
            BlockEncyclopedia index, BlockMetric metric, boolean expected, Block... blocks) {
        for (Block block : blocks) checkFlag(index, metric, expected, block.defaultBlockState());
    }

    private static void checkFlag(
            BlockEncyclopedia index, BlockMetric metric, boolean expected, BlockState state) {
        var value = index.report(state).value(metric);
        check(
                value.available() && value.yes() == expected,
                metric + " should be " + expected + " for " + state + ", got " + value.display());
    }

    private static void number(
            BlockEncyclopedia index, BlockMetric metric, double expected, BlockState state) {
        var value = index.report(state).value(metric);
        check(
                value.min() == expected && value.max() == expected,
                metric + " should be " + expected + " for " + state + ", got " + value.display());
    }
}
