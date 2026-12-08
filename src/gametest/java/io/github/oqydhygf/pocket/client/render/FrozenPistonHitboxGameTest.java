package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.encyclopedia.VoxelCells;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import java.nio.file.Path;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * A real powered piston frozen after its first block entity tick, with a lagging vanilla client.
 */
@SuppressWarnings("UnstableApiUsage")
final class FrozenPistonHitboxGameTest {
    private static final BlockPos BASE = new BlockPos(8, 5, 13);
    private static volatile BlockPos freezeOnMovement;
    private static boolean listening;

    static void verify(ClientGameTestContext context, TestSingleplayerContext game) {
        if (!listening) {
            listening = true;
            ServerTickEvents.END_LEVEL_TICK.register(
                    level -> {
                        var pos = freezeOnMovement;
                        if (pos != null
                                && level.getBlockEntity(pos)
                                        instanceof PistonMovingBlockEntity piston
                                && piston.getProgress(1) == 0.5F) {
                            freezeOnMovement = null;
                            level.tickRateManager().setFrozen(true);
                        }
                    });
        }
        var settings =
                new PocketSettings(
                        new ConfigStore(Path.of("unused-frozen-hitboxes.json"), ignored -> {}));
        settings.blockHitboxes.edit("true");
        var renderer = new BlockHitboxRenderer(settings, PocketClient.serverData());
        try {
            game.getServer()
                    .runOnServer(
                            server -> {
                                server.tickRateManager().setFrozen(true);
                                var level = server.overworld();
                                level.setBlock(
                                        BASE,
                                        Blocks.STICKY_PISTON
                                                .defaultBlockState()
                                                .setValue(
                                                        BlockStateProperties.FACING, Direction.UP),
                                        3);
                                level.setBlock(
                                        BASE.above(), Blocks.COMPOSTER.defaultBlockState(), 3);
                                freezeOnMovement = BASE.above(2);
                                level.setBlock(
                                        BASE.north(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
                                server.tickRateManager().setFrozen(false);
                            });
            game.getServer().runCommand("tp @a 8.5 5 10 0 0");
            context.waitFor(
                    client ->
                            freezeOnMovement == null
                                    && client.level.tickRateManager().isFrozen()
                                    && client.level.getBlockEntity(BASE.above(2))
                                            instanceof PistonMovingBlockEntity);
            // Enable after freezing: snapshots must still arrive without advancing the game.
            context.runOnClient(
                    client -> {
                        PocketClient.settings().blockHitboxes.edit("true");
                        PocketClient.settings().blockHitboxMode.edit("Nearby blocks");
                        PocketClient.settings().blockHitboxRadius.edit("8");
                        PocketClient.settings().blockHitboxLimit.edit("128");
                    });
            assertFrozen(context, game, renderer, settings, BASE.above(2), 0.5F);
            context.runOnClient(
                    client -> {
                        settings.blockHitboxMode.edit("Nearby blocks");
                        settings.blockHitboxRadius.edit("1");
                        Vec3 camera = Vec3.atCenterOf(BASE.above(2)).add(0, 0.75, 0);
                        renderer.tick(client, camera);
                        check(
                                renderer.targets().contains(BASE.above(2)),
                                "Nearby selection must measure the server's half-block position");
                        settings.blockHitboxMode.edit("Targeted block");
                    });

            game.getServer().runCommand("tick step 1");
            game.getServer()
                    .waitFor(
                            server ->
                                    server.overworld().getBlockEntity(BASE.above(2))
                                                    instanceof PistonMovingBlockEntity piston
                                            && piston.getProgress(1) == 1);
            assertFrozen(context, game, renderer, settings, BASE.above(2), 1);
            game.getServer().runCommand("tick step 1");
            context.waitFor(
                    client -> client.level.getBlockState(BASE.above(2)).is(Blocks.COMPOSTER));

            game.getServer()
                    .runOnServer(
                            server -> {
                                freezeOnMovement = BASE.above();
                                server.overworld()
                                        .setBlock(BASE.north(), Blocks.AIR.defaultBlockState(), 3);
                                server.tickRateManager().setFrozen(false);
                            });
            context.waitFor(
                    client ->
                            freezeOnMovement == null
                                    && client.level.tickRateManager().isFrozen()
                                    && client.level.getBlockEntity(BASE.above())
                                            instanceof PistonMovingBlockEntity);
            assertFrozen(context, game, renderer, settings, BASE.above(), 0.5F);
            assertFrozen(context, game, renderer, settings, BASE, 0.5F);
        } finally {
            freezeOnMovement = null;
            game.getServer()
                    .runOnServer(
                            server -> {
                                var level = server.overworld();
                                level.setBlock(BASE.north(), Blocks.AIR.defaultBlockState(), 3);
                                for (int y = 0; y <= 2; y++)
                                    level.setBlock(
                                            BASE.above(y), Blocks.AIR.defaultBlockState(), 3);
                                server.tickRateManager().setFrozen(false);
                            });
            context.runOnClient(
                    client -> {
                        PocketClient.settings().blockHitboxes.edit("false");
                        PocketClient.settings().blockHitboxMode.edit("Targeted block");
                        PocketClient.settings().blockHitboxRadius.edit("4");
                        PocketClient.settings().blockHitboxLimit.edit("32");
                    });
        }
    }

    private static void assertFrozen(
            ClientGameTestContext context,
            TestSingleplayerContext game,
            BlockHitboxRenderer renderer,
            PocketSettings settings,
            BlockPos pos,
            float progress) {
        List<AABB> expected =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    var level = server.overworld();
                                    var piston =
                                            (PistonMovingBlockEntity) level.getBlockEntity(pos);
                                    check(
                                            server.tickRateManager().isFrozen()
                                                    && piston.getProgress(1) == progress,
                                            "The server piston must be frozen at progress "
                                                    + progress);
                                    check(
                                            piston.getUpdateTag(level.registryAccess())
                                                            .getFloatOr("progress", -1)
                                                    == progress - 0.5F,
                                            "Vanilla serializes the previous tick's progress");
                                    // A frozen chunk load sends this same old progress. Sending it
                                    // after the freeze makes the lag deterministic on fast hosts.
                                    var packet = ClientboundBlockEntityDataPacket.create(piston);
                                    for (var player : level.players())
                                        player.connection.send(packet);
                                    return VoxelCells.boxes(piston.getCollisionShape(level, pos));
                                });
        game.getConnection().waitForClientboundPackets();
        context.waitFor(
                client -> {
                    renderer.tick(client);
                    return VoxelCells.boxes(renderer.shape(client, pos)).equals(expected);
                });
        context.runOnClient(
                client -> {
                    var piston = (PistonMovingBlockEntity) client.level.getBlockEntity(pos);
                    float clientProgress = piston.getProgress(1);
                    check(
                            clientProgress == progress - 0.5F,
                            "The real client piston must remain one tick behind this fixture");
                    var nativeCells = VoxelCells.boxes(piston.getCollisionShape(client.level, pos));
                    check(
                            !nativeCells.equals(expected),
                            "The regression must expose different server/client collision cells");
                    for (String collisionContext : List.of("Inspection", "Player")) {
                        settings.blockHitboxContext.edit(collisionContext);
                        check(
                                VoxelCells.boxes(renderer.shape(client, pos)).equals(expected),
                                "Both contexts must preserve the server's exact native collision cells");
                        assertDrawn(client, renderer, pos, expected);
                    }
                    check(
                            piston.getProgress(1) == clientProgress,
                            "Drawing hitboxes must never tick or mutate the real client piston");
                    var fallback = new BlockHitboxRenderer(settings);
                    fallback.tick(client);
                    check(
                            VoxelCells.boxes(fallback.shape(client, pos)).equals(nativeCells),
                            "Without server sync the overlay must retain native client collision queries");
                });
    }

