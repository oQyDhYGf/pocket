package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.encyclopedia.VoxelCells;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import java.nio.file.Path;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.TreeSet;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Exercises the actual selector and renderer, including live block entities and empty contexts. */
final class BlockHitboxAuditGameTest {
    static void verify(Minecraft client) {
        var settings =
                new PocketSettings(
                        new ConfigStore(Path.of("unused-hitbox-audit.json"), ignored -> {}));
        settings.blockHitboxes.edit("true");
        var renderer = new BlockHitboxRenderer(settings);
        renderer.tick(client);
        Vec3 originalPosition = client.player.position();
        float yaw = client.player.getYRot(), pitch = client.player.getXRot();
        var hit = client.hitResult;
        var boots = client.player.getItemBySlot(EquipmentSlot.FEET);
        var fallDistance = client.player.fallDistance;
        var input = client.player.input.keyPresses;
        try {
            sneak(client, false);
            client.player.fallDistance = 0;
            client.player.setItemSlot(EquipmentSlot.FEET, ItemStack.EMPTY);
            allStates(client, settings, renderer);
            conditional(client, settings, renderer);
            worldShapes(client, settings, renderer);
        } finally {
            client.player.setPos(originalPosition.x, originalPosition.y, originalPosition.z);
            client.player.setYRot(yaw);
            client.player.setXRot(pitch);
            client.player.input.keyPresses = input;
            client.player.setItemSlot(EquipmentSlot.FEET, boots);
            client.player.fallDistance = fallDistance;
            client.hitResult = hit;
        }
    }

    private static void allStates(
            Minecraft client, PocketSettings settings, BlockHitboxRenderer renderer) {
        var pos = new BlockPos(0, 8, 0);
        var previous = client.level.getBlockState(pos);
        client.player.setPos(0.5, 6, 0.5);
        client.player.setYRot(0);
        client.player.setXRot(-90);
        var probe =
                CollisionContext.of(
                        new FallingBlockEntity(EntityTypes.FALLING_BLOCK, client.level));
        var sampled = Collections.newSetFromMap(new IdentityHashMap<VoxelShape, Boolean>());
        var conditional = new TreeSet<String>();
        int states = 0, drawn = 0;
        double overhang = 0;
        try {
            for (var block : BuiltInRegistries.BLOCK) {
                for (var state : block.getStateDefinition().getPossibleStates()) {
                    client.level.setBlock(pos, state, 18);
                    aim(client, pos);
                    VoxelShape neutral =
                            state.getCollisionShape(client.level, pos, CollisionContext.empty());
                    VoxelShape player =
                            state.getCollisionShape(
                                    client.level, pos, CollisionContext.of(client.player));
                    VoxelShape expected =
                            neutral.isEmpty()
                                    ? state.getCollisionShape(client.level, pos, probe)
                                    : neutral;
                    if (Shapes.joinIsNotEmpty(expected, player, BooleanOp.NOT_SAME))
                        conditional.add(BuiltInRegistries.BLOCK.getKey(block).toString());
                    settings.blockHitboxContext.edit("Inspection");
                    VoxelShape actual = renderer.shape(client, pos);
                    check(
                            !Shapes.joinIsNotEmpty(expected, actual, BooleanOp.NOT_SAME),
                            "Inspection must preserve native collision geometry for " + state);
                    var target = renderer.target(client, 1);
                    check(
                            expected.isEmpty() ? target == null : pos.equals(target),
                            "Every state must be selectable exactly when its inspected collision is nonempty: "
                                    + state);
                    if (!expected.isEmpty()) {
                        var bounds = expected.bounds();
                        overhang =
                                Math.max(
                                        overhang,
                                        Math.max(
                                                Math.max(
                                                        Math.max(-bounds.minX, bounds.maxX - 1),
                                                        Math.max(-bounds.minY, bounds.maxY - 1)),
                                                Math.max(-bounds.minZ, bounds.maxZ - 1)));
                        if (sampled.add(expected)) {
                            assertDrawn(client, renderer, pos, expected);
                            drawn++;
                        }
                    }
                    settings.blockHitboxContext.edit("Player");
                    check(
                            !Shapes.joinIsNotEmpty(
                                    player, renderer.shape(client, pos), BooleanOp.NOT_SAME),
                            "Player mode must agree with the actual native context for " + state);
                    target = renderer.target(client, 1);
                    check(
                            player.isEmpty() ? target == null : pos.equals(target),
                            "Player-mode selection must agree with the actual native collision for "
                                    + state);
                    states++;
                }
            }
            check(
                    overhang <= BlockHitboxRenderer.SEARCH_MARGIN,
                    "The targeting search must cover every registered collision overhang");
            check(
                    conditional.contains("minecraft:scaffolding")
                            && conditional.contains("minecraft:powder_snow"),
                    "The audit must expose both disappearing conditional blocks");
            Pocket.LOGGER.info(
                    "Hitbox renderer audit: {} blocks, {} states, {} distinct rendered shapes, maximum static overhang {}; conditional blocks: {}",
                    BuiltInRegistries.BLOCK.size(),
                    states,
                    drawn,
                    overhang,
                    conditional);
        } finally {
            client.level.setBlock(pos, previous, 18);
            settings.blockHitboxContext.edit("Inspection");
        }
    }

