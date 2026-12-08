package io.github.oqydhygf.pocket.client.data;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.client.gametest.TestProbe;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.data.EntityOwnerData;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.equine.Horse;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.projectile.EvokerFangs;
import net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.WindCharge;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

@SuppressWarnings("UnstableApiUsage")
public final class EntityDataGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (TestSingleplayerContext game = GameTestSupport.createWorld(context)) {
            run(context, game);
            GameTestSupport.prepareGround(game);
            testBoundedSampling(context, game);
            game.getServer()
                    .runCommand(
                            "summon minecraft:item 1 5 5 {Item:{id:\"minecraft:stone\",count:8}}");
            game.getServer().runCommand("summon minecraft:armor_stand 0 5 2 {NoGravity:1b}");
            game.getServer()
                    .runOnServer(
                            server -> {
                                var wolf = new Wolf(EntityTypes.WOLF, server.overworld());
                                wolf.setPos(-2, 5, 8);
                                wolf.setNoAi(true);
                                wolf.setTame(true, false);
                                wolf.setOwnerReference(
                                        EntityReference.of(
                                                server.getPlayerList().getPlayers().getFirst()));
                                server.overworld().addFreshEntity(wolf);
                            });
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            StreamSupport.stream(
                                            client.level.entitiesForRendering().spliterator(),
                                            false)
                                    .anyMatch(ItemEntity.class::isInstance));
            context.runOnClient(
                    client -> {
                        PocketClient.settings().entityData.edit("true");
                        PocketClient.settings().entityTypes.edit("item,armor_stand,wolf");
                        PocketClient.settings().store.settings().stream()
                                .filter(
                                        setting ->
                                                setting.key().equals("entities.fields.uuid")
                                                        || setting.key()
                                                                .equals("entities.fields.owner"))
                                .forEach(setting -> setting.edit("true"));
                        verifyItemLabels(client.level.entitiesForRendering());
                        if (!client.gui.hud.isHidden()) client.gui.hud.toggle();
                    });
            // Frame every field at the original world-space scale.
            game.getServer().runCommand("tp @a 0 5 -6 0 0");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(client -> client.player.getZ() < -5);
            game.getConnection().waitForChunksRender();
            context.waitFor(
                    client ->
                            PocketClient.entityData().labels().size() >= 3
                                    && PocketClient.entityData().labels().stream()
                                            .anyMatch(
                                                    label -> label.entity() instanceof ItemEntity));
            context.waitTicks(2);
            context.takeScreenshot("pocket-entity-data");
        }
    }

    static void run(ClientGameTestContext context, TestSingleplayerContext game) {
        context.runOnClient(
                client -> {
                    PocketSettings settings =
                            new PocketSettings(
                                    new ConfigStore(
                                            Path.of("unused-owner-test.json"), message -> {}));
                    EntityDataRegistry registry = new EntityDataRegistry(settings);
                    settings.store.settings().stream()
                            .filter(
                                    setting ->
                                            setting.key().equals("entities.fields.uuid")
                                                    || setting.key()
                                                            .equals("entities.fields.owner"))
                            .forEach(setting -> setting.edit("true"));
                    var player = client.player;
                    String fullOwner =
                            "Owner: "
                                    + player.getDisplayName().getString()
                                    + " ("
                                    + player.getUUID()
                                    + ")";
                    Wolf wolf = new Wolf(EntityTypes.WOLF, client.level);
                    check(
                            registry.lines(wolf).stream()
                                    .noneMatch(line -> line.startsWith("Owner:")),
                            "Unowned pets must omit owner data");
                    wolf.setOwnerReference(EntityReference.of(player));
                    check(
                            registry.lines(wolf).contains(fullOwner),
                            "Pets must show their owner's name and UUID");
                    WindCharge charge = new WindCharge(EntityTypes.WIND_CHARGE, client.level);
                    charge.setOwner(player);
                    check(
                            registry.lines(charge).contains(fullOwner),
                            "Projectiles must expose their shooter through TraceableEntity");
                    ItemEntity item =
                            new ItemEntity(client.level, 0, 0, 0, new ItemStack(Items.STONE));
                    item.setThrower(player);
                    check(
                            registry.lines(item).stream()
                                    .noneMatch(line -> line.startsWith("Owner:")),
                            "A dropped item's thrower must not be mistaken for its pickup owner");
                    item.setTarget(player.getUUID());
                    check(
                            registry.lines(item).contains(fullOwner),
                            "Dropped items must expose their actual pickup owner");
                    check(
                            registry.lines(player).stream()
                                    .noneMatch(line -> line.startsWith("Owner:")),
                            "Entities without ownership must omit owner data");
                    UUID absent = UUID.fromString("12345678-1234-5678-9abc-def012345678");
                    wolf.setOwnerReference(EntityReference.of(absent));
                    check(
                            registry.lines(wolf).contains("Owner: " + absent),
                            "An unloaded owner must still show the stored UUID");
                    check(
                            registry.lines(wolf).contains("UUID: " + wolf.getUUID()),
                            "UUIDs must remain full by default");
                    settings.shortUuid.edit("true");
                    check(
                            registry.lines(wolf).contains("Owner: 12345678"),
                            "Owner UUIDs must respect the shortened display");
                    check(
                            registry.lines(wolf)
                                    .contains("UUID: " + wolf.getUUID().toString().substring(0, 8)),
                            "Short UUIDs must show the first eight characters");
                    check(
                            registry.lines(charge)
                                    .contains(
                                            "Owner: "
                                                    + player.getDisplayName().getString()
                                                    + " ("
                                                    + player.getUUID().toString().substring(0, 8)
                                                    + ")"),
                            "Resolved owner UUIDs must also shorten");
                    settings.shortUuid.edit("false");
                    check(
                            registry.lines(charge).contains(fullOwner),
                            "Switching back must restore the complete owner UUID");
                    Wolf formerOwner = new Wolf(EntityTypes.WOLF, client.level);
                    charge.setOwner(formerOwner);
                    item.setTarget(formerOwner.getUUID());
                    var cloud = new AreaEffectCloud(EntityTypes.AREA_EFFECT_CLOUD, client.level);
                    cloud.setOwner(formerOwner);
                    var fangs = new EvokerFangs(EntityTypes.EVOKER_FANGS, client.level);
                    fangs.setOwner(formerOwner);
                    var tnt = new PrimedTnt(client.level, 0, 0, 0, formerOwner);
                    formerOwner.discard();
                    for (var entity : List.of(charge, item, cloud, fangs, tnt)) {
                        check(
                                registry.lines(entity).contains("Owner: " + formerOwner.getUUID()),
                                "Traceable entities must retain client-known owner UUIDs after unloading: "
                                        + entity.getType());
                    }
                });
        ownerOnlySelection(context, game);
        ownersOnlyForOperators(context, game);
        liveChanges(context, game);
    }

    /** Owners vanilla never sends go only to operators; client-known owners stay visible. */
    private static void ownersOnlyForOperators(
            ClientGameTestContext context, TestSingleplayerContext game) {
        int[] ids =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    var level = server.overworld();
                                    var player = server.getPlayerList().getPlayers().getFirst();
                                    check(
                                            !player.permissions()
                                                    .hasPermission(
                                                            net.minecraft.server.permissions
                                                                    .Permissions
                                                                    .COMMANDS_GAMEMASTER),
                                            "The guest fixture needs a player without operator permission");
                                    var wolf = new Wolf(EntityTypes.WOLF, level);
                                    wolf.setPos(player.getX() + 2, player.getY(), player.getZ());
                                    wolf.setNoAi(true);
                                    wolf.setNoGravity(true);
                                    wolf.setTame(true, false);
                                    wolf.setOwnerReference(EntityReference.of(player));
                                    var item =
                                            new ItemEntity(
                                                    level,
                                                    player.getX() + 3,
                                                    player.getY(),
                                                    player.getZ(),
                                                    new ItemStack(Items.STONE));
                                    item.setTarget(player.getUUID());
                                    item.setNeverPickUp();
                                    item.setNoGravity(true);
                                    level.addFreshEntity(wolf);
                                    level.addFreshEntity(item);
                                    return new int[] {wolf.getId(), item.getId()};
                                });
        var original =
                context.computeOnClient(
                        client ->
                                PocketClient.settings().store.settings().stream()
                                        .filter(setting -> setting.key().startsWith("entities."))
                                        .collect(
                                                Collectors.toMap(
                                                        Setting::key, Setting::displayValue)));
        try {
            game.getConnection().waitForClientboundPackets();
            context.runOnClient(
                    client -> {
                        var settings = PocketClient.settings();
                        settings.store.settings().stream()
                                .filter(setting -> setting.key().startsWith("entities.fields."))
                                .forEach(
                                        setting ->
                                                setting.edit(
                                                        Boolean.toString(
                                                                setting.key()
                                                                        .equals(
                                                                                "entities.fields.owner"))));
                        settings.entityData.edit("true");
                        settings.entityTypes.edit("wolf,item");
                        settings.entityLimit.edit("16");
                        settings.entityDistance.edit("128");
                    });
            Predicate<Minecraft> itemOwner =
                    client -> {
                        var item = client.level.getEntity(ids[1]);
                        return item != null && !PocketClient.entityData().lines(item).isEmpty();
                    };
            context.waitFor(itemOwner, 100);
            game.getServer().runOnServer(server -> TestProbe.hostIsOperator = false);
            context.waitFor(itemOwner.negate(), 100);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.entityData()
                                            .lines(client.level.getEntity(ids[0]))
                                            .stream()
                                            .anyMatch(line -> line.startsWith("Owner: ")),
                                    "Owners the client already knows must stay visible to non-operators"));
            game.getServer()
                    .runOnServer(
                            server ->
                                    server.getPlayerList()
                                            .op(
                                                    server.getPlayerList()
                                                            .getPlayers()
                                                            .getFirst()
                                                            .nameAndId(),
                                                    Optional.of(
                                                            net.minecraft.server.permissions
                                                                    .LevelBasedPermissionSet
                                                                    .GAMEMASTER),
                                                    Optional.empty()));
            context.waitFor(itemOwner, 100);
        } finally {
            game.getServer()
                    .runOnServer(
                            server -> {
                                TestProbe.hostIsOperator = true;
                                var players = server.getPlayerList();
                                players.deop(players.getPlayers().getFirst().nameAndId());
                                for (int id : ids) {
                                    var entity = server.overworld().getEntity(id);
                                    if (entity != null) entity.discard();
                                }
                            });
            context.runOnClient(
                    client ->
                            PocketClient.settings().store.settings().stream()
                                    .filter(setting -> setting.key().startsWith("entities."))
                                    .forEach(setting -> setting.edit(original.get(setting.key()))));
        }
    }

    private static void ownerOnlySelection(
            ClientGameTestContext context, TestSingleplayerContext game) {
        int[] ids =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    var level = server.overworld();
                                    var player = server.getPlayerList().getPlayers().getFirst();
                                    var near = new Wolf(EntityTypes.WOLF, level);
                                    var far = new Wolf(EntityTypes.WOLF, level);
                                    var item =
                                            new ItemEntity(
                                                    level,
                                                    player.getX() + 6,
                                                    player.getY(),
                                                    player.getZ(),
                                                    new ItemStack(Items.STONE));
                                    near.setPos(player.getX() + 2, player.getY(), player.getZ());
                                    far.setPos(player.getX() + 4, player.getY(), player.getZ());
                                    for (var wolf : List.of(near, far)) {
                                        wolf.setNoAi(true);
                                        wolf.setNoGravity(true);
                                    }
                                    far.setTame(true, false);
                                    far.setOwnerReference(EntityReference.of(player));
                                    item.setTarget(player.getUUID());
                                    item.setNeverPickUp();
                                    item.setNoGravity(true);
                                    level.addFreshEntity(near);
                                    level.addFreshEntity(far);
                                    level.addFreshEntity(item);
                                    return new int[] {near.getId(), far.getId(), item.getId()};
                                });
        try {
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            Arrays.stream(ids).allMatch(id -> client.level.getEntity(id) != null));
            // The item's pickup owner is server-only; the live registry requests it from the
            // server.
            var original =
                    context.computeOnClient(
                            client ->
                                    PocketClient.settings().store.settings().stream()
                                            .filter(
                                                    setting ->
                                                            setting.key().startsWith("entities."))
                                            .collect(
                                                    Collectors.toMap(
                                                            Setting::key, Setting::displayValue)));
            try {
                context.runOnClient(
                        client -> {
                            var settings = PocketClient.settings();
                            settings.store.settings().stream()
                                    .filter(setting -> setting.key().startsWith("entities.fields."))
                                    .forEach(
                                            setting ->
                                                    setting.edit(
                                                            Boolean.toString(
                                                                    setting.key()
                                                                            .equals(
                                                                                    "entities.fields.owner"))));
                            settings.entityData.edit("true");
                            settings.entityTypes.edit("wolf,item");
                            settings.entityLimit.edit("1");
                            settings.entityDistance.edit("128");
                        });
                context.waitFor(
                        client ->
                                PocketClient.entityData()
                                        .labelCandidates()
                                        .equals(List.of(client.level.getEntity(ids[1]))),
                        20);
                context.waitFor(
                        client ->
                                !PocketClient.entityData()
                                        .lines(client.level.getEntity(ids[2]))
                                        .isEmpty(),
                        100);
                game.getServer()
                        .runOnServer(server -> server.overworld().getEntity(ids[1]).discard());
                context.waitFor(
                        client ->
                                PocketClient.entityData()
                                        .labelCandidates()
                                        .equals(List.of(client.level.getEntity(ids[2]))),
                        100);
            } finally {
                context.runOnClient(
                        client ->
                                PocketClient.settings().store.settings().stream()
                                        .filter(setting -> setting.key().startsWith("entities."))
                                        .forEach(
                                                setting ->
                                                        setting.edit(original.get(setting.key()))));
            }
        } finally {
            game.getServer()
                    .runOnServer(
                            server -> {
                                for (int id : ids) {
                                    var entity = server.overworld().getEntity(id);
                                    if (entity != null) entity.discard();
                                }
                            });
        }
    }

    private record Fixtures(
            int wolf, int horse, int item, int charge, int secondOwner, UUID secondOwnerUuid) {
        List<Integer> owned() {
            return List.of(wolf, horse, item, charge);
        }
    }

    private static void liveChanges(ClientGameTestContext context, TestSingleplayerContext game) {
        var original =
                context.computeOnClient(
                        client -> {
                            var settings = PocketClient.settings();
                            return settings.store.settings().stream()
                                    .filter(setting -> setting.key().startsWith("entities."))
                                    .collect(Collectors.toMap(Setting::key, Setting::displayValue));
                        });
        Fixtures fixtures =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    var level = server.overworld();
                                    var player = server.getPlayerList().getPlayers().getFirst();
                                    var wolf = new Wolf(EntityTypes.WOLF, level);
                                    var horse = new Horse(EntityTypes.HORSE, level);
                                    var item =
                                            new ItemEntity(
                                                    level, 0, 0, 0, new ItemStack(Items.STONE));
                                    item.setNeverPickUp();
                                    var charge = new WindCharge(EntityTypes.WIND_CHARGE, level);
                                    var owner = new Cow(EntityTypes.COW, level);
                                    owner.setCustomName(Component.literal("Owner Two"));
                                    int offset = -2;
                                    for (var entity : List.of(wolf, horse, item, charge, owner)) {
                                        entity.setPos(
                                                player.getX() + offset++,
                                                player.getY(),
                                                player.getZ() + 4);
                                        entity.setNoGravity(true);
                                        if (entity instanceof Mob mob) mob.setNoAi(true);
                                        level.addFreshEntity(entity);
                                    }
                                    return new Fixtures(
                                            wolf.getId(),
                                            horse.getId(),
                                            item.getId(),
                                            charge.getId(),
                                            owner.getId(),
                                            owner.getUUID());
                                });
        try {
            game.getConnection().waitForClientboundPackets();
            context.runOnClient(
                    client -> {
                        var settings = PocketClient.settings();
                        settings.entityData.edit("true");
                        settings.entityDistance.edit("128");
                        settings.entityTypes.edit("wolf,horse,item,wind_charge");
                        settings.shortUuid.edit("false");
                        settings.store.settings().stream()
                                .filter(setting -> setting.key().equals("entities.fields.owner"))
                                .forEach(setting -> setting.edit("true"));
                    });
            context.waitFor(
                    client ->
                            fixtures.owned().stream()
                                    .allMatch(id -> client.level.getEntity(id) != null));
            context.runOnClient(
                    client ->
                            check(
                                    fixtures.owned().stream()
                                            .allMatch(
                                                    id ->
                                                            ownerLine(client.level.getEntity(id))
                                                                    == null),
                                    "Initially unowned live entities must omit owner labels"));
            game.getServer()
                    .runOnServer(
                            server -> {
                                var level = server.overworld();
                                var player = server.getPlayerList().getPlayers().getFirst();
                                ((Wolf) level.getEntity(fixtures.wolf())).setOwner(player);
                                ((Horse) level.getEntity(fixtures.horse())).setOwner(player);
                                ((ItemEntity) level.getEntity(fixtures.item()))
                                        .setTarget(player.getUUID());
                                ((WindCharge) level.getEntity(fixtures.charge())).setOwner(player);
                            });
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            fixtures.owned().stream()
                                    .allMatch(
                                            id ->
                                                    ("Owner: "
                                                                    + client.player
                                                                            .getDisplayName()
                                                                            .getString()
                                                                    + " ("
                                                                    + client.player.getUUID()
                                                                    + ")")
                                                            .equals(
                                                                    ownerLine(
                                                                            client.level.getEntity(
                                                                                    id)))),
                    100);
            context.runOnClient(
                    client ->
                            check(
                                    EntityOwnerData.read(client.level.getEntity(fixtures.item()))
                                                            .id()
                                                    == null
                                            && EntityOwnerData.read(
                                                                    client.level.getEntity(
                                                                            fixtures.horse()))
                                                            .id()
                                                    == null,
                                    "The live refresh must work even though vanilla never sends the item/horse owner to the client"));
            OwnerQueryGameTest.verify(context, game, fixtures.item());
            game.getServer()
                    .runOnServer(
                            server -> {
                                var level = server.overworld();
                                var owner = (LivingEntity) level.getEntity(fixtures.secondOwner());
                                ((Wolf) level.getEntity(fixtures.wolf())).setOwner(owner);
                                ((Horse) level.getEntity(fixtures.horse())).setOwner(owner);
                                ((ItemEntity) level.getEntity(fixtures.item()))
                                        .setTarget(owner.getUUID());
                                ((WindCharge) level.getEntity(fixtures.charge())).setOwner(owner);
                            });
            String second = "Owner: Owner Two (" + fixtures.secondOwnerUuid() + ")";
            context.waitFor(
                    client ->
                            fixtures.owned().stream()
                                    .allMatch(
                                            id ->
                                                    second.equals(
                                                            ownerLine(client.level.getEntity(id)))),
                    100);
            context.takeScreenshot("pocket-owner-changed");
            game.getServer()
                    .runOnServer(
                            server ->
                                    server.overworld().getEntity(fixtures.secondOwner()).discard());
            context.waitFor(
                    client ->
                            fixtures.owned().stream()
                                    .allMatch(
                                            id ->
                                                    ("Owner: " + fixtures.secondOwnerUuid())
                                                            .equals(
                                                                    ownerLine(
                                                                            client.level.getEntity(
                                                                                    id)))),
                    100);
            game.getServer()
                    .runOnServer(
                            server -> {
                                var level = server.overworld();
                                ((Wolf) level.getEntity(fixtures.wolf())).setOwner(null);
                                ((Horse) level.getEntity(fixtures.horse())).setOwner(null);
                                ((ItemEntity) level.getEntity(fixtures.item())).setTarget(null);
                                ((WindCharge) level.getEntity(fixtures.charge()))
                                        .setOwner((Entity) null);
                            });
            context.waitFor(
                    client ->
                            fixtures.owned().stream()
                                    .allMatch(id -> ownerLine(client.level.getEntity(id)) == null),
                    100);
            game.getServer()
                    .runOnServer(
                            server ->
                                    ((ItemEntity) server.overworld().getEntity(fixtures.item()))
                                            .setTarget(
                                                    server.getPlayerList()
                                                            .getPlayers()
                                                            .getFirst()
                                                            .getUUID()));
            context.waitFor(
                    client -> ownerLine(client.level.getEntity(fixtures.item())) != null, 100);
        } finally {
            game.getServer()
                    .runOnServer(
                            server ->
                                    fixtures.owned()
                                            .forEach(
                                                    id -> {
                                                        var entity =
                                                                server.overworld().getEntity(id);
                                                        if (entity != null) entity.discard();
                                                    }));
            context.runOnClient(
                    client ->
                            PocketClient.settings().store.settings().stream()
                                    .filter(setting -> original.containsKey(setting.key()))
                                    .forEach(setting -> setting.edit(original.get(setting.key()))));
        }
    }

    private static String ownerLine(Entity entity) {
        if (entity == null) return null;
        return PocketClient.entityData().lines(entity).stream()
                .filter(line -> line.startsWith("Owner:"))
                .findFirst()
                .orElse(null);
    }

    private static void testBoundedSampling(
            ClientGameTestContext context, TestSingleplayerContext game) {
        int[] ids =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    int[] result = new int[3];
                                    for (int i = 0; i < result.length; i++) {
                                        var item =
                                                new ItemEntity(
                                                        server.overworld(),
                                                        i + 1,
                                                        5,
                                                        4,
                                                        new ItemStack(Items.STONE));
                                        item.setNeverPickUp();
                                        item.setNoGravity(true);
                                        server.overworld().addFreshEntity(item);
                                        result[i] = item.getId();
                                    }
                                    return result;
                                });
        try {
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            Arrays.stream(ids).allMatch(id -> client.level.getEntity(id) != null));
            context.runOnClient(
                    client -> {
                        var settings =
                                new PocketSettings(
                                        new ConfigStore(
                                                Path.of("unused-sampling.json"), message -> {}));
                        var registry = new EntityDataRegistry(settings);
                        settings.store.settings().stream()
                                .filter(setting -> setting.key().startsWith("entities.fields."))
                                .forEach(setting -> setting.edit("false"));
                        settings.entityData.edit("true");
                        settings.entityTypes.edit("item");
                        settings.entityDistance.edit("128");
                        settings.entityLimit.edit("1");
                        var reads = new AtomicInteger();
                        var empty = new AtomicReference<UUID>();
                        var sample =
                                registry.register(
                                        "sample",
                                        "Sample",
                                        true,
                                        entity -> {
                                            reads.incrementAndGet();
                                            return entity.getUUID().equals(empty.get())
                                                    ? null
                                                    : "sample";
                                        });
                        registry.tick(client);
                        check(
                                reads.get() == 1 && registry.labels().size() == 1,
                                "A one-label limit must sample only the nearest nonempty candidate");
                        var snapshot = registry.labels();
                        snapshot.forEach(label -> label.values().forEach(value -> value.text()));
                        check(
                                registry.labels() == snapshot && reads.get() == 1,
                                "Rendering must reuse the tick's field values without another read");
                        empty.set(snapshot.getFirst().entity().getUUID());
                        reads.set(0);
                        registry.tick(client);
                        check(
                                reads.get() == 2 && registry.labels().size() == 1,
                                "An empty nearest candidate must yield the slot to the next available label");
                        sample.edit("false");
                        registry.registerBoolean(
                                "localizedBoolean", "On ground", true, entity -> true);
                        GameTestSupport.withTranslations(
                                Map.of("%s: %s", "%s — %s", "On ground", "Am Boden", "true", "ja"),
                                () -> {
                                    registry.tick(client);
                                    var value = registry.labels().getFirst().values().getFirst();
                                    check(
                                            value.text().equals("Am Boden — ja")
                                                    && value.color(1, 2, 3) == 2,
                                            "Boolean color must follow the typed value, independent of translated punctuation");
                                });
                    });
        } finally {
            game.getServer()
                    .runOnServer(
                            server -> {
                                for (int id : ids) {
                                    var entity = server.overworld().getEntity(id);
                                    if (entity != null) entity.discard();
                                }
                            });
        }
    }

    private static void verifyItemLabels(Iterable<Entity> entities) {
        // Use a separate config for this registry to avoid registering duplicate runtime fields.
        PocketSettings isolated =
                new PocketSettings(
                        new ConfigStore(Path.of("unused-test-config.json"), message -> {}));
        EntityDataRegistry registry = new EntityDataRegistry(isolated);
        isolated.store.settings().stream()
                .filter(setting -> setting.key().equals("entities.fields.uuid"))
                .forEach(setting -> setting.edit("true"));
        for (var entity : entities) {
            if (entity instanceof ItemEntity) {
                var lines = registry.lines(entity);
                check(
                        lines.stream().anyMatch(line -> line.startsWith("Pos:")),
                        "Item label should include position");
                check(
                        lines.stream().anyMatch(line -> line.startsWith("Motion:")),
                        "Item label should include motion");
                check(
                        lines.stream().anyMatch(line -> line.equals("UUID: " + entity.getUUID())),
                        "Item label should include its UUID");
                return;
            }
        }
        throw new AssertionError("The entity-data test needs a loaded item entity");
    }
}
