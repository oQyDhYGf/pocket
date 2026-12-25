package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.client.data.EntityDataRegistry;
import io.github.oqydhygf.pocket.client.sync.ServerData;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.phys.Vec3;

/** Verifies the actual primitive groups rather than only checking setting metadata. */
@SuppressWarnings("UnstableApiUsage")
public final class RenderingOwnershipGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (var game = createWorld(context)) {
            prepareGround(game);
            game.getServer().runCommand("summon pig 0.5 5 5.5 {NoAI:1b,NoGravity:1b}");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client -> {
                        for (var entity : client.level.entitiesForRendering())
                            if (entity instanceof Pig) return true;
                        return false;
                    });
            context.runOnClient(
                    client -> {
                        var settings =
                                new PocketSettings(
                                        new ConfigStore(
                                                Path.of("unused-render-ownership.json"),
                                                ignored -> {}));
                        var ranges = new BlockRangeRegistry(settings);
                        var data = new EntityDataRegistry(settings);
                        var renderer =
                                new OverlayRenderer(settings, ranges, data, ServerData.INACTIVE);
                        settings.explosions.edit("true");
                        settings.explosionHold.edit("120");
                        settings.entityData.edit("true");
                        settings.entityTypes.edit("pig");
                        data.tick(client);
                        check(
                                !data.labels().isEmpty(),
                                "The fixture must contain entity data labels");
                        renderer.recordExplosion(
                                new ClientboundExplodePacket(
                                        new Vec3(0, 5, 15),
                                        2,
                                        0,
                                        Optional.empty(),
                                        ParticleTypes.EXPLOSION_EMITTER,
                                        SoundEvents.GENERIC_EXPLODE,
                                        WeightedList.of()));
                        var range =
                                BlockRangeRegistry.Range.sphere(
                                        "Range", new Vec3(0, 5, 5), ranges.hopperColor, 2);
                        for (int mask = 0; mask < 8; mask++) {
                            boolean rangeWalls = (mask & 1) != 0,
                                    explosionWalls = (mask & 2) != 0,
                                    entityWalls = (mask & 4) != 0;
                            settings.rangeThroughWalls.edit(Boolean.toString(rangeWalls));
                            settings.explosionThroughWalls.edit(Boolean.toString(explosionWalls));
                            settings.entityThroughWalls.edit(Boolean.toString(entityWalls));
                            assertVisibility(
                                    capture(() -> renderer.drawRange(range)), rangeWalls, "ranges");
                            assertVisibility(
                                    capture(() -> renderer.drawExplosions(Vec3.ZERO, 0)),
                                    explosionWalls,
                                    "explosion spheres and labels");
                            assertVisibility(
                                    capture(() -> renderer.drawEntities(client, Vec3.ZERO, 0)),
                                    entityWalls,
                                    "entity labels");
                        }
                        settings.rangeLabels.edit("false");
                        settings.explosionLabels.edit("true");
                        check(
                                !hasLabels(capture(() -> renderer.drawRange(range)))
                                        && hasLabels(
                                                capture(
                                                        () ->
                                                                renderer.drawExplosions(
                                                                        Vec3.ZERO, 0))),
                                "Disabling range labels must retain explosion labels");
                        settings.rangeLabels.edit("true");
                        settings.explosionLabels.edit("false");
                        check(
                                hasLabels(capture(() -> renderer.drawRange(range)))
                                        && !hasLabels(
                                                capture(
                                                        () ->
                                                                renderer.drawExplosions(
                                                                        Vec3.ZERO, 0))),
                                "Disabling explosion labels must retain range labels");
                        settings.rangeDistance.edit("4");
                        settings.explosionDistance.edit("64");
                        check(
                                !capture(() -> renderer.drawExplosions(Vec3.ZERO, 0)).isEmpty(),
                                "A short range limit must not hide distant explosions");
                        settings.rangeDistance.edit("64");
                        settings.explosionDistance.edit("4");
                        check(
                                capture(() -> renderer.drawExplosions(Vec3.ZERO, 0)).isEmpty(),
                                "Explosion distance must be controlled by its own limit");
                    });
        }
    }

    private static List<SimpleGizmoCollector.GizmoInstance> capture(Runnable action) {
        var collector = new SimpleGizmoCollector();
        try (var ignored = Gizmos.withCollector(collector)) {
            action.run();
        }
        return collector.drainGizmos();
    }

    private static void assertVisibility(
            List<SimpleGizmoCollector.GizmoInstance> gizmos, boolean expected, String feature) {
        check(
                !gizmos.isEmpty()
                        && gizmos.stream().allMatch(gizmo -> gizmo.isAlwaysOnTop() == expected),
                "Through-wall visibility must be independent for " + feature);
    }

    private static boolean hasLabels(List<SimpleGizmoCollector.GizmoInstance> gizmos) {
        return gizmos.stream().anyMatch(gizmo -> gizmo.gizmo() instanceof TextGizmo);
    }
}
