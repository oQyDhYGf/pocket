package io.github.oqydhygf.pocket.client;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.createWorld;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.prepareGround;

import io.github.oqydhygf.pocket.config.PocketSettings;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

@SuppressWarnings("UnstableApiUsage")
public final class ProjectileTargetingGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (TestSingleplayerContext game = createWorld(context)) {
            prepareGround(game);
            game.getServer().runCommand("setblock 0 6 4 minecraft:stone");
            game.getServer()
                    .runCommand(
                            "summon minecraft:wind_charge 0 6.5 2 {Motion:[0.0d,0.0d,0.0d],acceleration_power:0.0d}");
            game.getConnection().waitForClientboundPackets();
            context.waitTicks(5);
            context.runOnClient(
                    client -> {
                        PocketSettings settings = PocketClient.settings();
                        settings.projectileLimitEnabled.edit("false");
                        HitResult vanilla = client.player.raycastHitResult(1, client.player);
                        check(
                                vanilla instanceof EntityHitResult entityHit
                                        && entityHit.getEntity() instanceof Projectile,
                                "Vanilla should target the stationary wind charge");
                        settings.projectileLimitEnabled.edit("true");
                        settings.projectileRange.edit("0");
                        EntityHitResult originalHit = (EntityHitResult) vanilla;
                        check(
                                AttackEntityCallback.EVENT
                                                .invoker()
                                                .interact(
                                                        client.player,
                                                        client.level,
                                                        InteractionHand.MAIN_HAND,
                                                        originalHit.getEntity(),
                                                        originalHit)
                                        == InteractionResult.FAIL,
                                "Zero projectile range must block a stale attack hit");
                        check(
                                UseEntityCallback.EVENT
                                                .invoker()
                                                .interact(
                                                        client.player,
                                                        client.level,
                                                        InteractionHand.MAIN_HAND,
                                                        originalHit.getEntity(),
                                                        originalHit)
                                        == InteractionResult.FAIL,
                                "Zero projectile range must block a stale use hit");
                        HitResult filtered = client.player.raycastHitResult(1, client.player);
                        check(
                                filtered.getType() == HitResult.Type.BLOCK,
                                "Zero projectile range must let the block behind the charge be targeted");
                        settings.projectileRange.edit("3");
                        check(
                                client.player.raycastHitResult(1, client.player)
                                        instanceof EntityHitResult,
                                "A nonzero projectile range must restore the nearby target");
                    });
            game.getServer()
                    .runCommand(
                            "item replace entity @a weapon.mainhand with minecraft:wooden_spear");
            game.getConnection().waitForClientboundPackets();
            context.runOnClient(
                    client -> {
                        check(
                                client.player.getMainHandItem().get(DataComponents.ATTACK_RANGE)
                                        != null,
                                "The item-specific range test must use an item with an attack range component");
                        PocketClient.settings().projectileRange.edit("0");
                        check(
                                !(client.player.raycastHitResult(1, client.player)
                                                instanceof EntityHitResult hit
                                        && hit.getEntity() instanceof Projectile),
                                "Item-specific attack ranges must also respect zero projectile range");
                    });
            game.getServer().runCommand("kill @e[type=minecraft:wind_charge]");
            game.getServer()
                    .runCommand("item replace entity @a weapon.mainhand with minecraft:air");
            game.getServer().runCommand("summon minecraft:armor_stand 0 5 2 {NoGravity:1b}");
            game.getConnection().waitForClientboundPackets();
            context.runOnClient(
                    client ->
                            check(
                                    client.player.raycastHitResult(1, client.player)
                                                    instanceof EntityHitResult hit
                                            && !(hit.getEntity() instanceof Projectile),
                                    "Zero projectile range must preserve ordinary entity targeting"));
        }
    }
}
