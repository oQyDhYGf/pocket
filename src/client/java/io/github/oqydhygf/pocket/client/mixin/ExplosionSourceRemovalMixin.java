package io.github.oqydhygf.pocket.client.mixin;

import io.github.oqydhygf.pocket.client.PocketClient;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientboundRemoveEntitiesPacket.class)
public abstract class ExplosionSourceRemovalMixin {
    @Inject(
            method = "handle(Lnet/minecraft/network/protocol/game/ClientGamePacketListener;)V",
            at = @At("HEAD"))
    private void pocket$rememberSources(ClientGamePacketListener listener, CallbackInfo info) {
        Minecraft client = Minecraft.getInstance();
        if (listener != client.getConnection()) return;
        ClientboundRemoveEntitiesPacket packet = (ClientboundRemoveEntitiesPacket) (Object) this;
        PacketUtils.ensureRunningOnSameThread(packet, listener, client.packetProcessor());
        if (client.level == null) return;
        for (int id : packet.getEntityIds()) {
            Entity entity = client.level.getEntity(id);
            if (entity != null) PocketClient.overlays().rememberExplosionSource(entity);
        }
    }
}
