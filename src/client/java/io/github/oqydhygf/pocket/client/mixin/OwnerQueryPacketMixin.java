package io.github.oqydhygf.pocket.client.mixin;

import io.github.oqydhygf.pocket.client.PocketClient;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundTagQueryPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientboundTagQueryPacket.class)
public abstract class OwnerQueryPacketMixin {
    @Inject(
            method = "handle(Lnet/minecraft/network/protocol/game/ClientGamePacketListener;)V",
            at = @At("HEAD"),
            cancellable = true)
    private void pocket$receiveOwner(ClientGamePacketListener listener, CallbackInfo info) {
        Minecraft client = Minecraft.getInstance();
        if (listener != client.getConnection() || PocketClient.entityData() == null) return;
        ClientboundTagQueryPacket packet = (ClientboundTagQueryPacket) (Object) this;
        PacketUtils.ensureRunningOnSameThread(packet, listener, client.packetProcessor());
        if (PocketClient.entityData().owners().handleResponse(packet)) info.cancel();
    }
}
