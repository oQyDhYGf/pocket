package io.github.oqydhygf.pocket.client.mixin;

import io.github.oqydhygf.pocket.client.PocketClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lets the map leave the world first: Fabric numbers block states back at the end of leaving a
 * server, and its disconnect event can come later, on the network thread.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftDisconnectMixin {
    @Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("HEAD"))
    private void pocket$leaveWorld(
            Screen screen, boolean keepResourcePacks, boolean stopSound, CallbackInfo ci) {
        PocketClient.leavingWorld();
    }
}
