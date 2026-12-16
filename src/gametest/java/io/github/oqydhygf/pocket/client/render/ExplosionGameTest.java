package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.clickButton;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.createWorld;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.prepareGround;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.client.screen.PocketSettingsScreen;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.visualization.ExplosionKind;
import java.util.Optional;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.gizmos.CuboidGizmo;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.stats.Stats;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

@SuppressWarnings("UnstableApiUsage")
public final class ExplosionGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (TestSingleplayerContext game = createWorld(context)) {
            prepareGround(game);
            context.runOnClient(
                    client -> {
                        PocketClient.settings().explosions.edit("true");
                        PocketClient.settings().explosionHold.edit("2");
                        PocketClient.settings().explosionFade.edit("1");
                        if (!client.gui.hud.isHidden()) client.gui.hud.toggle();
                    });
            testExplosionKinds(context);
            game.getServer()
                    .runOnServer(
                            server ->
                                    server.overworld()
                                            .explode(
                                                    null,
                                                    5,
                                                    6,
                                                    6,
                                                    4,
                                                    Level.ExplosionInteraction.NONE));
            game.getConnection().waitForClientboundPackets();
            context.waitFor(client -> PocketClient.overlays().activeExplosionCount() > 0);
            game.getConnection().waitForChunksRender();
            context.takeScreenshot("pocket-overlays");
            context.waitFor(client -> PocketClient.overlays().activeExplosionCount() == 0, 200);
            game.getServer().runCommand("summon minecraft:tnt 5 6 6 {fuse:12}");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(client -> PocketClient.overlays().activeExplosionCount() == 1, 200);
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.overlays().activeExplosions().getFirst().power()
                                        == 4.0F,
                                "Primed TNT must produce an explosion sphere with its transmitted power of 4");
                        var explosion = PocketClient.overlays().activeExplosions().getFirst();
                        check(
                                explosion.kind() == ExplosionKind.TNT,
                                "Tracked TNT must be classified as TNT");
                        check(
                                explosion.sourceBox() != null,
                                "Tracked TNT must retain a frozen source hitbox");
                    });
            context.waitTicks(3);
            context.takeScreenshot("pocket-tnt");
            context.runOnClient(
                    client -> {
                        PocketClient.settings().explosionColor.faceFill().edit("true");
                        PocketClient.settings().explosionSourceHitboxColor.faceFill().edit("true");
                    });
            context.waitTicks(1);
            context.takeScreenshot("pocket-tnt-faces");
            context.runOnClient(
                    client -> {
                        PocketClient.settings().explosionColor.faceFill().edit("false");
                        PocketClient.settings().explosionSourceHitboxColor.faceFill().edit("false");
                    });
            context.waitFor(client -> PocketClient.overlays().activeExplosionCount() == 0, 200);
            game.getServer().runCommand("fill -8 4 -4 12 4 16 minecraft:stone");
            testWindCharge(context, game);
            context.runOnClient(client -> suppressExplosionEffects = true);
            try {
                throwWindCharge(context, game);
                context.waitFor(client -> PocketClient.overlays().activeExplosionCount() == 1, 100);
                context.waitTicks(3);
                context.takeScreenshot("pocket-wind-charge-suppressed-effects");
                context.waitFor(client -> PocketClient.overlays().activeExplosionCount() == 0, 200);
                game.getServer().runCommand("summon minecraft:tnt 5 6 6 {fuse:1}");
                game.getConnection().waitForClientboundPackets();
                context.waitFor(client -> PocketClient.overlays().activeExplosionCount() == 1, 100);
                context.waitTicks(3);
                context.takeScreenshot("pocket-tnt-suppressed-effects");
                context.waitFor(client -> PocketClient.overlays().activeExplosionCount() == 0, 200);
            } finally {
                context.runOnClient(client -> suppressExplosionEffects = false);
            }
        }
    }

    public static boolean suppressExplosionEffects;

    private static void testExplosionKinds(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var settings = PocketClient.settings();
                    var overlays = PocketClient.overlays();
                    check(
                            !settings.explosionSourceHitbox.get(),
                            "The source hint must default to OFF");
                    settings.explosionSourceHitbox.edit("true");
                    EntityType<?>[] types = {
                        EntityTypes.TNT,
                        EntityTypes.TNT_MINECART,
                        EntityTypes.CREEPER,
                        EntityTypes.END_CRYSTAL,
                        EntityTypes.FIREBALL,
                        EntityTypes.WITHER,
                        EntityTypes.WITHER_SKULL,
                        EntityTypes.WIND_CHARGE,
                        EntityTypes.BREEZE_WIND_CHARGE,
                        EntityTypes.SULFUR_CUBE
                    };
                    for (int i = 0; i < types.length; i++) {
                        Entity entity = types[i].create(client.level, EntitySpawnReason.COMMAND);
                        entity.setId(100_000 + i);
                        entity.setPos(20 + i * 4, 15, 24);
                        client.level.addEntity(entity);
                        // Snapshot through the real removal-packet path before receiving the burst.
                        new ClientboundRemoveEntitiesPacket(entity.getId())
                                .handle(client.player.connection);
                        ExplosionKind kind = ExplosionKind.of(types[i]);
                        Vec3 origin = entity.position();
                        if (kind == ExplosionKind.TNT || types[i] == EntityTypes.SULFUR_CUBE)
                            origin = origin.add(0, entity.getBbHeight() * 0.0625, 0);
                        else if (types[i] == EntityTypes.WITHER)
                            origin = origin.add(0, entity.getEyeHeight(), 0);
                        var packet =
                                new ClientboundExplodePacket(
                                        origin,
                                        kind == ExplosionKind.BREEZE_WIND_CHARGE ? 3 : 4,
                                        0,
                                        Optional.empty(),
                                        ParticleTypes.EXPLOSION_EMITTER,
                                        kind == ExplosionKind.WIND_CHARGE
                                                ? SoundEvents.WIND_CHARGE_BURST
                                                : kind == ExplosionKind.BREEZE_WIND_CHARGE
                                                        ? SoundEvents.BREEZE_WIND_CHARGE_BURST
                                                        : SoundEvents.GENERIC_EXPLODE,
                                        WeightedList.of());
                        int before = overlays.activeExplosionCount();
                        var toggle =
                                settings.store.settings().stream()
                                        .filter(
                                                setting ->
                                                        setting.key()
                                                                .equals(
                                                                        "explosions.types."
                                                                                + kind.key))
                                        .findFirst()
                                        .orElseThrow();
                        check(
                                toggle.displayValue().equals("true"),
                                "Every kind must default to included");
                        toggle.edit("false");
                        overlays.recordExplosion(packet);
                        check(
                                overlays.activeExplosionCount() == before,
                                "A disabled kind must not be captured: " + kind);
                        toggle.edit("true");
                        overlays.recordExplosion(packet);
                        var explosion = overlays.activeExplosions().getLast();
                        check(
                                explosion.kind() == kind,
                                "The removed source must retain its explosion kind: " + kind);
                        check(
                                explosion.sourceBox().equals(entity.getBoundingBox()),
                                "Source hints must retain actual entity dimensions: " + kind);
                    }
                    var charged =
                            EntityTypes.ZOMBIE.create(client.level, EntitySpawnReason.COMMAND);
                    charged.setPos(70, 15, 24);
                    charged.addEffect(new MobEffectInstance(MobEffects.WIND_CHARGED, 100));
                    overlays.rememberExplosionSource(charged);
                    var chargedPacket =
                            new ClientboundExplodePacket(
                                    charged.position().add(0, charged.getBbHeight() / 2, 0),
                                    4,
                                    0,
                                    Optional.empty(),
                                    ParticleTypes.GUST_EMITTER_LARGE,
                                    SoundEvents.BREEZE_WIND_CHARGE_BURST,
                                    WeightedList.of());
                    overlays.recordExplosion(chargedPacket);
                    check(
                            overlays.activeExplosions().getLast().kind()
                                            == ExplosionKind.WIND_CHARGED
                                    && overlays.activeExplosions()
                                            .getLast()
                                            .sourceBox()
                                            .equals(charged.getBoundingBox()),
                            "Wind-charged deaths must stay distinct from breeze projectiles and retain their mob's dimensions");
                    var expired = new ExplosionSources();
                    expired.remember(charged, 0);
                    check(
                            expired.resolve(chargedPacket, client.level, 6).box() == null,
                            "Removed source snapshots must expire before they can match unrelated later bursts");
                    testMovingSources(client.level);
                    testWindBurstFilters();
                    testLargeTntBuilds(client.level);
                    var unknown =
                            new ClientboundExplodePacket(
                                    new Vec3(80, 15, 24),
                                    4,
                                    0,
                                    Optional.empty(),
                                    ParticleTypes.EXPLOSION_EMITTER,
                                    SoundEvents.GENERIC_EXPLODE,
                                    WeightedList.of());
                    overlays.recordExplosion(unknown);
                    var explosion = overlays.activeExplosions().getLast();
                    check(
                            explosion.kind() == ExplosionKind.OTHER
                                    && explosion.sourceBox() == null,
                            "Unknown explosions must not invent a causing entity or hitbox");
                    testSourceHintRendering();
                    settings.explosions.edit("false");
                    overlays.tick(client);
                    settings.explosions.edit("true");
                });
    }

    private static void testMovingSources(ClientLevel level) {
        EntityType<?>[] types = {
            EntityTypes.TNT,
            EntityTypes.TNT_MINECART,
            EntityTypes.CREEPER,
            EntityTypes.FIREBALL,
            EntityTypes.WITHER,
            EntityTypes.WITHER_SKULL,
            EntityTypes.WIND_CHARGE,
            EntityTypes.BREEZE_WIND_CHARGE,
            EntityTypes.SULFUR_CUBE
        };
        for (EntityType<?> type : types) {
            var entity = type.create(level, EntitySpawnReason.COMMAND);
            entity.setPos(100, 30, 100);
            entity.setDeltaMovement(0, -4, 0);
            double offset =
                    type == EntityTypes.TNT || type == EntityTypes.SULFUR_CUBE
                            ? entity.getBbHeight() * 0.0625
                            : type == EntityTypes.WITHER ? entity.getEyeHeight() : 0;
            Vec3 center = entity.position().add(0, offset - 8, 0);
            var sources = new ExplosionSources();
            sources.remember(entity, 0);
            ExplosionKind kind = ExplosionKind.of(type);
            var packet = sourcePacket(center, kind);
            var hint = sources.resolve(packet, level, 0);
            check(
                    hint.kind() == kind
                            && hint.box() != null
                            && hint.box().equals(entity.getBoundingBox().move(0, -8, 0)),
                    "Fast moving sources must match beyond two blocks and preserve dimensions: "
                            + type);
            check(
                    sources.resolve(sourcePacket(center.add(3, 0, 0), kind), level, 0).box()
                            == null,
                    "Movement prediction must not claim unrelated explosions across the path: "
                            + type);
        }
        var cart = EntityTypes.TNT_MINECART.create(level, EntitySpawnReason.COMMAND);
        cart.setPos(100, 30, 100);
        Vec3 target = new Vec3(106, 30, 100);
        cart.getInterpolation().interpolateTo(target, 0, 0);
        var sources = new ExplosionSources();
        sources.remember(cart, 0);
        check(
                sources.resolve(sourcePacket(target, ExplosionKind.TNT_MINECART), level, 0).kind()
                        == ExplosionKind.TNT_MINECART,
                "Minecart explosions must use pending server coordinates before visible interpolation catches up");
        check(
                sources.resolve(sourcePacket(new Vec3(103, 30, 100), ExplosionKind.OTHER), level, 0)
                                .box()
                        == null,
                "A stationary source teleport must not claim explosions between its endpoints");

        var breeze = EntityTypes.BREEZE_WIND_CHARGE.create(level, EntitySpawnReason.COMMAND);
        breeze.setPos(target);
        sources.remember(breeze, 0);
        var death =
                new ClientboundExplodePacket(
                        target,
                        4,
                        0,
                        Optional.empty(),
                        ParticleTypes.GUST_EMITTER_LARGE,
                        SoundEvents.BREEZE_WIND_CHARGE_BURST,
                        WeightedList.of());
        check(
                sources.resolve(death, level, 0).kind() == ExplosionKind.WIND_CHARGED,
                "Wind-charged death power must exclude nearby breeze projectiles");
    }

    private static ClientboundExplodePacket sourcePacket(Vec3 center, ExplosionKind kind) {
        return new ClientboundExplodePacket(
                center,
                kind == ExplosionKind.BREEZE_WIND_CHARGE ? 3 : 1.2F,
                0,
                Optional.empty(),
                ParticleTypes.EXPLOSION_EMITTER,
                kind == ExplosionKind.WIND_CHARGE
                        ? SoundEvents.WIND_CHARGE_BURST
                        : kind == ExplosionKind.BREEZE_WIND_CHARGE
                                ? SoundEvents.BREEZE_WIND_CHARGE_BURST
                                : SoundEvents.GENERIC_EXPLODE,
                WeightedList.of());
    }

    /**
     * A TNT build sets off thousands of blasts in a tick: each keeps its own source, past the old
     * 512 the oldest fell out and showed as "Other", and matching stays fast.
     */
    private static void testLargeTntBuilds(ClientLevel level) {
        var sources = new ExplosionSources();
        int count = 4096;
        Vec3[] centers = new Vec3[count];
        for (int i = 0; i < count; i++) {
            var tnt = EntityTypes.TNT.create(level, EntitySpawnReason.COMMAND);
            // Rows of 64, five blocks apart, so no blast is within reach of another's TNT.
            tnt.setPos(1000 + (i % 64) * 5, 30, 1000 + (i / 64) * 5);
            sources.remember(tnt, 0);
            centers[i] = tnt.position().add(0, tnt.getBbHeight() * 0.0625, 0);
        }
        long start = System.nanoTime();
        int matched = 0;
        for (Vec3 center : centers) {
            var hint = sources.resolve(sourcePacket(center, ExplosionKind.TNT), level, 0);
            if (hint.kind() == ExplosionKind.TNT && hint.box() != null) matched++;
        }
        long millis = (System.nanoTime() - start) / 1_000_000;
        check(matched == count, "Every TNT of a large build must match its blast: " + matched);
        // Linear in the blasts; a check of every source for each took seconds at this size.
        check(millis < 1000, "Matching a large TNT build must stay fast: " + millis + " ms");
    }

    private static void testWindBurstFilters() {
        var overlays = PocketClient.overlays();
        var other =
                PocketClient.settings().store.settings().stream()
                        .filter(setting -> setting.key().equals("explosions.types.other"))
                        .findFirst()
                        .orElseThrow();
        var windCharge =
                PocketClient.settings().store.settings().stream()
                        .filter(setting -> setting.key().equals("explosions.types.windCharge"))
                        .findFirst()
                        .orElseThrow();
        var packet =
                new ClientboundExplodePacket(
                        new Vec3(80, 15, 24),
                        3.5F,
                        0,
                        Optional.empty(),
                        ParticleTypes.GUST_EMITTER_LARGE,
                        SoundEvents.WIND_CHARGE_BURST,
                        WeightedList.of());
        windCharge.edit("false");
        overlays.recordExplosion(packet);
        check(
                overlays.activeExplosions().getLast().kind() == ExplosionKind.OTHER,
                "Mace Wind Burst must be captured by Other with player wind charges disabled");
        int before = overlays.activeExplosionCount();
        other.edit("false");
        windCharge.edit("true");
        overlays.recordExplosion(packet);
        check(
                overlays.activeExplosionCount() == before,
                "Player wind charges must not capture mace Wind Burst when Other is disabled");
        other.edit("true");
    }

    private static void testSourceHintRendering() {
        var settings = PocketClient.settings();
        var overlays = PocketClient.overlays();
        boolean throughWalls = settings.explosionThroughWalls.get();
        boolean sourceThroughWalls = settings.explosionSourceHitboxThroughWalls.get();
        String sphereColor = settings.explosionColor.displayValue();
        String hitboxColor = settings.explosionSourceHitboxColor.displayValue();
        String sphereThickness = settings.explosionLineThickness.displayValue();
        String hitboxThickness = settings.explosionSourceHitboxLineThickness.displayValue();
        settings.explosionColor.edit("#12AB3440");
        settings.explosionSourceHitboxColor.edit("#D46CFF80");
        settings.explosionLineThickness.edit("2");
        settings.explosionSourceHitboxLineThickness.edit("3");
        Vec3 camera = overlays.activeExplosions().getFirst().center();
        for (int visibility = 0; visibility < 4; visibility++) {
            boolean showThroughWalls = (visibility & 1) != 0;
            boolean showSourceThroughWalls = (visibility & 2) != 0;
            settings.explosionThroughWalls.edit(Boolean.toString(showThroughWalls));
            settings.explosionSourceHitboxThroughWalls.edit(
                    Boolean.toString(showSourceThroughWalls));
            var collector = new SimpleGizmoCollector();
            try (var ignored = Gizmos.withCollector(collector)) {
                overlays.drawExplosions(camera, 0);
            }
            var gizmos = collector.drainGizmos();
            var hints =
                    gizmos.stream()
                            .filter(instance -> instance.gizmo() instanceof CuboidGizmo)
                            .toList();
            check(!hints.isEmpty(), "Enabled source hints must submit their outlines");
            check(
                    hints.stream()
                            .allMatch(
                                    instance -> instance.isAlwaysOnTop() == showSourceThroughWalls),
                    "Source hitbox visibility must be independent of sphere visibility");
            check(
                    hints.stream()
                            .allMatch(
                                    instance ->
                                            ((CuboidGizmo) instance.gizmo()).style().strokeWidth()
                                                            == 3F
                                                    && ((CuboidGizmo) instance.gizmo())
                                                                    .style()
                                                                    .stroke()
                                                            == 0x80D46CFF),
                    "Source hitboxes must use their own chosen color, alpha, and line thickness");
            var spheres =
                    gizmos.stream()
                            .filter(instance -> instance.gizmo() instanceof WireSphereGizmo)
                            .toList();
            check(!spheres.isEmpty(), "Enabled explosions must submit their spheres");
            check(
                    spheres.stream()
                            .allMatch(
                                    instance ->
                                            instance.isAlwaysOnTop() == showThroughWalls
                                                    && ((WireSphereGizmo) instance.gizmo()).color()
                                                            == 0x4012AB34
                                                    && ((WireSphereGizmo) instance.gizmo())
                                                                    .lineThickness()
                                                            == 2F),
                    "Explosion spheres must keep their own color, thickness, and through-walls setting");
        }
        settings.explosionSourceHitbox.edit("false");
        var collector = new SimpleGizmoCollector();
        try (var ignored = Gizmos.withCollector(collector)) {
            overlays.drawExplosions(camera, 0);
        }
        check(
                collector.drainGizmos().stream()
                        .noneMatch(instance -> instance.gizmo() instanceof CuboidGizmo),
                "Turning off the source hint must hide its thicker outline");
        settings.explosionSourceHitbox.edit("true");
        settings.explosionThroughWalls.edit(Boolean.toString(throughWalls));
        settings.explosionSourceHitboxThroughWalls.edit(Boolean.toString(sourceThroughWalls));
        settings.explosionColor.edit(sphereColor);
        settings.explosionSourceHitboxColor.edit(hitboxColor);
        settings.explosionLineThickness.edit(sphereThickness);
        settings.explosionSourceHitboxLineThickness.edit(hitboxThickness);
    }

    private static void testWindCharge(
            ClientGameTestContext context, TestSingleplayerContext game) {
        context.runOnClient(
                client -> {
                    for (Setting<?> setting : PocketClient.settings().store.settings()) {
                        if (setting.key().startsWith("blocks.")
                                || setting.key().equals("ranges.expandedSearch")
                                || setting.key().equals("ranges.itemMerging")
                                || setting.key().equals("entities.enabled")) setting.edit("false");
                    }
                    PocketClient.settings().explosions.edit("true");
                    PocketClient.settings().explosionThroughWalls.edit("false");
                });
        context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
        clickButton(context, "Explosions");
        context.runOnClient(
                client ->
                        GameTestSupport.search(client.gui.screen())
                                .setValue("Explosion spheres wind-charge bursts"));
        clickButton(context, "On");
        context.runOnClient(
                client ->
                        check(
                                !PocketClient.settings().explosions.get(),
                                "The master toggle must turn OFF through the settings screen"));
        context.clickScreenButton("Done");
        throwWindCharge(context, game);
        context.waitTicks(20);
        context.runOnClient(
                client ->
                        check(
                                PocketClient.overlays().activeExplosionCount() == 0,
                                "Wind-charge indicators must stay disabled when Explosion spheres is OFF"));
        context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
        clickButton(context, "Explosions");
        context.runOnClient(
                client ->
                        GameTestSupport.search(client.gui.screen()).setValue("Explosion spheres"));
        clickButton(context, "Off");
        context.runOnClient(
                client -> {
                    check(
                            PocketClient.settings().explosions.get(),
                            "The sphere toggle must turn ON even when other matching controls are OFF");
                    GameTestSupport.search(client.gui.screen()).setValue("");
                });
        context.takeScreenshot("pocket-settings-explosions");
        context.clickScreenButton("Done");
        throwWindCharge(context, game);
        context.waitFor(client -> PocketClient.overlays().activeExplosionCount() == 1, 100);
        context.runOnClient(
                client -> {
                    OverlayRenderer.Explosion explosion =
                            PocketClient.overlays().activeExplosions().getFirst();
                    check(
                            Math.abs(explosion.power() - 1.2F) < 0.00001,
                            "Thrown wind charges must use their transmitted power of 1.2");
                    check(
                            Math.abs(explosion.center().y - 5.25) < 0.00001,
                            "Ground impacts must use the actual explosion origin above the hit surface");
                    check(
                            explosion.kind() == ExplosionKind.WIND_CHARGE,
                            "Player wind bursts must have their own kind");
                    check(
                            explosion.sourceBox() != null,
                            "A thrown wind charge must retain a source hitbox hint");
                });
        context.waitTicks(3);
        context.takeScreenshot("pocket-wind-charge");
        context.runOnClient(
                client -> {
                    long gameTime = client.level.getGameTime();
                    try {
                        client.level.setTimeFromServer(gameTime + 200);
                        PocketClient.overlays().tick(client);
                        check(
                                PocketClient.overlays().activeExplosionCount() == 1,
                                "A server clock update must not instantly expire a newly received explosion");
                        client.level.setTimeFromServer(gameTime - 200);
                        PocketClient.overlays().tick(client);
                        check(
                                PocketClient.overlays().activeExplosionCount() == 1,
                                "Backward clock updates must not invalidate the indicator's lifetime");
                    } finally {
                        client.level.setTimeFromServer(gameTime);
                    }
                });
        context.setScreen(() -> new PauseScreen(true));
        context.waitFor(Minecraft::isPaused);
        context.waitTicks(80);
        context.runOnClient(
                client -> {
                    check(
                            PocketClient.overlays().activeExplosionCount() == 1,
                            "Pausing singleplayer must pause the explosion hold/fade timer");
                });
        context.setScreen(() -> null);
        context.waitFor(client -> !client.isPaused());
        context.waitFor(client -> PocketClient.overlays().activeExplosionCount() == 0, 200);

        context.runOnClient(
                client -> {
                    PocketClient.settings().explosionRadius.edit("Explosion power");
                    PocketClient.settings().explosionThroughWalls.edit("true");
                });
        game.getServer().runCommand("tp @a 0 5 -2 0 25");
        game.getServer()
                .runCommand(
                        "summon minecraft:breeze_wind_charge 2 7 3 {Motion:[0.0d,-1.0d,0.0d],acceleration_power:0.0d}");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> PocketClient.overlays().activeExplosionCount() == 1, 100);
        context.runOnClient(
                client -> {
                    check(
                            PocketClient.overlays().activeExplosions().getFirst().power() == 3.0F,
                            "Breeze wind charges must retain their distinct explosion power of 3");
                    check(
                            PocketClient.overlays().activeExplosions().getFirst().kind()
                                    == ExplosionKind.BREEZE_WIND_CHARGE,
                            "Breeze wind bursts must have their own kind");
                });
        context.waitTicks(3);
        context.takeScreenshot("pocket-breeze-wind-charge");
        context.waitFor(client -> PocketClient.overlays().activeExplosionCount() == 0, 200);
    }

    private static void throwWindCharge(
            ClientGameTestContext context, TestSingleplayerContext game) {
        game.getServer().runCommand("tp @a 0 5 -2 0 55");
        game.getServer()
                .runCommand("item replace entity @a weapon.mainhand with minecraft:wind_charge 16");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(3);
        int throwsBefore =
                game.getServer()
                        .computeOnServer(
                                server ->
                                        server.getPlayerList()
                                                .getPlayers()
                                                .getFirst()
                                                .getStats()
                                                .getValue(Stats.ITEM_USED.get(Items.WIND_CHARGE)));
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        game.getServer()
                .waitFor(
                        server ->
                                server.getPlayerList()
                                                .getPlayers()
                                                .getFirst()
                                                .getStats()
                                                .getValue(Stats.ITEM_USED.get(Items.WIND_CHARGE))
                                        == throwsBefore + 1,
                        100);
    }
}
