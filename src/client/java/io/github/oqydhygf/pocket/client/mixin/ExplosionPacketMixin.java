package io.github.oqydhygf.pocket.client.mixin;

import io.github.oqydhygf.pocket.client.PocketClient;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientboundExplodePacket.class)
public abstract class ExplosionPacketMixin {
    @Inject(
            method = "handle(Lnet/minecraft/network/protocol/game/ClientGamePacketListener;)V",
            at = @At("HEAD"))
    private void pocket$recordExplosion(ClientGamePacketListener listener, CallbackInfo info) {
        Minecraft client = Minecraft.getInstance();
        if (listener != client.getConnection()) return;
        ClientboundExplodePacket packet = (ClientboundExplodePacket) (Object) this;
        // Observe received packets before mods can cancel the explosion effect handler.
        // Dispatch to the game thread first, exactly as the vanilla handler does.
        PacketUtils.ensureRunningOnSameThread(packet, listener, client.packetProcessor());
        PocketClient.overlays().receiveExplosion(packet);
    }
}
