package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.createWorld;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.prepareGround;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.setToggle;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.screen.ServerStatusGameTest;
import io.github.oqydhygf.pocket.visualization.ExplosionKind;
import io.github.oqydhygf.pocket.visualization.ExposureSamples;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.StreamSupport;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.UUIDUtil;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** The integrated server runs this mod, so singleplayer displays must use its exact state. */
@SuppressWarnings("UnstableApiUsage")
public final class ServerSyncGameTest implements FabricClientGameTest {
    private record Blast(AABB source, int samples, int exposed) {}

    private record LazyItem(UUID uuid, AABB box, int tickCount) {}

    private static final Map<Long, AABB> serverItemBoxes = new ConcurrentHashMap<>();
    private static volatile boolean recordItem;
    private static boolean listening;

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!listening) {
            listening = true;
            ServerTickEvents.END_SERVER_TICK.register(
                    server -> {
                        if (!recordItem) return;
                        for (Entity entity : server.overworld().getAllEntities())
                            if (entity instanceof ItemEntity)
                                serverItemBoxes.put(
                                        server.overworld().getGameTime(), entity.getBoundingBox());
                    });
        }
        ServerStatusGameTest.verify(context, "DISCONNECTED", "pocket-server-status-disconnected");
        try (TestSingleplayerContext game = createWorld(context)) {
            prepareGround(game);
            context.waitFor(client -> PocketClient.serverData().active(), 100);
            ServerStatusGameTest.verify(
                    context, "SINGLEPLAYER", "pocket-server-status-singleplayer");
            explosions(context, game);
            windChargeHints(context, game);
            tracker(context, game);
            lazyTracker(context, game);
            entityData(context, game);
        } finally {
            recordItem = false;
            serverItemBoxes.clear();
        }
    }

    private static void explosions(ClientGameTestContext context, TestSingleplayerContext game) {
        context.runOnClient(
                client -> {
                    var settings = PocketClient.settings();
                    settings.explosions.edit("true");
                    settings.explosionHold.edit("10");
                    settings.explosionFade.edit("0");
                    settings.explosionExposure.edit("true");
                    settings.exposureRays.edit("true");
                    settings.exposureTypes.edit("pig");
                });
        game.getServer().runCommand("summon minecraft:pig 3.5 5 4.5 {NoAI:1b}");
        game.getServer().runCommand("fill 2 5 3 2 5 6 minecraft:stone");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(4);
        // The creeper is never added to the world, so the client cannot have seen it.
        Blast blast =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    var level = server.overworld();
                                    var creeper =
                                            EntityTypes.CREEPER.create(
                                                    level, EntitySpawnReason.COMMAND);
                                    creeper.setPos(0.5, 5, 4.5);
                                    var pig =
                                            StreamSupport.stream(
                                                            level.getAllEntities().spliterator(),
                                                            false)
                                                    .filter(e -> e.getType() == EntityTypes.PIG)
                                                    .findFirst()
                                                    .orElseThrow();
                                    Vec3 center = creeper.position();
                                    int samples =
                                            ExposureSamples.points(
                                                            pig.getBoundingBox(),
                                                            ExposureSamples.MAX_POINTS)
                                                    .size();
                                    int exposed =
                                            Math.round(
                                                    ServerExplosion.getSeenPercent(center, pig)
                                                            * samples);
                                    AABB source = creeper.getBoundingBox();
                                    level.explode(
                                            creeper,
                                            center.x,
                                            center.y,
                                            center.z,
                                            3,
                                            Level.ExplosionInteraction.NONE);
                                    return new Blast(source, samples, exposed);
                                });
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> PocketClient.overlays().activeExplosionCount() > 0, 40);
        context.runOnClient(
                client -> {
                    var overlays = PocketClient.overlays();
                    var explosion = overlays.activeExplosions().getLast();
                    check(
                            explosion.kind() == ExplosionKind.CREEPER
                                    && blast.source().equals(explosion.sourceBox()),
                            "The server must name the source and its exact hitbox: " + explosion);
                    var snapshots = overlays.exposure().snapshots(explosion);
                    check(snapshots.size() == 1, "The server must sample the pig's exposure");
                    var samples = snapshots.getFirst().samples();
                    long exposed =
                            samples.stream().filter(ExplosionExposure.Sample::exposed).count();
                    check(
                            samples.size() == blast.samples() && exposed == blast.exposed(),
                            "Exposure must match vanilla's own getSeenPercent: "
                                    + exposed
                                    + "/"
                                    + samples.size()
                                    + " vs "
                                    + blast);
                });

        AABB charged =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    var level = server.overworld();
                                    var zombie =
                                            EntityTypes.ZOMBIE.create(
                                                    level, EntitySpawnReason.COMMAND);
                                    zombie.setPos(0.5, 5, 8.5);
                                    zombie.addEffect(
                                            new MobEffectInstance(MobEffects.WIND_CHARGED, 100));
                                    AABB box = zombie.getBoundingBox();
                                    MobEffects.WIND_CHARGED
                                            .value()
                                            .onMobRemoved(
                                                    level, zombie, 0, Entity.RemovalReason.KILLED);
                                    return box;
                                });
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> PocketClient.overlays().activeExplosionCount() > 1, 40);
        context.runOnClient(
                client -> {
                    var explosion = PocketClient.overlays().activeExplosions().getLast();
                    check(
                            explosion.kind() == ExplosionKind.WIND_CHARGED
                                    && charged.equals(explosion.sourceBox()),
                            "Wind-charged deaths must be reported regardless of their power: "
                                    + explosion);
                });
        game.getServer().runCommand("kill @e[type=!minecraft:player]");
        game.getServer().runCommand("fill 2 5 3 2 5 6 minecraft:air");
    }

    /** Wind charges stop on the face they hit but explode 0.25 out from it. */
    private static void windChargeHints(
            ClientGameTestContext context, TestSingleplayerContext game) {
        game.getServer().runCommand("fill 2 5 8 2 7 10 minecraft:stone");
        // Falling onto the ground's top face at y = 5, then flying into the wall's face at x = 2.
        expectWindChargeHint(
                context,
                game,
                "summon minecraft:wind_charge 0.5 7 6.5 {Motion:[0.0d,-0.6d,0.0d],acceleration_power:0.0d}",
                new Vec3(0.5, 5.25, 6.5));
        expectWindChargeHint(
                context,
                game,
                "summon minecraft:wind_charge 0.3 5.5 9.5 {Motion:[0.6d,0.0d,0.0d],acceleration_power:0.0d}",
                new Vec3(1.75, 5.5, 9.5));
        game.getServer().runCommand("fill 2 5 8 2 7 10 minecraft:air");
    }

    private static void expectWindChargeHint(
            ClientGameTestContext context,
            TestSingleplayerContext game,
            String summon,
            Vec3 center) {
        int before =
                context.computeOnClient(client -> PocketClient.overlays().activeExplosionCount());
        game.getServer().runCommand(summon);
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> PocketClient.overlays().activeExplosionCount() > before, 100);
        context.runOnClient(
                client -> {
                    var explosion = PocketClient.overlays().activeExplosions().getLast();
                    // Vanilla's wind charge box spans 0.15 below to 0.1625 above its origin.
                    double half = 0.3125 / 2;
                    AABB expected =
                            new AABB(
                                    center.x - half,
                                    center.y - 0.15,
                                    center.z - half,
                                    center.x + half,
                                    center.y + 0.1625,
                                    center.z + half);
                    AABB box = explosion.sourceBox();
                    check(
                            explosion.kind() == ExplosionKind.WIND_CHARGE
                                    && explosion.center().distanceTo(center) < 1.0E-6
                                    && box != null
                                    && Math.abs(box.minX - expected.minX) < 1.0E-6
                                    && Math.abs(box.minY - expected.minY) < 1.0E-6
                                    && Math.abs(box.minZ - expected.minZ) < 1.0E-6
                                    && Math.abs(box.maxX - expected.maxX) < 1.0E-6
                                    && Math.abs(box.maxY - expected.maxY) < 1.0E-6
                                    && Math.abs(box.maxZ - expected.maxZ) < 1.0E-6,
                            "The wind charge hint must sit on the explosion, clear of the face it hit: "
                                    + explosion);
                });
    }

    private static void tracker(ClientGameTestContext context, TestSingleplayerContext game) {
        context.runOnClient(
                client -> {
                    var settings = PocketClient.settings();
                    settings.entityTracker.edit("true");
                    settings.trackerTypes.edit("item");
                    settings.trackerHistoryTicks.edit("20");
                });
        // Earlier steps' killed mobs drop loot; only the fixture item may be tracked.
        game.getServer().runCommand("kill @e[type=minecraft:item]");
        game.getConnection().waitForClientboundPackets();
        serverItemBoxes.clear();
        recordItem = true;
        game.getServer()
                .runCommand(
                        "summon minecraft:item 0.5 7 4.5 {Item:{id:\"minecraft:stone\",count:1},NoGravity:1b,PickupDelay:32767,Motion:[0.35d,0.0d,0.0d]}");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(
                client ->
                        PocketClient.overlays().entityTracker().tracks().stream()
                                .anyMatch(track -> track.positions().size() >= 5),
                100);
        context.runOnClient(
                client -> {
                    var positions =
                            PocketClient.overlays().entityTracker().tracks().getFirst().positions();
                    check(
                            positions.stream().distinct().count() >= 5,
                            "The fixture item must move every tick: " + positions);
                    check(
                            serverItemBoxes.values().containsAll(positions),
                            "Every past hitbox must be one the server actually had: " + positions);
                    PocketClient.settings().trackerCurrentTick.edit("true");
                    var tracker = PocketClient.overlays().entityTracker();
                    tracker.tick(client);
                    var track = tracker.tracks().getFirst();
                    var current = track.positions();
                    check(
                            current.getLast()
                                            .equals(
                                                    PocketClient.serverData()
                                                            .snapshot(track.entity())
                                                            .box())
                                    && serverItemBoxes.values().containsAll(current),
                            "The current tick must use the server's actual hitbox alongside server history");
                    PocketClient.settings().trackerCurrentTick.edit("false");
                    tracker.tick(client);
                    check(
                            tracker.tracks()
                                    .getFirst()
                                    .positions()
                                    .equals(current.subList(0, current.size() - 1)),
                            "Disabling the current tick must remove only the current server box");
                });
        recordItem = false;
        context.runOnClient(client -> PocketClient.settings().entityTracker.edit("false"));
        game.getServer().runCommand("kill @e[type=!minecraft:player]");
    }

    private static void lazyTracker(ClientGameTestContext context, TestSingleplayerContext game) {
        int simulationDistance =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    int previous = server.getPlayerList().getSimulationDistance();
                                    server.getPlayerList().setSimulationDistance(2);
                                    return previous;
                                });
        try {
            context.runOnClient(
                    client -> {
                        var settings = PocketClient.settings();
                        settings.entityTracker.edit("true");
                        settings.trackerTypes.edit("item");
                        settings.trackerHistoryTicks.edit("5");
                        settings.trackerCurrentTick.edit("false");
                        settings.trackerDistance.edit("96");
                        settings.trackerLimit.edit("1");
                    });
            context.waitTicks(5);
            game.getServer()
                    .runCommand(
                            "summon minecraft:item 56.5 7 4.5 {Item:{id:\"minecraft:stone\",count:1},NoGravity:1b,PickupDelay:32767,Motion:[1.0d,0.0d,0.0d]}");
            game.getServer()
                    .runCommand(
                            "summon minecraft:item 72.5 7 4.5 {Item:{id:\"minecraft:stone\",count:1},NoGravity:1b,PickupDelay:32767}");
            LazyItem frozen =
                    game.getServer()
                            .computeOnServer(
                                    server -> {
                                        var level = server.overworld();
                                        var item =
                                                StreamSupport.stream(
                                                                level.getAllEntities()
                                                                        .spliterator(),
                                                                false)
                                                        .filter(
                                                                entity ->
                                                                        entity
                                                                                instanceof
                                                                                ItemEntity)
                                                        .min(
                                                                Comparator.comparingDouble(
                                                                        Entity::getX))
                                                        .orElseThrow();
                                        check(
                                                !level.isPositionEntityTicking(
                                                        item.blockPosition()),
                                                "The moving item must be in a loaded, non-entity-ticking chunk");
                                        return new LazyItem(
                                                item.getUUID(),
                                                item.getBoundingBox(),
                                                item.tickCount);
                                    });
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            PocketClient.overlays().entityTracker().tracks().stream()
                                    .anyMatch(
                                            track ->
                                                    track.entity().getUUID().equals(frozen.uuid())
                                                            && track.positions().size() >= 3),
                    100);
            context.waitTicks(40);
            context.runOnClient(
                    client -> {
                        var tracker = PocketClient.overlays().entityTracker();
                        check(
                                tracker.tracks().size() == 1
                                        && tracker.tracks()
                                                .getFirst()
                                                .entity()
                                                .getUUID()
                                                .equals(frozen.uuid()),
                                "Client motion must not let a farther entity take the frozen server item's tracker slot");
                        var track = tracker.tracks().getFirst();
                        Vec3 camera = client.gameRenderer.mainCamera().position();
                        check(
                                track.entity().distanceToSqr(camera) > 60 * 60,
                                "The client item must actually drift beyond the tracker distance");
                        PocketClient.settings().trackerDistance.edit("60");
                        tracker.tick(client);
                        check(
                                tracker.tracks().size() == 1
                                        && !tracker.tracks().getFirst().positions().isEmpty()
                                        && tracker.tracks().getFirst().positions().stream()
                                                .allMatch(frozen.box()::equals),
                                "The frozen server hitbox must keep receiving history after client bounds drift out of range");
                        var collector = new SimpleGizmoCollector();
                        try (var ignored = Gizmos.withCollector(collector)) {
                            tracker.draw(camera);
                        }
                        check(
                                collector.drainGizmos().stream()
                                        .anyMatch(
                                                instance ->
                                                        instance.gizmo() instanceof HistoryGizmo),
                                "Client drift must not cull the in-range server hitbox during drawing");
                        PocketClient.settings().trackerDistance.edit("1");
                        tracker.tick(client);
                        check(
                                tracker.tracks().isEmpty(),
                                "Server hitboxes must still respect the distance limit");
                    });
            game.getServer()
                    .runOnServer(
                            server -> {
                                var item = server.overworld().getEntity(frozen.uuid());
                                check(
                                        item != null
                                                && item.tickCount == frozen.tickCount()
                                                && item.getBoundingBox().equals(frozen.box())
                                                && item.getDeltaMovement().lengthSqr() > 0,
                                        "Tracking must not tick, move, or wake the lazy server item");
                            });
        } finally {
            context.runOnClient(client -> PocketClient.settings().entityTracker.edit("false"));
            game.getServer()
                    .runOnServer(
                            server ->
                                    server.getPlayerList()
                                            .setSimulationDistance(simulationDistance));
            game.getServer().runCommand("kill @e[type=minecraft:item]");
        }
    }

    private static void entityData(ClientGameTestContext context, TestSingleplayerContext game) {
        context.runOnClient(
                client -> {
                    var settings = PocketClient.settings();
                    settings.entityData.edit("true");
                    settings.entityTypes.edit("item,zombie");
                    settings.entityDistance.edit("64");
                });
        setToggle(context, "entities.fields.owner", true);
        String player =
                context.computeOnClient(
                        client -> {
                            int[] id = UUIDUtil.uuidToIntArray(client.player.getUUID());
                            return "[I;%d,%d,%d,%d]".formatted(id[0], id[1], id[2], id[3]);
                        });
        // Vanilla never sends an item's pickup owner, nor a mob's follow range, to clients.
        game.getServer()
                .runCommand(
                        "summon minecraft:item 0.5 5 6.5 {Item:{id:\"minecraft:stone\",count:1},PickupDelay:32767,Owner:"
                                + player
                                + "}");
        game.getServer().runCommand("summon minecraft:zombie 3.5 5 6.5 {NoAI:1b}");
        game.getServer()
                .runCommand(
                        "attribute @e[type=minecraft:zombie,limit=1] minecraft:follow_range base set 13.5");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(
                client -> {
                    boolean owner = false, followRange = false;
                    for (Entity entity : client.level.entitiesForRendering()) {
                        if (entity instanceof ItemEntity)
                            owner =
                                    PocketClient.entityData().lines(entity).stream()
                                            .anyMatch(
                                                    line ->
                                                            line.startsWith(
                                                                    "Owner: "
                                                                            + client.player
                                                                                    .getName()
                                                                                    .getString()));
                        if (entity.getType() == EntityTypes.ZOMBIE)
                            followRange =
                                    new MobFollowRanges(PocketClient.serverData()).get(entity)
                                            == 13.5;
                    }
                    return owner && followRange;
                },
                100);
    }
}
