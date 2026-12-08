package io.github.oqydhygf.pocket.client.data;

import io.github.oqydhygf.pocket.client.PocketClient;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.permissions.Permissions;

/** Exercise the same vanilla query/response path used on multiplayer servers. */
public final class OwnerQueryGameTest {
    public static void verify(
            ClientGameTestContext context, TestSingleplayerContext game, int entityId) {
        AtomicReference<CompoundTag> inspector = new AtomicReference<>();
        boolean grant =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    var player = server.getPlayerList().getPlayers().getFirst();
                                    if (player.permissions()
                                            .hasPermission(Permissions.COMMANDS_GAMEMASTER))
                                        return false;
                                    server.getPlayerList()
                                            .op(
                                                    player.nameAndId(),
                                                    Optional.of(
                                                            net.minecraft.server.permissions
                                                                    .LevelBasedPermissionSet
                                                                    .GAMEMASTER),
                                                    Optional.empty());
                                    return true;
                                });
        try {
            context.waitFor(
                    client ->
                            client.player
                                    .permissions()
                                    .hasPermission(Permissions.COMMANDS_GAMEMASTER));
            context.runOnClient(
                    client -> {
                        if (!client.player
                                .permissions()
                                .hasPermission(Permissions.COMMANDS_GAMEMASTER))
                            throw new AssertionError(
                                    "The vanilla query fixture requires gamemaster permission");
                        var tracker = PocketClient.entityData().owners();
                        tracker.requestRemote(client, client.level.getEntity(entityId));
                        if (!tracker.queriesPending())
                            throw new AssertionError(
                                    "Owner queries must wait for the server response");
                        client.getConnection()
                                .getDebugQueryHandler()
                                .queryEntityTag(entityId, inspector::set);
                    });
            context.waitFor(
                    client ->
                            !PocketClient.entityData().owners().queriesPending()
                                    && inspector.get() != null,
                    100);
            context.runOnClient(
                    client -> {
                        if (!inspector
                                .get()
                                .read("Owner", UUIDUtil.CODEC)
                                .filter(client.player.getUUID()::equals)
                                .isPresent()) {
                            throw new AssertionError(
                                    "Owner refresh must preserve concurrent vanilla inspector queries");
                        }
                    });
        } finally {
            if (grant)
                game.getServer()
                        .runOnServer(
                                server ->
                                        server.getPlayerList()
                                                .deop(
                                                        server.getPlayerList()
                                                                .getPlayers()
                                                                .getFirst()
                                                                .nameAndId()));
        }
    }
}
