package io.github.oqydhygf.pocket;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;

/**
 * Who the mod's server features treat as an operator: players with gamemaster permission, and the
 * host of a singleplayer or LAN world, who owns it.
 */
public final class Operators {
    private Operators() {}

    public static boolean isOperator(ServerPlayer player) {
        return player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)
                || player.level().getServer().isSingleplayerOwner(player.nameAndId());
    }
}