    private static void conditional(
            Minecraft client, PocketSettings settings, BlockHitboxRenderer renderer) {
        var pos = new BlockPos(0, 8, 0);
        var previous = client.level.getBlockState(pos);
        try {
            client.player.setPos(0.5, 6, 0.5);
            client.player.setXRot(-90);
            for (BlockState state :
                    List.of(
                            Blocks.SCAFFOLDING.defaultBlockState(),
                            Blocks.POWDER_SNOW.defaultBlockState())) {
                client.level.setBlock(pos, state, 18);
                aim(client, pos);
                settings.blockHitboxContext.edit("Inspection");
                var inspected = renderer.shape(client, pos);
                check(!inspected.isEmpty(), "Inspection must show " + state + " from below");
                assertDrawn(client, renderer, pos, inspected);
                sneak(client, true);
                assertDrawn(client, renderer, pos, inspected);
                sneak(client, false);
                settings.blockHitboxMode.edit("Nearby blocks");
                settings.blockHitboxRadius.edit("4");
                settings.blockHitboxLimit.edit("128");
                renderer.tick(client);
                check(
                        renderer.targets().contains(pos),
                        "Nearby discovery must include conditional inspection shapes: " + state);
                settings.blockHitboxContext.edit("Player");
                renderer.tick(client);
                check(
                        !renderer.targets().contains(pos),
                        "Nearby discovery must honor an empty player collision: " + state);
                settings.blockHitboxMode.edit("Targeted block");
            }
            client.level.setBlock(pos, Blocks.POWDER_SNOW.defaultBlockState(), 18);
            settings.blockHitboxContext.edit("Player");
            client.player.setPos(0.5, 10, 0.5);
            client.player.setXRot(90);
            client.player.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.LEATHER_BOOTS));
            aim(client, pos);
            check(
                    !renderer.shape(client, pos).isEmpty(),
                    "Leather boots must activate powder snow's native walking collision");
            assertDrawn(client, renderer, pos, renderer.shape(client, pos));
            sneak(client, true);
            check(
                    renderer.shape(client, pos).isEmpty(),
                    "Sneaking must update player powder-snow collision without a state change");
            sneak(client, false);
            client.player.setItemSlot(EquipmentSlot.FEET, ItemStack.EMPTY);
            client.player.fallDistance = 3;
            var falling = renderer.shape(client, pos);
            check(
                    !falling.isEmpty() && falling.bounds().maxY < 1,
                    "Falling must select powder snow's distinct lower impact surface");
            assertDrawn(client, renderer, pos, falling);
            client.player.fallDistance = 0;
        } finally {
            client.level.setBlock(pos, previous, 18);
            settings.blockHitboxContext.edit("Inspection");
            settings.blockHitboxMode.edit("Targeted block");
            sneak(client, false);
        }
    }

    private static void worldShapes(
            Minecraft client, PocketSettings settings, BlockHitboxRenderer renderer) {
        var low = new BlockPos(0, 5, 13);
        var high = new BlockPos(1, 6, 13);
        var lowBefore = client.level.getBlockState(low);
        var highBefore = client.level.getBlockState(high);
        client.player.setPos(0.5, 4.7, 10);
        client.player.setYRot(0);
        client.player.setXRot(0);
        try {
            for (var state :
                    List.of(
                            Blocks.OAK_FENCE.defaultBlockState(),
                            Blocks.COBBLESTONE_WALL.defaultBlockState(),
                            Blocks.OAK_FENCE_GATE.defaultBlockState())) {
                client.level.setBlock(low, state, 18);
                miss(client);
                Vec3 from = client.player.getEyePosition(1),
                        to = from.add(client.player.getViewVector(1).scale(5));
                check(
                        client.level
                                        .clip(
                                                new ClipContext(
                                                        from,
                                                        to,
                                                        ClipContext.Block.OUTLINE,
                                                        ClipContext.Fluid.NONE,
                                                        client.player))
                                        .getType()
                                == HitResult.Type.MISS,
                        "The fixture must aim above the selection shape: " + state);
                check(
                        low.equals(renderer.target(client, 1)),
                        "Targeting must find the collision overhang above its owner's cell: "
                                + state);
                assertDrawn(client, renderer, low, renderer.shape(client, low));
            }
            client.level.setBlock(
                    low,
                    Blocks.OAK_FENCE_GATE
                            .defaultBlockState()
                            .setValue(BlockStateProperties.OPEN, true),
                    18);
            miss(client);
            check(
                    renderer.target(client, 1) == null,
                    "Opening a gate must immediately remove its collision target");
            client.level.setBlock(low, Blocks.AIR.defaultBlockState(), 18);
            client.player.setPos(0.75, 4.7, 10);

            var moving =
                    Blocks.MOVING_PISTON
                            .defaultBlockState()
                            .setValue(BlockStateProperties.FACING, Direction.EAST);
            client.level.setBlock(high, moving, 18);
            var piston =
                    new PistonMovingBlockEntity(
                            high,
                            moving,
                            Blocks.STONE.defaultBlockState(),
                            Direction.EAST,
                            true,
                            false);
            client.level.setBlockEntity(piston);
            miss(client);
            check(
                    high.equals(renderer.target(client, 1)),
                    "Moving piston collisions must be targeted despite having no outline and occupying a neighboring cell");
            var before = renderer.shape(client, high);
            assertDrawn(client, renderer, high, before);
            Vec3 nearbyCamera = new Vec3(0.1, 6.5, 12.7);
            settings.blockHitboxMode.edit("Nearby blocks");
            settings.blockHitboxRadius.edit("1");
            renderer.tick(client, nearbyCamera);
            check(
                    Vec3.atCenterOf(high).distanceToSqr(nearbyCamera) > 1
                            && renderer.targets().contains(high),
                    "Nearby mode must include a collision entering the radius from an owner cell outside it");
            var nearbyCollector = new SimpleGizmoCollector();
            try (var ignored = Gizmos.withCollector(nearbyCollector)) {
                renderer.draw(client, nearbyCamera, bounds -> true);
            }
            check(
                    nearbyCollector.drainGizmos().size() == 1,
                    "Distance culling must retain the actual nearby moving collision");
            settings.blockHitboxMode.edit("Targeted block");
            PistonMovingBlockEntity.tick(client.level, high, moving, piston);
            var progressed = renderer.shape(client, high);
            check(
                    !VoxelCells.boxes(before).equals(VoxelCells.boxes(progressed)),
                    "The piston fixture must advance without changing block state");
            miss(client);
            assertDrawn(client, renderer, high, progressed);

            var shulker =
                    Blocks.SHULKER_BOX
                            .defaultBlockState()
                            .setValue(BlockStateProperties.FACING, Direction.WEST);
            client.level.setBlock(high, shulker, 18);
            var box = (ShulkerBoxBlockEntity) client.level.getBlockEntity(high);
            aim(client, high);
            var closed = renderer.shape(client, high);
            assertDrawn(client, renderer, high, closed);
            box.triggerEvent(ShulkerBoxBlockEntity.EVENT_SET_OPEN_COUNT, 1);
            for (int i = 0; i < 10; i++)
                ShulkerBoxBlockEntity.tick(client.level, high, shulker, box);
            var open = renderer.shape(client, high);
            check(
                    open.bounds().minX < 0
                            && !VoxelCells.boxes(closed).equals(VoxelCells.boxes(open)),
                    "Opening the shulker must expand its live collision into a neighboring cell");
            miss(client);
            check(
                    high.equals(renderer.target(client, 1)),
                    "The expanded shulker collision must be found outside its owner's cell");
            assertDrawn(client, renderer, high, open);
            Pocket.LOGGER.info(
                    "Hitbox live fixtures passed: scaffolding, powder snow, fences, walls, gates, moving pistons and opening shulker boxes");
        } finally {
            client.level.setBlock(low, lowBefore, 18);
            client.level.setBlock(high, highBefore, 18);
        }
    }

    private static void assertDrawn(
            Minecraft client, BlockHitboxRenderer renderer, BlockPos pos, VoxelShape expected) {
        var collector = new SimpleGizmoCollector();
        try (var ignored = Gizmos.withCollector(collector)) {
            renderer.draw(client, client.gameRenderer.mainCamera().position(), bounds -> true);
        }
        var submitted = collector.drainGizmos();
        check(submitted.size() == 1, "Expected exactly one rendered collision shape at " + pos);
        var prepared = (PreparedGizmo) submitted.getFirst().gizmo();
        var original = (InternalHitboxGizmo) prepared.originals().getFirst();
        check(
                original.position.equals(pos) && original.boxes.equals(VoxelCells.boxes(expected)),
                "The rendered cells must exactly match the current native shape, including block-entity progress, at "
                        + pos);
    }

    private static void aim(Minecraft client, BlockPos pos) {
        client.hitResult = new BlockHitResult(Vec3.atCenterOf(pos), Direction.NORTH, pos, false);
    }

    private static void miss(Minecraft client) {
        Vec3 to =
                client.player
                        .getEyePosition(1)
                        .add(
                                client.player
                                        .getViewVector(1)
                                        .scale(client.player.blockInteractionRange()));
        client.hitResult = BlockHitResult.miss(to, Direction.NORTH, BlockPos.containing(to));
    }

    static void sneak(Minecraft client, boolean enabled) {
        var previous = client.player.input.keyPresses;
        client.player.input.keyPresses =
                new Input(
                        previous.forward(),
                        previous.backward(),
                        previous.left(),
                        previous.right(),
                        previous.jump(),
                        enabled,
                        previous.sprint());
        check(
                client.player.isDescending() == enabled,
                "The fixture must change the actual local-player collision input");
    }
}
