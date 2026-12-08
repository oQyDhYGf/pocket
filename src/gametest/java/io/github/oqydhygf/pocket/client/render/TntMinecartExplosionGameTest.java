package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.createWorld;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.prepareGround;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.visualization.ExplosionKind;
import java.util.stream.StreamSupport;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.phys.Vec3;

/** Real server minecart detonations must work with every other source filter disabled. */
@SuppressWarnings("UnstableApiUsage")
public final class TntMinecartExplosionGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (TestSingleplayerContext game = createWorld(context)) {
            context.runOnClient(
                    client -> {
                        var settings = PocketClient.settings();
                        settings.explosions.edit("true");
                        settings.explosionHold.edit("10");
                        settings.explosionFade.edit("0");
                        settings.store.settings().stream()
                                .filter(setting -> setting.key().startsWith("explosions.types."))
                                .forEach(
                                        setting ->
                                                setting.edit(
                                                        Boolean.toString(
                                                                setting.key()
                                                                        .equals(
                                                                                "explosions.types.tntMinecart"))));
                    });
            reset(context, game);
            spawn(context, game, "8 35 8");
            game.getServer()
                    .runOnServer(
                            server -> {
                                var cart =
                                        StreamSupport.stream(
                                                        server.overworld()
                                                                .getAllEntities()
                                                                .spliterator(),
                                                        false)
                                                .filter(
                                                        entity ->
                                                                entity.getType()
                                                                        == EntityTypes.TNT_MINECART)
                                                .findFirst()
                                                .orElseThrow();
                                cart.setNoGravity(false);
                                cart.setDeltaMovement(0, -3, 0);
                            });
            expectExplosion(context, game, "fall damage");

            reset(context, game);
            // A glancing impact leaves enough tangential speed for vanilla's collision trigger.
            game.getServer().runCommand("fill 7 5 4 7 8 16 minecraft:stone");
            spawn(context, game, "6 5.5 8");
            game.getServer()
                    .runOnServer(
                            server ->
                                    StreamSupport.stream(
                                                    server.overworld()
                                                            .getAllEntities()
                                                            .spliterator(),
                                                    false)
                                            .filter(
                                                    entity ->
                                                            entity.getType()
                                                                    == EntityTypes.TNT_MINECART)
                                            .findFirst()
                                            .orElseThrow()
                                            .setDeltaMovement(new Vec3(0.4, 0, 0.4)));
            expectExplosion(context, game, "horizontal collision");

            reset(context, game);
            spawn(context, game, "8 6 8");
            game.getServer()
                    .runCommand(
                            "data merge entity @e[type=minecraft:tnt_minecart,limit=1] {fuse:1}");
            expectExplosion(context, game, "fuse expiration");

            reset(context, game);
            spawn(context, game, "8 6 8");
            game.getServer()
                    .runCommand(
                            "summon minecraft:arrow 4 6.3 8 {Motion:[2.0d,0.0d,0.0d],Fire:100s}");
            expectExplosion(context, game, "burning arrow impact");

            reset(context, game);
            spawn(context, game, "8 6 8");
            game.getServer()
                    .runCommand(
                            "damage @e[type=minecraft:tnt_minecart,limit=1] 100 minecraft:in_fire");
            expectExplosion(context, game, "fire damage followed by the randomized fuse");

            reset(context, game);
            spawn(context, game, "8.5 5.0625 8.5");
            game.getServer().runCommand("setblock 8 4 8 minecraft:redstone_block");
            game.getServer().runCommand("setblock 8 5 8 minecraft:activator_rail[powered=true]");
            expectExplosion(context, game, "powered activator rail");
        } finally {
            context.runOnClient(
                    client -> {
                        var settings = PocketClient.settings();
                        settings.explosionHold.reset();
                        settings.explosionFade.reset();
                        settings.store.settings().stream()
                                .filter(setting -> setting.key().startsWith("explosions.types."))
                                .forEach(setting -> setting.reset());
                    });
        }
    }

    private static void reset(ClientGameTestContext context, TestSingleplayerContext game) {
        context.runOnClient(
                client -> {
                    PocketClient.settings().explosions.edit("false");
                    PocketClient.overlays().tick(client);
                    PocketClient.settings().explosions.edit("true");
                });
        game.getServer().runCommand("kill @e[type=!minecraft:player]");
        game.getServer().runCommand("fill -8 5 -4 12 40 16 minecraft:air");
        prepareGround(game);
    }

    private static void spawn(
            ClientGameTestContext context, TestSingleplayerContext game, String position) {
        game.getServer()
                .runCommand("summon minecraft:tnt_minecart " + position + " {NoGravity:1b}");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(
                client -> {
                    for (var entity : client.level.entitiesForRendering())
                        if (entity.getType() == EntityTypes.TNT_MINECART) return true;
                    return false;
                });
        context.waitTicks(6);
    }

    private static void expectExplosion(
            ClientGameTestContext context, TestSingleplayerContext game, String trigger) {
        context.waitFor(
                client -> {
                    for (var entity : client.level.entitiesForRendering())
                        if (entity.getType() == EntityTypes.TNT_MINECART) return false;
                    return true;
                },
                120);
        check(
                game.getServer()
                        .computeOnServer(
                                server ->
                                        StreamSupport.stream(
                                                        server.overworld()
                                                                .getAllEntities()
                                                                .spliterator(),
                                                        false)
                                                .noneMatch(
                                                        entity ->
                                                                entity.getType()
                                                                        == EntityTypes
                                                                                .TNT_MINECART)),
                "The server must detonate the minecart for " + trigger);
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> PocketClient.overlays().activeExplosionCount() > 0, 100);
        context.runOnClient(
                client -> {
                    var explosions = PocketClient.overlays().activeExplosions();
                    check(explosions.size() == 1, "One minecart burst expected for " + trigger);
                    var explosion = explosions.getFirst();
                    check(
                            explosion.kind() == ExplosionKind.TNT_MINECART
                                    && explosion.sourceBox() != null
                                    && explosion.power() >= 4,
                            "Minecart-only filtering and source hints must work for " + trigger);
                });
    }
}
