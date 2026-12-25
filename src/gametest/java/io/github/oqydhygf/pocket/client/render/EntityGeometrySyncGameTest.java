package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.data.EntityDataRegistry;
import io.github.oqydhygf.pocket.client.sync.ServerData;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.visualization.ExposureSamples;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.CuboidGizmo;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.PointGizmo;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.vehicle.minecart.MinecartHopper;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Diverge client state before enabling each feature, then inspect production geometry. */
@SuppressWarnings("UnstableApiUsage")
public final class EntityGeometrySyncGameTest implements FabricClientGameTest {
    private record Fixture(int id, Vec3 position, AABB box, AABB suction) {}

    @Override
    public void runTest(ClientGameTestContext context) {
        context.runOnClient(
                client -> PocketClient.settings().store.settings().forEach(Setting::reset));
        try (var game = createWorld(context)) {
            prepareGround(game);
            String flags = "NoGravity:1b,NoAI:1b,Invulnerable:1b,PersistenceRequired:1b";
            for (String type : List.of("hopper_minecart", "piglin", "shulker", "zombie", "breeze"))
                game.getServer()
                        .runCommand(
                                "summon minecraft:"
                                        + type
                                        + " -3.5 7 6.5 {"
                                        + flags
                                        + ",Tags:[\""
                                        + type
                                        + "\"]}");
            for (String name : List.of("near", "far"))
                game.getServer()
                        .runCommand(
                                "summon minecraft:item "
                                        + (name.equals("near") ? "1.5" : "12.5")
                                        + " 7 6.5 {NoGravity:1b,PickupDelay:32767,Item:{id:\"minecraft:stone\",count:1},Tags:[\""
                                        + name
                                        + "\"]}");
            game.getServer().runCommand("tick freeze");
            var fixtures =
                    game.getServer()
                            .computeOnServer(
                                    server -> {
                                        Map<String, Fixture> result = new LinkedHashMap<>();
                                        for (var entity : server.overworld().getAllEntities()) {
                                            if (entity.entityTags().isEmpty()) continue;
                                            if (entity instanceof LivingEntity living)
                                                living.getAttribute(Attributes.FOLLOW_RANGE)
                                                        .setBaseValue(13.25);
                                            AABB suction =
                                                    entity instanceof MinecartHopper hopper
                                                            ? hopper.getSuckAabb()
                                                                    .move(
                                                                            hopper.getLevelX()
                                                                                    - 0.5,
                                                                            hopper.getLevelY()
                                                                                    - 0.5,
                                                                            hopper.getLevelZ()
                                                                                    - 0.5)
                                                            : null;
                                            result.put(
                                                    entity.entityTags().iterator().next(),
                                                    new Fixture(
                                                            entity.getId(),
                                                            entity.position(),
                                                            entity.getBoundingBox(),
                                                            suction));
                                        }
                                        return result;
                                    });
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            fixtures.values().stream()
                                    .allMatch(f -> client.level.getEntity(f.id()) != null));
            context.runOnClient(
                    client -> {
                        int offset = 0;
                        for (var entry : fixtures.entrySet()) {
                            var entity = client.level.getEntity(entry.getValue().id());
                            entity.setPos(
                                    entry.getKey().equals("far")
                                            ? new Vec3(0.5, 5, 1)
                                            : new Vec3(80 + offset++, 20, 80));
                            entity.setBoundingBox(entity.getBoundingBox().inflate(3, 2, 1));
                            entity.xo = entity.getX() - 5;
                            entity.yo = entity.getY() - 2;
                            entity.zo = entity.getZ() - 3;
                        }
                        PocketClient.settings().rangeDistance.edit("32");
                        PocketClient.settings().expandedSearch.edit("false");
                    });
            hopper(context, fixtures.get("hopper_minecart"));
            items(context, fixtures.get("near"), fixtures.get("far"));
            tracker(context, fixtures.get("near"), fixtures.get("far"));
            mobs(context, fixtures);
            labels(context, fixtures.get("near"), fixtures.get("far"));
            exposure(context, fixtures.get("near"), fixtures.get("far"));
            game.getServer()
                    .runOnServer(
                            server -> {
                                for (var fixture : fixtures.values()) {
                                    var entity = server.overworld().getEntity(fixture.id());
                                    check(
                                            entity.position().equals(fixture.position())
                                                    && entity.getBoundingBox()
                                                            .equals(fixture.box()),
                                            "Inspection must never move or resize the server entity");
                                }
                            });
        }
    }

    private static void hopper(ClientGameTestContext context, Fixture fixture) {
        setToggle(context, "blocks.hopperMinecarts", true);
        await(context, fixture);
        context.runOnClient(
                client -> {
                    var overlays = PocketClient.overlays();
                    check(
                            overlays.trackedEntityRanges().size() == 1,
                            "Hopper ranges alone must request server geometry even after client drift");
                    for (float partial : List.of(0.0F, 0.4F, 1.0F)) {
                        var submitted = draw(partial);
                        check(
                                boxes(submitted)
                                        .equals(
                                                List.of(
                                                        fixture.suction(),
                                                        fixture.box().inflate(0.25, 0, 0.25))),
                                "Both hopper pickup boxes must use the server state without client interpolation");
                        check(
                                text(submitted)
                                        .getFirst()
                                        .pos()
                                        .equals(fixture.position().add(0, 1.3, 0)),
                                "Hopper range labels must stay at the server position");
                    }
                    // The same drawing path must still estimate ranges on an unmodded server.
                    var settings =
                            new PocketSettings(
                                    new ConfigStore(
                                            Path.of("unused-geometry-fallback.json"),
                                            ignored -> {}));
                    var ranges = new BlockRangeRegistry(settings);
                    ranges.hopperMinecarts.edit("true");
                    settings.rangeDistance.edit("128");
                    settings.expandedSearch.edit("false");
                    var renderer =
                            new OverlayRenderer(
                                    settings,
                                    ranges,
                                    new EntityDataRegistry(settings),
                                    ServerData.INACTIVE);
                    renderer.tick(client);
                    var hopper = (MinecartHopper) client.level.getEntity(fixture.id());
                    var collector = new SimpleGizmoCollector();
                    try (var ignored = Gizmos.withCollector(collector)) {
                        renderer.drawEntities(
                                client, client.gameRenderer.mainCamera().position(), 0.4F);
                    }
                    Vec3 interpolation = hopper.getPosition(0.4F).subtract(hopper.position());
                    check(
                            boxes(collector.drainGizmos())
                                    .equals(
                                            List.of(
                                                    hopper.getSuckAabb()
                                                            .move(
                                                                    hopper.getLevelX() - 0.5,
                                                                    hopper.getLevelY() - 0.5,
                                                                    hopper.getLevelZ() - 0.5)
                                                            .move(interpolation),
                                                    hopper.getBoundingBox()
                                                            .inflate(0.25, 0, 0.25)
                                                            .move(interpolation))),
                            "Client-only hopper estimates must retain model interpolation");
                });
        setToggle(context, "blocks.hopperMinecarts", false);
    }

    private static void items(ClientGameTestContext context, Fixture near, Fixture far) {
        context.runOnClient(
                client -> {
                    PocketClient.settings().itemMerging.edit("true");
                    PocketClient.settings().itemLimit.edit("1");
                });
        await(context, near, far);
        context.runOnClient(
                client -> {
                    var overlays = PocketClient.overlays();
                    check(
                            overlays.trackedEntityRanges().getFirst().getId() == near.id(),
                            "Server distances must choose the nearest item despite reversed client distances");
                    check(
                            boxes(draw(0.4F)).equals(List.of(near.box().inflate(0.5, 0, 0.5))),
                            "Item merging must use the server box without client interpolation");
                    PocketClient.settings().rangeDistance.edit("4");
                    overlays.tick(client);
                    check(
                            overlays.trackedEntityRanges().isEmpty(),
                            "Server ranges must still obey the distance limit");
                    PocketClient.settings().rangeDistance.edit("32");
                    PocketClient.settings().itemMerging.edit("false");
                    PocketClient.settings().itemLimit.edit("128");
                });
    }

    private static void mobs(ClientGameTestContext context, Map<String, Fixture> fixtures) {
        context.runOnClient(
                client ->
                        PocketClient.overlays()
                                .mobRanges()
                                .definitions()
                                .forEach(d -> d.enabled().edit("true")));
        await(
                context,
                fixtures.get("piglin"),
                fixtures.get("shulker"),
                fixtures.get("zombie"),
                fixtures.get("breeze"));
        context.runOnClient(
                client -> {
                    var overlays = PocketClient.overlays();
                    List<AABB> expectedBoxes = new ArrayList<>();
                    for (var definition : overlays.mobRanges().definitions()) {
                        String key =
                                definition.enabled().key().substring("ranges.entities.".length());
                        Fixture fixture = fixtures.get(key.substring(0, key.indexOf('.')));
                        if (fixture == null) continue;
                        var entity = client.level.getEntity(fixture.id());
                        var range =
                                definition
                                        .range()
                                        .apply(
                                                entity,
                                                new MobFollowRanges(PocketClient.serverData())
                                                        .get(entity));
                        check(
                                range.origin().equals(fixture.position()),
                                "Every mob range origin must use server coordinates: " + key);
                        List<AABB> expected =
                                switch (key) {
                                    case "breeze.nearby", "piglin.nearby" ->
                                            List.of(fixture.box().inflate(13.25));
                                    case "piglin.items" ->
                                            List.of(fixture.box().inflate(32, 16, 32));
                                    case "piglin.pickup" -> List.of(fixture.box().inflate(1, 0, 1));
                                    case "piglin.throw" ->
                                            List.of(
                                                    new AABB(
                                                                    BlockPos.containing(
                                                                            fixture.position()))
                                                            .inflate(4, 2, 4));
                                    case "piglin.repellent" ->
                                            List.of(
                                                    new AABB(
                                                                    BlockPos.containing(
                                                                            fixture.position()))
                                                            .inflate(8, 4, 8));
                                    case "shulker.retaliation" ->
                                            List.of(
                                                    AABB.unitCubeFromLowerCorner(fixture.position())
                                                            .inflate(13.25, 10, 13.25));
                                    case "shulker.duplication" -> List.of(fixture.box().inflate(8));
                                    case "zombie.reinforcements" ->
                                            ReinforcementBounds.of(fixture.position());
                                    default -> List.of();
                                };
                        check(
                                range.boxes().equals(expected),
                                "Mob bounds and block candidates must use server geometry: " + key);
                        if (key.endsWith(".follow"))
                            check(
                                    range.radius() == 13.25,
                                    "Follow spheres must retain the server attribute");
                        expectedBoxes.addAll(expected);
                    }
                    var submitted = draw(0.4F);
                    check(
                            boxes(submitted).size() == expectedBoxes.size()
                                    && boxes(submitted).containsAll(expectedBoxes),
                            "Drawing must not translate server mob queries toward the client model");
                    check(
                            submitted.stream()
                                    .filter(g -> g.gizmo() instanceof WireSphereGizmo)
                                    .allMatch(
                                            g ->
                                                    fixtures.values().stream()
                                                            .anyMatch(
                                                                    f ->
                                                                            f.position()
                                                                                    .equals(
                                                                                            ((WireSphereGizmo)
                                                                                                            g
                                                                                                                    .gizmo())
                                                                                                    .center()))),
                            "Rendered mob spheres must stay at the server position");
                    overlays.mobRanges().definitions().forEach(d -> d.enabled().edit("false"));
                });
    }

    private static void tracker(ClientGameTestContext context, Fixture near, Fixture far) {
        context.waitFor(
                client ->
                        PocketClient.serverData().snapshot(client.level.getEntity(near.id()))
                                == null);
        context.runOnClient(
                client -> {
                    var settings = PocketClient.settings();
                    settings.entityTracker.edit("true");
                    settings.trackerTypes.edit("item");
                    settings.trackerDistance.edit("32");
                    settings.trackerLimit.edit("1");
                    settings.trackerHistoryTicks.edit("0");
                    settings.trackerCurrentTick.edit("true");
                });
        context.waitFor(
                client -> {
                    if (PocketClient.serverData().snapshot(client.level.getEntity(near.id()))
                                    == null
                            || PocketClient.serverData().snapshot(client.level.getEntity(far.id()))
                                    == null) return false;
                    PocketClient.overlays().tick(client);
                    return true;
                });
        context.runOnClient(
                client -> {
                    var tracks = PocketClient.overlays().entityTracker().tracks();
                    check(
                            tracks.size() == 1
                                    && tracks.getFirst().entity().getId() == near.id()
                                    && tracks.getFirst().positions().equals(List.of(near.box())),
                            "A tracker enabled after client drift must discover and select the nearest server box");
                    PocketClient.settings().entityTracker.edit("false");
                });
    }

    private static void labels(ClientGameTestContext context, Fixture near, Fixture far) {
        context.runOnClient(
                client -> {
                    var settings = PocketClient.settings();
                    settings.entityData.edit("true");
                    settings.entityTypes.edit("item");
                    settings.entityDistance.edit("32");
                    settings.entityLimit.edit("1");
                    settings.store.settings().stream()
                            .filter(s -> s.key().startsWith("entities.fields."))
                            .forEach(
                                    s ->
                                            s.edit(
                                                    Boolean.toString(
                                                            s.key()
                                                                    .equals(
                                                                            "entities.fields.pos"))));
                });
        await(context, near, far);
        context.waitTicks(3);
        context.runOnClient(
                client -> {
                    var labels = PocketClient.entityData().labels();
                    check(
                            PocketClient.serverData()
                                            .drainBoxes(client.level.getEntity(near.id()))
                                            .isEmpty()
                                    && PocketClient.serverData()
                                            .drainBoxes(client.level.getEntity(far.id()))
                                            .isEmpty(),
                            "Detail-only subscriptions must discard tracker history queues, including when switching from tracking to labels");
                    check(
                            labels.size() == 1 && labels.getFirst().entity().getId() == near.id(),
                            "Label limits must select the server's nearest entity");
                    Vec3 expected =
                            new Vec3(near.position().x, near.box().maxY + 0.35, near.position().z);
                    var submitted = text(draw(0.4F));
                    check(
                            submitted.size() == 1
                                    && submitted.getFirst().pos().distanceToSqr(expected) < 1e-12,
                            "Server data labels must be drawn above the server hitbox");
                    check(
                            submitted
                                    .getFirst()
                                    .text()
                                    .equals(
                                            "Pos: %.3f, %.3f, %.3f"
                                                    .formatted(
                                                            near.position().x,
                                                            near.position().y,
                                                            near.position().z)),
                            "Position text must retain the exact server value");
                    PocketClient.settings().entityData.edit("false");
                });
        context.waitFor(
                client ->
                        PocketClient.serverData().snapshot(client.level.getEntity(near.id()))
                                == null);
    }

    private static void exposure(ClientGameTestContext context, Fixture near, Fixture far) {
        context.runOnClient(
                client -> {
                    var settings = PocketClient.settings();
                    settings.explosionExposure.edit("true");
                    settings.exposureRays.edit("false");
                    settings.exposureTypes.edit("item");
                    settings.exposureDistance.edit("32");
                    settings.exposureEntityLimit.edit("1");
                });
        await(context, near, far);
        context.runOnClient(
                client -> {
                    var exposure = PocketClient.overlays().exposure();
                    var target = exposure.targets().getFirst();
                    var points = ExposureSamples.points(near.box(), ExposureSamples.MAX_POINTS);
                    check(
                            target.entity().getId() == near.id()
                                    && target.position().equals(near.position())
                                    && target.points().equals(points),
                            "Live exposure grids must select and sample the server hitbox");
                    var collector = new SimpleGizmoCollector();
                    try (var ignored = Gizmos.withCollector(collector)) {
                        exposure.drawPoints(client.gameRenderer.mainCamera().position(), 0.4F);
                    }
                    check(
                            collector.drainGizmos().stream()
                                    .map(g -> ((PointGizmo) g.gizmo()).pos())
                                    .toList()
                                    .equals(points),
                            "Live server exposure points must not follow client interpolation");
                });
    }

    private static void await(ClientGameTestContext context, Fixture... fixtures) {
        context.waitFor(
                client -> {
                    for (var fixture : fixtures) {
                        var details =
                                PocketClient.serverData()
                                        .details(client.level.getEntity(fixture.id()));
                        if (details == null || !details.position().equals(fixture.position()))
                            return false;
                    }
                    PocketClient.overlays().tick(client);
                    PocketClient.entityData().tick(client);
                    return true;
                },
                100);
    }

    private static List<SimpleGizmoCollector.GizmoInstance> draw(float partial) {
        var collector = new SimpleGizmoCollector();
        try (var ignored = Gizmos.withCollector(collector)) {
            var client = Minecraft.getInstance();
            PocketClient.overlays()
                    .drawEntities(client, client.gameRenderer.mainCamera().position(), partial);
        }
        return collector.drainGizmos();
    }

    private static List<AABB> boxes(List<SimpleGizmoCollector.GizmoInstance> submitted) {
        return submitted.stream()
                .map(SimpleGizmoCollector.GizmoInstance::gizmo)
                .filter(CuboidGizmo.class::isInstance)
                .map(CuboidGizmo.class::cast)
                .map(CuboidGizmo::aabb)
                .toList();
    }

    private static List<TextGizmo> text(List<SimpleGizmoCollector.GizmoInstance> submitted) {
        return submitted.stream()
                .map(SimpleGizmoCollector.GizmoInstance::gizmo)
                .filter(TextGizmo.class::isInstance)
                .map(TextGizmo.class::cast)
                .toList();
    }
}
