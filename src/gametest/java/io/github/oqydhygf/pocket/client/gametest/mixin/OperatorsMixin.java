package io.github.oqydhygf.pocket.client.gametest.mixin;

import io.github.oqydhygf.pocket.Operators;
import io.github.oqydhygf.pocket.client.gametest.TestProbe;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lets tests treat the singleplayer host like a LAN guest, which no world can otherwise vary. */
@Mixin(Operators.class)
public abstract class OperatorsMixin {
    @Inject(method = "isOperator", at = @At("HEAD"), cancellable = true)
    private static void pocketTest$hostIsGuest(
            ServerPlayer player, CallbackInfoReturnable<Boolean> info) {
        if (!TestProbe.hostIsOperator) {
            info.setReturnValue(
                    player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER));
        }
    }
}
