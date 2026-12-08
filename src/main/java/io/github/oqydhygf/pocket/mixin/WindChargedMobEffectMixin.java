package io.github.oqydhygf.pocket.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.oqydhygf.pocket.sync.ServerSync;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The burst's source is the dying mob itself, so mark the call instead of guessing. */
@Mixin(targets = "net.minecraft.world.effect.WindChargedMobEffect")
public abstract class WindChargedMobEffectMixin {
    @WrapOperation(
            method = "onMobRemoved",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/server/level/ServerLevel;explode(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/damagesource/DamageSource;Lnet/minecraft/world/level/ExplosionDamageCalculator;DDDFZLnet/minecraft/world/level/Level$ExplosionInteraction;Lnet/minecraft/core/particles/ParticleOptions;Lnet/minecraft/core/particles/ParticleOptions;Lnet/minecraft/util/random/WeightedList;Lnet/minecraft/core/Holder;)V"))
    private void pocket$markBurst(
            ServerLevel level,
            Entity source,
            DamageSource damageSource,
            ExplosionDamageCalculator calculator,
            double x,
            double y,
            double z,
            float radius,
            boolean fire,
            Level.ExplosionInteraction interaction,
            ParticleOptions small,
            ParticleOptions large,
            WeightedList<?> blockParticles,
            Holder<SoundEvent> sound,
            Operation<Void> original) {
        ServerSync.windCharged(true);
        try {
            original.call(
                    level,
                    source,
                    damageSource,
                    calculator,
                    x,
                    y,
                    z,
                    radius,
                    fire,
                    interaction,
                    small,
                    large,
                    blockParticles,
                    sound);
        } finally {
            ServerSync.windCharged(false);
        }
    }
}
