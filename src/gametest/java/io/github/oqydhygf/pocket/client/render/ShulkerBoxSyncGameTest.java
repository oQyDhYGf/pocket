package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.encyclopedia.VoxelCells;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.config.Setting;
import java.nio.file.Path;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.phys.Vec3;

/** Vanilla sends opening events, not the server's current collision progress. */
@SuppressWarnings("UnstableApiUsage")
public final class ShulkerBoxSyncGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        context.runOnClient(
                client -> PocketClient.settings().store.settings().forEach(Setting::reset));
        try (var game = createWorld(context)) {
            prepareGround(game);
            var pos = new BlockPos(3, 5, 6);
            var state =
                    Blocks.SHULKER_BOX
                            .defaultBlockState()
                            .setValue(ShulkerBoxBlock.FACING, Direction.EAST);
            game.getServer()
                    .runOnServer(
                            server -> {
                                server.tickRateManager().setFrozen(true);
                                server.overworld().setBlock(pos, state, 3);
                            });
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client -> client.level.getBlockEntity(pos) instanceof ShulkerBoxBlockEntity);
            var settings =
                    new PocketSettings(
                            new ConfigStore(Path.of("unused-shulker-sync.json"), ignored -> {}));
            settings.blockHitboxes.edit("true");
            settings.blockHitboxMode.edit("Nearby blocks");
            settings.blockHitboxRadius.edit("4");
            settings.blockHitboxLimit.edit("1");
            var renderer = new BlockHitboxRenderer(settings, PocketClient.serverData());
            for (int open : List.of(1, 0)) {
                var expected =
                        game.getServer()
                                .computeOnServer(
                                        server -> {
                                            var level = server.overworld();
                                            var shulker =
                                                    (ShulkerBoxBlockEntity)
                                                            level.getBlockEntity(pos);
                                            shulker.triggerEvent(1, open);
                                            for (int tick = 0; tick < (open == 1 ? 3 : 2); tick++)
                                                ShulkerBoxBlockEntity.tick(
                                                        level, pos, state, shulker);
                                            return VoxelCells.boxes(
                                                    state.getCollisionShape(level, pos));
                                        });
                // Enable after freezing, with the client still closed and the server partly open.
                context.runOnClient(
                        client -> {
                            PocketClient.settings().blockHitboxes.edit("true");
                            PocketClient.settings().blockHitboxMode.edit("Nearby blocks");
                            check(
                                    PocketClient.settings().blockHitboxRadius.edit("8"),
                                    "The server shape query radius must include the fixture");
                        });
                context.waitFor(
                        client -> {
                            renderer.tick(client, Vec3.atCenterOf(pos));
                            return PocketClient.serverData().shulkerShape(client.level, pos) != null
                                    && VoxelCells.boxes(renderer.shape(client, pos))
                                            .equals(expected);
                        },
                        100);
                var stableShape =
                        context.computeOnClient(
                                client ->
                                        PocketClient.serverData().shulkerShape(client.level, pos));
                context.waitTicks(3);
                context.runOnClient(
                        client -> {
                            check(
                                    PocketClient.serverData().shulkerShape(client.level, pos)
                                            == stableShape,
                                    "Unchanged server reports must preserve cached shulker collision geometry");
                            var subject = (ShulkerBoxBlockEntity) client.level.getBlockEntity(pos);
                            var nativeCells =
                                    VoxelCells.boxes(state.getCollisionShape(client.level, pos));
                            check(
                                    subject.getProgress(1) == 0 && !nativeCells.equals(expected),
                                    "The fixture must have different client and server shulker progress");
                            for (String collisionContext : List.of("Inspection", "Player")) {
                                settings.blockHitboxContext.edit(collisionContext);
                                var collector = new SimpleGizmoCollector();
                                try (var ignored = Gizmos.withCollector(collector)) {
                                    renderer.draw(client, Vec3.atCenterOf(pos), box -> true);
                                }
                                var drawn =
                                        RenderTestSupport.logical(collector.drainGizmos()).stream()
                                                .map(SimpleGizmoCollector.GizmoInstance::gizmo)
                                                .filter(InternalHitboxGizmo.class::isInstance)
                                                .map(InternalHitboxGizmo.class::cast)
                                                .toList();
                                check(
                                        drawn.size() == 1
                                                && drawn.getFirst().position.equals(pos)
                                                && drawn.getFirst().boxes.equals(expected),
                                        "Both collision contexts must draw the server's frozen shulker bounds");
                            }
                            var fallback = new BlockHitboxRenderer(settings);
                            fallback.tick(client, Vec3.atCenterOf(pos));
                            check(
                                    VoxelCells.boxes(fallback.shape(client, pos))
                                            .equals(nativeCells),
                                    "Without server support, shulker shapes must use native client queries");
                            check(
                                    subject.getProgress(1) == 0,
                                    "Drawing must never advance client animation");
                        });
            }
            context.runOnClient(
                    client -> {
                        client.level.setBlock(
                                pos, state.setValue(ShulkerBoxBlock.FACING, Direction.WEST), 3);
                        check(
                                PocketClient.serverData().shulkerShape(client.level, pos) == null,
                                "A changed block state must invalidate the server shape immediately");
                        client.level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                        client.level.setBlock(pos, state, 3);
                        check(
                                PocketClient.serverData().shulkerShape(client.level, pos) == null,
                                "A replaced block entity must not inherit an old server shape");
                    });
        }
    }
}
