package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.encyclopedia.VoxelCells;
import io.github.oqydhygf.pocket.client.screen.PocketSettingsScreen;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

@SuppressWarnings("UnstableApiUsage")
public final class BlockHitboxGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (var game = createWorld(context)) {
            prepareGround(game);
            game.getServer().runCommand("setblock 0 5 4 oak_slab[type=bottom]");
            game.getServer().runCommand("setblock 1 5 4 powder_snow");
            game.getServer().runCommand("setblock 2 5 4 honey_block");
            game.getServer().runCommand("setblock 3 6 4 stone");
            game.getServer().runCommand("setblock 3 7 4 scaffolding[distance=0]");
            game.getServer().runCommand("setblock 4 5 4 oak_stairs[facing=north,shape=outer_left]");
            game.getServer().runCommand("setblock 6 5 4 oak_fence");
            game.getServer().runCommand("setblock 8 5 4 torch");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            client.level
                                    .getBlockState(new BlockPos(2, 5, 4))
                                    .is(Blocks.HONEY_BLOCK));
            context.runOnClient(BlockHitboxGameTest::verify);
            context.runOnClient(BlockHitboxAuditGameTest::verify);
            context.runOnClient(MovingBlockHitboxGameTest::verify);
            FrozenPistonHitboxGameTest.verify(context, game);

            game.getServer().runCommand("tp @a 4.5 5 0.5 0 15");
            game.getConnection().waitForClientboundPackets();
            context.runOnClient(
                    client -> {
                        var settings = PocketClient.settings();
                        settings.blockHitboxes.edit("true");
                        settings.blockHitboxMode.edit("Targeted block");
                        settings.blockHitboxColor.edit("#55FFFFC0");
                        settings.blockHitboxLineThickness.edit("1");
                    });
            context.setScreen(() -> null);
            context.waitFor(
                    client ->
                            client.hitResult instanceof BlockHitResult hit
                                    && hit.getType() == HitResult.Type.BLOCK
                                    && hit.getBlockPos().equals(new BlockPos(4, 5, 4)));
            context.waitTicks(2);
            context.takeScreenshot("pocket-internal-hitboxes-targeted");
            context.runOnClient(
                    client -> {
                        PocketClient.settings().blockHitboxMode.edit("Nearby blocks");
                        PocketClient.settings().blockHitboxRadius.edit("6");
                        PocketClient.settings().blockHitboxLimit.edit("128");
                    });
            context.waitTicks(2);
            context.takeScreenshot("pocket-internal-hitboxes-nearby");
            context.runOnClient(
                    client -> PocketClient.settings().blockHitboxMode.edit("Targeted block"));
            game.getServer().runCommand("tp @a 4.5 5 0.5 14 -18");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            client.hitResult instanceof BlockHitResult hit
                                    && hit.getType() == HitResult.Type.BLOCK
                                    && hit.getBlockPos().equals(new BlockPos(3, 7, 4)));
            context.waitTicks(2);
            context.takeScreenshot("pocket-internal-hitboxes-scaffolding-below");
            settingsUi(context);
        } finally {
            context.setScreen(() -> null);
        }
    }

    private static void verify(Minecraft client) {
        var settings =
                new PocketSettings(new ConfigStore(Path.of("unused-hitboxes.json"), ignored -> {}));
        var renderer = new BlockHitboxRenderer(settings);
        var slab = new BlockPos(0, 5, 4);
        aim(client, slab);
        renderer.tick(client);
        check(
                draw(renderer, client, box -> true).isEmpty(),
                "Internal block hitboxes must start disabled");
        settings.blockHitboxes.edit("true");
        settings.blockHitboxColor.edit("#12345680");
        settings.blockHitboxLineThickness.edit("3");
        renderer.tick(client);

        for (var position :
                List.of(
                        slab,
                        new BlockPos(2, 5, 4),
                        new BlockPos(4, 5, 4),
                        new BlockPos(6, 5, 4))) {
            aim(client, position);
            var drawn = draw(renderer, client, box -> true);
            check(
                    drawn.size() == 1 && drawn.getFirst().isAlwaysOnTop(),
                    "Draw exactly the targeted block through walls");
            var gizmo = (InternalHitboxGizmo) drawn.getFirst().gizmo();
            var nativeShape =
                    client.level
                            .getBlockState(position)
                            .getCollisionShape(
                                    client.level, position, CollisionContext.of(client.player));
            check(
                    gizmo.boxes.equals(VoxelCells.boxes(nativeShape))
                            && gizmo.position.equals(position),
                    "Render the exact live shape cells at their world position: " + position);
            check(
                    gizmo.color == settings.blockHitboxColor.get() && gizmo.width == 3,
                    "Internal hitboxes must honor their own color, alpha and thickness");
            if (position.getX() == 4)
                check(
                        gizmo.boxes.size() > nativeShape.toAabbs().size(),
                        "Stairs must retain their native subdivisions rather than merged cuboids");
            if (position.getX() == 6)
                check(
                        gizmo.boxes.stream().anyMatch(box -> box.maxY > 1),
                        "Fence hitboxes must retain their overhang above one block");
        }
        aim(client, slab);
        var old =
                ((InternalHitboxGizmo) draw(renderer, client, box -> true).getFirst().gizmo())
                        .boxes;
        var original = client.level.getBlockState(slab);
        try {
            client.level.setBlock(
                    slab, original.setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP), 18);
            var updated =
                    (InternalHitboxGizmo) draw(renderer, client, box -> true).getFirst().gizmo();
            check(
                    !old.equals(updated.boxes)
                            && updated.boxes.stream().allMatch(box -> box.minY >= 0.5),
                    "Changing a block state must immediately replace its internal hitboxes");
        } finally {
            client.level.setBlock(slab, original, 18);
        }
        var scaffold = new BlockPos(10, 5, 4);
        var oldScaffold = client.level.getBlockState(scaffold);
        Vec3 feet = client.player.position();
        try {
            client.level.setBlock(
                    scaffold,
                    Blocks.SCAFFOLDING
                            .defaultBlockState()
                            .setValue(BlockStateProperties.STABILITY_DISTANCE, 0)
                            .setValue(BlockStateProperties.BOTTOM, false),
                    18);
            aim(client, scaffold);
            client.player.setPos(feet.x, 8, feet.z);
            check(
                    draw(renderer, client, box -> true).size() == 1,
                    "Scaffolding must have a collision surface for a player above it");
            client.player.setPos(feet.x, 5, feet.z);
            check(
                    draw(renderer, client, box -> true).size() == 1,
                    "Inspection must show scaffolding while the inspecting player is below it");
            BlockHitboxAuditGameTest.sneak(client, true);
            check(
                    draw(renderer, client, box -> true).size() == 1,
                    "Sneaking must not hide scaffolding in inspection mode");
            BlockHitboxAuditGameTest.sneak(client, false);
            settings.blockHitboxContext.edit("Player");
            check(
                    draw(renderer, client, box -> true).isEmpty(),
                    "Entity-dependent shapes must be queried again even when the block state is unchanged");
        } finally {
            client.player.setPos(feet.x, feet.y, feet.z);
            BlockHitboxAuditGameTest.sneak(client, false);
            client.level.setBlock(scaffold, oldScaffold, 18);
            settings.blockHitboxContext.edit("Inspection");
        }
        aim(client, slab);
        settings.blockHitboxThroughWalls.edit("false");
        check(
                !draw(renderer, client, box -> true).getFirst().isAlwaysOnTop(),
                "Hitbox occlusion is independently configurable");
        check(draw(renderer, client, box -> false).isEmpty(), "Offscreen shapes must be culled");
        aim(client, new BlockPos(8, 5, 4));
        check(
                draw(renderer, client, box -> true).isEmpty(),
                "An empty collision shape must produce no boxes");
        client.hitResult = BlockHitResult.miss(Vec3.ZERO, Direction.UP, BlockPos.ZERO);
        check(
                draw(renderer, client, box -> true).isEmpty(),
                "A crosshair miss must not outline the reported cell");
        var unloaded = new BlockPos(30000, 5, 30000);
        aim(client, unloaded);
        check(
                draw(renderer, client, box -> true).isEmpty()
                        && client.level
                                        .getChunkSource()
                                        .getChunk(
                                                unloaded.getX() >> 4,
                                                unloaded.getZ() >> 4,
                                                ChunkStatus.FULL,
                                                false)
                                == null,
                "Targeting an unloaded chunk must neither load it nor draw it");

        settings.blockHitboxMode.edit("Nearby blocks");
        settings.blockHitboxRadius.edit("8");
        settings.blockHitboxLimit.edit("2");
        renderer.tick(client);
        var nearby = draw(renderer, client, box -> true);
        check(
                renderer.targets().size() == 2 && nearby.size() == 2,
                "Nearby mode must enforce its block limit");
        Vec3 camera = client.gameRenderer.mainCamera().position();
        double previous = -1;
        for (BlockPos position : renderer.targets()) {
            Vec3 local = camera.subtract(position.getX(), position.getY(), position.getZ());
            double distance =
                    renderer.shape(client, position)
                            .closestPointTo(local)
                            .orElseThrow()
                            .distanceToSqr(local);
            check(
                    distance >= previous && distance <= 64,
                    "Nearby shapes must be ordered nearest first within the radius");
            previous = distance;
        }
        settings.blockHitboxRadius.edit("1");
        renderer.tick(client);
        check(
                renderer.targets().stream()
                        .allMatch(
                                pos -> {
                                    Vec3 local =
                                            camera.subtract(pos.getX(), pos.getY(), pos.getZ());
                                    return renderer.shape(client, pos)
                                                    .closestPointTo(local)
                                                    .orElseThrow()
                                                    .distanceToSqr(local)
                                            <= 1;
                                }),
                "Reducing the nearby radius must discard distant shapes");
        settings.overlays.edit("false");
        renderer.tick(client);
        check(
                renderer.targets().isEmpty() && draw(renderer, client, box -> true).isEmpty(),
                "All overlays must gate discovery and rendering");
        renderer.reset(null);
        check(renderer.targets().isEmpty(), "Changing worlds must release selected blocks");
    }

    private static void settingsUi(ClientGameTestContext context) {
        context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
        clickButton(context, "Rendering");
        context.runOnClient(client -> search(client.gui.screen()).setValue("Hitbox targets"));
        context.waitTick();
        context.runOnClient(
                client ->
                        check(
                                controls(client.gui.screen()).stream()
                                        .noneMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                .getString()
                                                                .equals("Targeted block")),
                                "Rendering must not contain the hitbox targeting controls"));
        clickButton(context, "Block hitboxes");
        context.runOnClient(client -> search(client.gui.screen()).setValue(""));
        context.waitTick();
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-internal-hitboxes-settings");
        context.getInput().resizeWindow(640, 480);
        context.waitTicks(2);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-internal-hitboxes-settings-compact");
        context.clickScreenButton("Done");
    }

    private static void aim(Minecraft client, BlockPos position) {
        client.hitResult =
                new BlockHitResult(Vec3.atCenterOf(position), Direction.NORTH, position, false);
    }

    private static List<SimpleGizmoCollector.GizmoInstance> draw(
            BlockHitboxRenderer renderer, Minecraft client, Predicate<AABB> visible) {
        var collector = new SimpleGizmoCollector();
        try (var ignored = Gizmos.withCollector(collector)) {
            renderer.draw(client, client.gameRenderer.mainCamera().position(), visible);
        }
        return RenderTestSupport.logical(collector.drainGizmos());
    }
}
