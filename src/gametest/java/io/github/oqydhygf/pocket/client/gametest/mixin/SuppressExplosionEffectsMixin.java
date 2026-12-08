package io.github.oqydhygf.pocket.client.gametest.mixin;

import io.github.oqydhygf.pocket.client.render.ExplosionGameTest;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Simulate a mod returning early after thread dispatch to suppress vanilla effects. */
@Mixin(ClientPacketListener.class)
public abstract class SuppressExplosionEffectsMixin {
    @Inject(
            method = "handleExplosion",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
                            shift = At.Shift.AFTER),
            cancellable = true)
    private void pocketTest$suppressEffects(ClientboundExplodePacket packet, CallbackInfo info) {
        if (ExplosionGameTest.suppressExplosionEffects) info.cancel();
    }
}
