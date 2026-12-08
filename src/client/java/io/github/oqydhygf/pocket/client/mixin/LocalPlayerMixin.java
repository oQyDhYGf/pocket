package io.github.oqydhygf.pocket.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.oqydhygf.pocket.client.ProjectileTargeting;
import java.util.function.Predicate;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.component.AttackRange;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LocalPlayer.class)
public abstract class LocalPlayerMixin {
    @WrapOperation(
            method = "pick",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/world/entity/projectile/ProjectileUtil;getEntityHitResult(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;D)Lnet/minecraft/world/phys/EntityHitResult;"))
    private static EntityHitResult pocket$filterOrdinaryTargeting(
            Entity source,
            Vec3 from,
            Vec3 to,
            AABB area,
            Predicate<Entity> filter,
            double maxDistanceSquared,
            Operation<EntityHitResult> original) {
        return original.call(
                source,
                from,
                to,
                area,
                filter.and(entity -> ProjectileTargeting.allows(entity, from, to)),
                maxDistanceSquared);
    }

    @WrapOperation(
            method = "raycastHitResult",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/world/item/component/AttackRange;getClosesetHit(Lnet/minecraft/world/entity/Entity;FLjava/util/function/Predicate;)Lnet/minecraft/world/phys/HitResult;"))
    private HitResult pocket$filterCustomItemTargeting(
            AttackRange range,
            Entity camera,
            float partialTick,
            Predicate<Entity> filter,
            Operation<HitResult> original) {
        Vec3 from = camera.getEyePosition(partialTick);
        // Vanilla's item-specific range and occlusion tests still run after this filter.
        Vec3 to = from.add(camera.getViewVector(partialTick).scale(128));
        return original.call(
                range,
                camera,
                partialTick,
                filter.and(entity -> ProjectileTargeting.allows(entity, from, to)));
    }
}
