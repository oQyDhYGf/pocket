package io.github.oqydhygf.pocket.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.oqydhygf.pocket.sync.ServerSync;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.ServerExplosion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
public abstract class ServerLevelExplosionMixin {
    @Unique private ServerSync.Capture pocket$explosion;

    @WrapOperation(
            method =
                    "explode(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/damagesource/DamageSource;Lnet/minecraft/world/level/ExplosionDamageCalculator;DDDFZLnet/minecraft/world/level/Level$ExplosionInteraction;Lnet/minecraft/core/particles/ParticleOptions;Lnet/minecraft/core/particles/ParticleOptions;Lnet/minecraft/util/random/WeightedList;Lnet/minecraft/core/Holder;)V",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/world/level/ServerExplosion;explode()I"))
    private int pocket$captureExplosion(ServerExplosion explosion, Operation<Integer> original) {
        // Sample before blocks break and knockback applies, as vanilla's own exposure does.
        ServerSync.Capture capture = ServerSync.capture((ServerLevel) (Object) this, explosion);
        int blocks = original.call(explosion);
        // Nested explosions finish inside the call above; this one's packets are sent next.
        pocket$explosion = capture;
        return blocks;
    }

    @WrapOperation(
            method =
                    "explode(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/damagesource/DamageSource;Lnet/minecraft/world/level/ExplosionDamageCalculator;DDDFZLnet/minecraft/world/level/Level$ExplosionInteraction;Lnet/minecraft/core/particles/ParticleOptions;Lnet/minecraft/core/particles/ParticleOptions;Lnet/minecraft/util/random/WeightedList;Lnet/minecraft/core/Holder;)V",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;send(Lnet/minecraft/network/protocol/Packet;)V"))
    private void pocket$sendExplosion(
            ServerGamePacketListenerImpl connection, Packet<?> packet, Operation<Void> original) {
        // Precede the vanilla packet so the client can label the explosion when it arrives.
        if (pocket$explosion != null) pocket$explosion.sendTo(connection.player);
        original.call(connection, packet);
    }

    @Inject(
            method =
                    "explode(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/damagesource/DamageSource;Lnet/minecraft/world/level/ExplosionDamageCalculator;DDDFZLnet/minecraft/world/level/Level$ExplosionInteraction;Lnet/minecraft/core/particles/ParticleOptions;Lnet/minecraft/core/particles/ParticleOptions;Lnet/minecraft/util/random/WeightedList;Lnet/minecraft/core/Holder;)V",
            at = @At("RETURN"))
    private void pocket$forgetExplosion(CallbackInfo info) {
        pocket$explosion = null;
    }
}
