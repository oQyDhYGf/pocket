package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.createWorld;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.prepareGround;
import static io.github.oqydhygf.pocket.client.render.BlockRangeGameTest.checkSearchBoxes;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.visualization.ExpandedSearchBounds;
import io.github.oqydhygf.pocket.visualization.SectionMarkers;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gizmos.CuboidGizmo;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Exercise production range registration, selection, local-server values, and gizmo submission. */
@SuppressWarnings("UnstableApiUsage")
public final class MobRangeGameTest implements FabricClientGameTest {
    private static final List<String> TYPES =
            List.of(
                    "breeze",
                    "piglin",
                    "villager",
                    "shulker",
                    "skeleton",
                    "stray",
                    "bogged",
                    "parched",
                    "wither_skeleton",
                    "zombie",
                    "husk",
                    "drowned",
                    "zombie_villager",
                    "zombified_piglin",
                    "piglin_brute");

    @Override
    public void runTest(ClientGameTestContext context) {
        context.runOnClient(
                client -> PocketClient.settings().store.settings().forEach(Setting::reset));
        try (TestSingleplayerContext game = createWorld(context)) {
            prepareGround(game);
            game.getServer()
                    .runOnServer(
                            server ->
                                    server.overworld()
                                            .getGameRules()
                                            .set(GameRules.SPAWN_MOBS, false, server));
            for (int i = 0; i < TYPES.size(); i++)
                game.getServer()
                        .runCommand(
                                "summon minecraft:"
                                        + TYPES.get(i)
                                        + " "
                                        + ((i % 4) * 3 - 4)
                                        + " 5 "
                                        + (4 + (i / 4) * 3)
                                        + " {NoAI:1b,NoGravity:1b,Invulnerable:1b,PersistenceRequired:1b,Tags:[\"pocket_mob_range\"]}");
            Map<String, Integer> ids =
                    game.getServer()
                            .computeOnServer(
                                    server -> {
                                        Map<String, Integer> result = new HashMap<>();
                                        for (Entity entity : server.overworld().getAllEntities()) {
                                            if (!entity.entityTags().contains("pocket_mob_range"))
                                                continue;
                                            String name =
                                                    BuiltInRegistries.ENTITY_TYPE
                                                            .getKey(entity.getType())
                                                            .getPath();
                                            result.put(name, entity.getId());
                                            var follow =
                                                    ((LivingEntity) entity)
                                                            .getAttribute(Attributes.FOLLOW_RANGE);
                                            follow.removeModifiers();
                                            follow.setBaseValue(name.equals("breeze") ? 24 : 16);
                                        }
                                        return result;
                                    });
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            ids.values().stream()
                                    .allMatch(id -> client.level.getEntity(id) != null));
            context.runOnClient(
                    client -> {
                        var overlays = PocketClient.overlays();
                        overlays.tick(client);
                        check(
                                overlays.trackedEntityRanges().isEmpty(),
                                "Mob overlays must be disabled by default");
                        check(
                                overlays.mobRanges().definitions().size() == 16,
                                "All requested ranges must have separate controls");
                        PocketClient.settings().rangeLineThickness.edit("3");
                        for (var definition : overlays.mobRanges().definitions()) {
                            check(
                                    definition.enabled().section().equals("Entities")
                                            && !definition.enabled().subsection().isEmpty(),
                                    "Every mob range must be nested under Ranges / Entities");
                            definition.color().edit("#58AADD80");
                        }
                        verifyGeometry(client, ids);
                    });
            verifyVariants(context, ids);
            verifyIndependentRanges(context, ids);
            verifyMobSwitches(context, ids);
            verifyActualFollowRange(context, game, ids.get("breeze"));
            verifySubmission(context);
            context.runOnClient(
                    client -> {
                        PocketClient.overlays()
                                .mobRanges()
                                .definitions()
                                .forEach(definition -> definition.enabled().edit("false"));
                        // A single mob with several concentric ranges makes the screenshot
                        // readable.
                        enable("piglin.nearby", true);
                        enable("piglin.repellent", true);
                        enable("piglin.pickup", true);
                        PocketClient.overlays().tick(client);
                        if (!client.gui.hud.isHidden()) client.gui.hud.toggle();
                    });
            game.getConnection().waitForChunksRender();
            context.waitTicks(3);
            context.takeScreenshot("pocket-piglin-ranges");
            context.runOnClient(
                    client -> {
                        GameTestSupport.setRangeFaces(true);
                    });
            context.waitTicks(1);
            context.takeScreenshot("pocket-piglin-ranges-faces");
            context.runOnClient(
                    client -> {
                        GameTestSupport.setRangeFaces(false);
                    });
            screenshotReinforcements(context, game);
            verifySelectionLimits(context, game, ids);
        }
        context.runOnClient(
                client -> {
                    PocketClient.overlays().tick(client);
                    check(
                            PocketClient.overlays().trackedEntityRanges().isEmpty(),
                            "Disconnect must clear mob selections");
                });
    }

    private static void verifyGeometry(Minecraft client, Map<String, Integer> ids) {
        var overlays = PocketClient.overlays();
        for (var definition : overlays.mobRanges().definitions()) {
            String key = definition.enabled().key().substring("ranges.entities.".length());
            String type = key.substring(0, key.indexOf('.'));
            Entity entity = client.level.getEntity(ids.get(type));
            definition.enabled().edit("true");
            var ranges = overlays.mobRanges().ranges(entity, type.equals("breeze") ? 24 : 16);
            check(ranges.size() == 1, "Each range toggle must operate independently: " + key);
            var range = ranges.getFirst();
            switch (key) {
                case "breeze.nearby" -> checkBox(range, entity.getBoundingBox().inflate(24));
                case "piglin.nearby" -> checkBox(range, entity.getBoundingBox().inflate(16));
                case "piglin.items" -> checkBox(range, entity.getBoundingBox().inflate(32, 16, 32));
                case "piglin.pickup" -> checkBox(range, entity.getBoundingBox().inflate(1, 0, 1));
                case "piglin.throw" ->
                        checkBox(range, new AABB(entity.blockPosition()).inflate(4, 2, 4));
                case "piglin.repellent" ->
                        checkBox(range, new AABB(entity.blockPosition()).inflate(8, 4, 8));
                case "shulker.retaliation" ->
                        checkBox(
                                range,
                                AABB.unitCubeFromLowerCorner(entity.position())
                                        .inflate(16, 10, 16));
                case "shulker.duplication" -> checkBox(range, entity.getBoundingBox().inflate(8));
                case "breeze.attack", "piglin.follow", "skeleton.follow", "villager.follow" ->
                        check(range.radius() == 16, "Expected 16-block sphere: " + key);
                case "breeze.follow" ->
                        check(range.radius() == 24, "Breeze follow range must be 24");
                case "piglin.social" -> check(range.radius() == 8, "Piglin idle look must be 8");
                case "shulker.attack" -> check(range.radius() == 20, "Shulker attack must be 20");
                case "zombie.reinforcements" ->
                        check(
                                range.boxes().size() == 27,
                                "Reinforcements must include all zero-axis regions");
                default -> throw new AssertionError("Missing audited range: " + key);
            }
            boolean query =
                    List.of(
                                    "breeze.nearby",
                                    "piglin.nearby",
                                    "piglin.items",
                                    "piglin.pickup",
                                    "shulker.retaliation",
                                    "shulker.duplication")
                            .contains(key);
            check(
                    range.expandedSearch() == query
                            && definition.enabled().label().endsWith(" *") == query,
                    "Only vanilla entity-section queries qualify for the star and padding: " + key);
            for (boolean expanded : List.of(false, true)) {
                PocketClient.settings().expandedSearch.edit(Boolean.toString(expanded));
                var collector = new SimpleGizmoCollector();
                Vec3 interpolation = new Vec3(0.35, 0.2, -0.4);
                try (var ignored = Gizmos.withCollector(collector)) {
                    overlays.beginSectionFrame(
                            client.gameRenderer.mainCamera().position(), box -> true);
                    overlays.drawMobRange(range, interpolation);
                }
                var submitted = collector.drainGizmos();
                Vec3 translatedPosition = entity.position().add(interpolation);
                Vec3 translation =
                        range.blockAligned()
                                ? new Vec3(
                                        Math.floor(translatedPosition.x)
                                                - entity.blockPosition().getX(),
                                        Math.floor(translatedPosition.y)
                                                - entity.blockPosition().getY(),
                                        Math.floor(translatedPosition.z)
                                                - entity.blockPosition().getZ())
                                : interpolation;
                checkSearchBoxes(
                        submitted,
                        range.boxes().stream().map(box -> box.move(translation)).toList(),
                        range.boxes().stream().map(box -> range.color()).toList(),
                        expanded && query,
                        key);
                var gizmos =
                        submitted.stream().map(SimpleGizmoCollector.GizmoInstance::gizmo).toList();
                for (var sphere :
                        gizmos.stream()
                                .filter(WireSphereGizmo.class::isInstance)
                                .map(WireSphereGizmo.class::cast)
                                .toList())
                    check(
                            sphere.center().equals(entity.position().add(interpolation))
                                    && sphere.radius() == range.radius()
                                    && sphere.color() == 0x8058AADD
                                    && sphere.lineThickness() == 3F,
                            "Sphere must use interpolation, radius, alpha and thickness: " + key);
                var labels =
                        gizmos.stream()
                                .filter(TextGizmo.class::isInstance)
                                .map(TextGizmo.class::cast)
                                .toList();
                check(
                        labels.size() == 1
                                && !labels.getFirst()
                                        .text()
                                        .replace("blocks", "")
                                        .matches(".*[A-Za-z*].*"),
                        "Mob overlays must label only measurements, never behavior names or stars: "
                                + key);
            }
            definition.enabled().edit("false");
        }
    }

    private static void verifyVariants(ClientGameTestContext context, Map<String, Integer> ids) {
        context.runOnClient(
                client -> {
                    enable("skeleton.follow", true);
                    enable("zombie.reinforcements", true);
                    var overlays = PocketClient.overlays();
                    overlays.tick(client);
                    check(
                            overlays.trackedEntityRanges().size() == 10,
                            "One skeleton and one zombie control must cover all their variants");
                    for (String type : TYPES.subList(4, 14))
                        check(
                                overlays.mobRanges(client.level.getEntity(ids.get(type))).size()
                                        == 1,
                                "Missing variant: " + type);
                    enable("piglin.nearby", true);
                    check(
                            !overlays.mobRanges()
                                    .enabledFor(client.level.getEntity(ids.get("piglin_brute"))),
                            "Regular piglin behaviors must not be assigned to brutes");
                    enable("skeleton.follow", false);
                    enable("zombie.reinforcements", false);
                    enable("piglin.nearby", false);
                });
    }

    private static void verifyIndependentRanges(
            ClientGameTestContext context, Map<String, Integer> ids) {
        context.runOnClient(
                client -> {
                    var registry = PocketClient.overlays().mobRanges();
                    Entity breeze = client.level.getEntity(ids.get("breeze"));
                    var attackColor =
                            registry.definitions().stream()
                                    .filter(
                                            definition ->
                                                    definition
                                                            .enabled()
                                                            .key()
                                                            .equals(
                                                                    "ranges.entities.breeze.attack"))
                                    .findFirst()
                                    .orElseThrow()
                                    .color();
                    var followColor =
                            registry.definitions().stream()
                                    .filter(
                                            definition ->
                                                    definition
                                                            .enabled()
                                                            .key()
                                                            .equals(
                                                                    "ranges.entities.breeze.follow"))
                                    .findFirst()
                                    .orElseThrow()
                                    .color();
                    String originalAttack = attackColor.displayValue();
                    String originalFollow = followColor.displayValue();
                    attackColor.edit("#C0303080");
                    followColor.edit("#3050C080");
                    enable("breeze.attack", true);
                    enable("breeze.follow", true);
                    check(
                            registry.ranges(breeze, 24).size() == 2,
                            "Different sphere radii must remain independently visible");
                    var coincident = registry.ranges(breeze, 16);
                    check(
                            coincident.size() == 2
                                    && coincident.getFirst().radius() == 16
                                    && coincident.getLast().radius() == 16
                                    && coincident.getFirst().color() == attackColor.get()
                                    && coincident.getLast().color() == followColor.get(),
                            "Equal attack and follow spheres must both render with their own colors");
                    enable("breeze.attack", false);
                    var follow = registry.ranges(breeze, 16);
                    check(
                            follow.size() == 1 && follow.getFirst().color() == followColor.get(),
                            "An individually enabled coincident range must remain visible");
                    enable("breeze.nearby", true);
                    check(
                            registry.ranges(breeze, 24).size() == 2,
                            "Equal-numbered search boxes and distance spheres are distinct geometry");
                    enable("breeze.nearby", false);
                    enable("breeze.follow", false);
                    attackColor.edit(originalAttack);
                    followColor.edit(originalFollow);
                    Entity piglin = client.level.getEntity(ids.get("piglin"));
                    enable("piglin.social", true);
                    enable("piglin.follow", true);
                    check(
                            registry.ranges(piglin, 8).size() == 2
                                    && registry.ranges(piglin, 16).size() == 2,
                            "Idle and follow spheres must render independently even at equal radii");
                    enable("piglin.social", false);
                    enable("piglin.follow", false);
                });
    }

    private static void verifyMobSwitches(ClientGameTestContext context, Map<String, Integer> ids) {
        context.runOnClient(
                client -> {
                    var overlays = PocketClient.overlays();
                    var registry = overlays.mobRanges();
                    registry.definitions().forEach(definition -> definition.enabled().edit("true"));
                    check(
                            registry.mobToggles().size() == 6,
                            "Each mob family must have its own rendering switch");
                    for (var master : registry.mobToggles()) {
                        check(
                                master.get() && master.isSubsectionToggle(),
                                "Existing individual selections should render by default");
                        master.edit("false");
                        overlays.tick(client);
                        for (var definition : registry.definitions()) {
                            check(
                                    definition.enabled().get(),
                                    "A mob switch must preserve individual selections");
                            if (definition.mobEnabled() != master) continue;
                            for (int id : ids.values()) {
                                Entity entity = client.level.getEntity(id);
                                if (!definition.matches().test(entity)) continue;
                                check(
                                        !registry.enabledFor(entity)
                                                && registry.ranges(entity, 16).isEmpty()
                                                && !overlays.trackedEntityRanges().contains(entity),
                                        "Disabling a mob switch must hide all its variants, shapes, and measurements");
                            }
                        }
                        master.edit("true");
                    }
                    registry.mobToggles().forEach(master -> master.edit("false"));
                    var collector = new SimpleGizmoCollector();
                    try (var ignored = Gizmos.withCollector(collector)) {
                        overlays.beginSectionFrame(
                                client.gameRenderer.mainCamera().position(), box -> true);
                        overlays.drawEntities(
                                client, client.gameRenderer.mainCamera().position(), 1);
                    }
                    check(
                            collector.drainGizmos().isEmpty(),
                            "Turning mob rendering off must hide stale selected overlays immediately");
                    overlays.tick(client);
                    check(
                            overlays.trackedEntityRanges().isEmpty(),
                            "No mob selection should remain when all mob switches are off");
                    registry.mobToggles().forEach(master -> master.edit("true"));
                    registry.definitions()
                            .forEach(definition -> definition.enabled().edit("false"));
                });
    }

    private static void verifyActualFollowRange(
            ClientGameTestContext context, TestSingleplayerContext game, int breezeId) {
        context.runOnClient(client -> enable("breeze.follow", true));
        for (double follow : List.of(31.0, 19.0)) {
            game.getServer()
                    .runOnServer(
                            server ->
                                    ((LivingEntity) server.overworld().getEntity(breezeId))
                                            .getAttribute(Attributes.FOLLOW_RANGE)
                                            .setBaseValue(follow));
            context.waitFor(
                    client -> {
                        PocketClient.overlays().tick(client);
                        return PocketClient.overlays()
                                        .mobRanges(client.level.getEntity(breezeId))
                                        .getFirst()
                                        .radius()
                                == follow;
                    },
                    100);
        }
        context.runOnClient(client -> enable("breeze.follow", false));
    }

    private static void verifySubmission(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var overlays = PocketClient.overlays();
                    overlays.mobRanges()
                            .definitions()
                            .forEach(definition -> definition.enabled().edit("true"));
                    PocketClient.settings().expandedSearch.edit("true");
                    overlays.tick(client);
                    check(
                            overlays.trackedEntityRanges().size() == 14,
                            "All supported mob fixtures must be selected");
                    var expectedMarkers = new SectionMarkers();
                    var camera = client.gameRenderer.mainCamera().position();
                    expectedMarkers.reset(new AABB(camera, camera).inflate(64), box -> true);
                    var markerCount = new AtomicInteger();
                    overlays.trackedEntityRanges().stream()
                            .flatMap(entity -> overlays.mobRanges(entity).stream())
                            .filter(MobRangeRegistry.Range::expandedSearch)
                            .flatMap(range -> range.boxes().stream())
                            .forEach(
                                    box ->
                                            expectedMarkers.emit(
                                                    ExpandedSearchBounds.of(box),
                                                    marker -> markerCount.incrementAndGet()));
                    long subchunks = markerCount.get();
                    for (boolean labels : List.of(true, false)) {
                        PocketClient.settings().rangeLabels.edit(Boolean.toString(labels));
                        var collector = new SimpleGizmoCollector();
                        try (var ignored = Gizmos.withCollector(collector)) {
                            overlays.beginSectionFrame(
                                    client.gameRenderer.mainCamera().position(), box -> true);
                            overlays.drawEntities(
                                    client, client.gameRenderer.mainCamera().position(), 1);
                        }
                        var submitted = collector.drainGizmos();
                        check(
                                submitted.stream()
                                                .filter(
                                                        instance ->
                                                                instance.gizmo()
                                                                        instanceof CuboidGizmo)
                                                .count()
                                        == 149 + subchunks,
                                "Production rendering must submit every query, covered subchunk and reinforcement region");
                        check(
                                submitted.stream()
                                                .filter(
                                                        instance ->
                                                                instance.gizmo()
                                                                        instanceof WireSphereGizmo)
                                                .count()
                                        == 11,
                                "Production rendering must submit each enabled sphere, including skeleton variants");
                        check(
                                submitted.stream()
                                                .filter(
                                                        instance ->
                                                                instance.gizmo()
                                                                        instanceof TextGizmo)
                                                .count()
                                        == (labels ? 24 : 0),
                                "The global labels toggle must independently hide measurement text");
                    }
                    PocketClient.settings().rangeLabels.edit("true");
                });
    }

    private static void screenshotReinforcements(
            ClientGameTestContext context, TestSingleplayerContext game) {
        context.runOnClient(
                client -> {
                    var overlays = PocketClient.overlays();
                    overlays.mobRanges()
                            .definitions()
                            .forEach(
                                    definition -> {
                                        definition.enabled().edit("false");
                                        definition.color().reset();
                                    });
                    enable("zombie.reinforcements", true);
                    PocketClient.settings().itemLimit.edit("1");
                    PocketClient.settings().rangeDistance.edit("128");
                });
        game.getServer()
                .runOnServer(
                        server -> {
                            var player = server.getPlayerList().getPlayers().getFirst();
                            player.getAbilities().flying = true;
                            player.onUpdateAbilities();
                        });
        // Stay within the test world's small entity tracking distance.
        game.getServer().runCommand("tp @a 0 30 -20 0 35");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(
                client -> {
                    PocketClient.overlays().tick(client);
                    return client.gameRenderer.mainCamera().position().z < -15
                            && PocketClient.overlays().trackedEntityRanges().size() == 1;
                });
        game.getConnection().waitForChunksRender();
        context.waitTicks(3);
        context.takeScreenshot("pocket-zombie-reinforcement-regions");
        game.getServer().runCommand("tp @a 0 5 0 0 0");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> client.gameRenderer.mainCamera().position().z > -1);
        context.runOnClient(client -> PocketClient.settings().rangeDistance.edit("32"));
    }

    private static void verifySelectionLimits(
            ClientGameTestContext context, TestSingleplayerContext game, Map<String, Integer> ids) {
        context.runOnClient(
                client -> {
                    PocketClient.overlays()
                            .mobRanges()
                            .definitions()
                            .forEach(definition -> definition.enabled().edit("true"));
                    PocketClient.settings().itemLimit.edit("1");
                    PocketClient.overlays().tick(client);
                    check(
                            PocketClient.overlays().trackedEntityRanges().size() == 1,
                            "Limit counts mobs, not each of their ranges");
                });
        game.getServer()
                .runCommand(
                        "summon minecraft:item 0 5 0 {Item:{id:\"minecraft:stone\",count:1},PickupDelay:32767}");
        game.getConnection().waitForClientboundPackets();
        context.runOnClient(client -> PocketClient.settings().itemMerging.edit("true"));
        context.waitFor(
                client -> {
                    PocketClient.overlays().tick(client);
                    return PocketClient.overlays().trackedEntityRanges().size() == 1
                            && PocketClient.overlays().trackedEntityRanges().getFirst()
                                    instanceof ItemEntity;
                });
        context.runOnClient(
                client -> {
                    PocketClient.settings().itemMerging.edit("false");
                    PocketClient.settings().itemLimit.edit("128");
                    check(
                            PocketClient.settings().rangeDistance.edit("4"),
                            "Use the minimum allowed overlay distance");
                    PocketClient.overlays().tick(client);
                    check(
                            PocketClient.overlays().trackedEntityRanges().isEmpty(),
                            "Mobs must respect overlay distance");
                    PocketClient.settings().rangeDistance.edit("32");
                });
        game.getServer().runCommand("kill @e[type=minecraft:piglin]");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(
                client -> {
                    PocketClient.overlays().tick(client);
                    return client.level.getEntity(ids.get("piglin")) == null
                            && PocketClient.overlays().trackedEntityRanges().stream()
                                    .noneMatch(entity -> entity.getId() == ids.get("piglin"));
                });
    }

    private static void checkBox(MobRangeRegistry.Range range, AABB expected) {
        check(
                range.boxes().equals(List.of(expected)),
                "Range must match vanilla bounds: " + expected);
    }

    private static void enable(String suffix, boolean value) {
        PocketClient.settings().store.settings().stream()
                .filter(setting -> setting.key().equals("ranges.entities." + suffix))
                .findFirst()
                .orElseThrow()
                .edit(Boolean.toString(value));
    }
}
