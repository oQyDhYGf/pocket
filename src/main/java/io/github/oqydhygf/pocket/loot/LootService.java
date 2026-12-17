package io.github.oqydhygf.pocket.loot;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.sync.ServerSync;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;

/**
 * Answers the entity encyclopedia's drop requests. Loot tables change only on a data-pack reload,
 * so each type is worked out once per reload and shared by every player. Each is worked out at the
 * world spawn, so the first player to ask never decides what a table depending on place shows.
 * Requests are answered right away rather than at the end of a tick: a singleplayer world is paused
 * while the encyclopedia is open, and paused servers do not tick. A report takes a few milliseconds
 * and is cached, so even every type at once costs little.
 */
public final class LootService {
    // Touched on the server thread only.
    private static final Map<EntityType<?>, SyncPayloads.LootReport> reports = new HashMap<>();

    private LootService() {}

    public static void register() {
        ServerPlayNetworking.registerGlobalReceiver(
                SyncPayloads.LootRequest.TYPE,
                (request, context) -> {
                    var player = context.player();
                    if (!ServerPlayNetworking.canSend(player, SyncPayloads.LootReport.TYPE)
                            || !ServerSync.access(player).loot()) return;
                    var report =
                            reports.computeIfAbsent(
                                    request.entityType(), type -> report(context.server(), type));
                    ServerPlayNetworking.send(player, report);
                });
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register(
                (server, resources, success) -> {
                    reports.clear();
                    for (ServerPlayer player : server.getPlayerList().getPlayers())
                        if (ServerPlayNetworking.canSend(player, SyncPayloads.LootReset.TYPE))
                            ServerPlayNetworking.send(player, SyncPayloads.LootReset.INSTANCE);
                });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> reports.clear());
    }

    private static SyncPayloads.LootReport report(MinecraftServer server, EntityType<?> type) {
        ServerLevel level = server.findRespawnDimension();
        Vec3 origin = Vec3.atBottomCenterOf(level.getRespawnData().pos());
        try {
            var report = LootCalculator.report(level, origin, type);
            if (report.sendable(server.registryAccess())) return report;
            Pocket.LOGGER.warn("Drops for {} are too large to send", EntityType.getKey(type));
        } catch (RuntimeException exception) {
            // A broken modded table must not disconnect the player.
            Pocket.LOGGER.warn(
                    "Could not work out drops for {}", EntityType.getKey(type), exception);
        }
        return SyncPayloads.LootReport.none(type);
    }
}