    private static void assertDrawn(
            Minecraft client, BlockHitboxRenderer renderer, BlockPos pos, List<AABB> expected) {
        Vec3 feet = client.player.position();
        float yaw = client.player.getYRot(), pitch = client.player.getXRot();
        var hit = client.hitResult;
        try {
            Vec3 center = expected.getFirst().getCenter().add(pos.getX(), pos.getY(), pos.getZ());
            client.player.setPos(center.x, center.y - client.player.getEyeHeight(), center.z - 3);
            client.player.setYRot(0);
            client.player.setXRot(0);
            client.hitResult = new BlockHitResult(center, Direction.NORTH, pos, false);
            check(
                    pos.equals(renderer.target(client, 1)),
                    "Targeting must find the collision at its server position");
            var collector = new SimpleGizmoCollector();
            try (var ignored = Gizmos.withCollector(collector)) {
                renderer.draw(client, client.gameRenderer.mainCamera().position(), box -> true);
            }
            check(
                    collector.drainGizmos().stream()
                            .anyMatch(
                                    instance -> {
                                        var prepared = (PreparedGizmo) instance.gizmo();
                                        var gizmo =
                                                (InternalHitboxGizmo)
                                                        prepared.originals().getFirst();
                                        return gizmo.position.equals(pos)
                                                && gizmo.boxes.equals(expected);
                                    }),
                    "The submitted hitboxes must use the server's current piston progress at "
                            + pos);
        } finally {
            client.player.setPos(feet.x, feet.y, feet.z);
            client.player.setYRot(yaw);
            client.player.setXRot(pitch);
            client.hitResult = hit;
        }
    }
}
