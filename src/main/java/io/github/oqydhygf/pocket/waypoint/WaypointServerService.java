package io.github.oqydhygf.pocket.waypoint;

import io.github.oqydhygf.pocket.Operators;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.map.MapServerConfig;
import io.github.oqydhygf.pocket.map.MapServerService;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

/**
 * Server half of shared waypoint sync. Keeps authoritative state per server world in {@code
 * data/pocket-shared-waypoints.json}, validates and rate-limits every mutation, and pushes access
 * updates, snapshots, and incremental deltas only to Pocket clients. All state apart from the file
 * writer is touched on the server thread only.
 */
public final class WaypointServerService {
    private static final String FILE_NAME = "pocket-shared-waypoints.json";

    private record ClientAccess(
            WaypointPayloads.Access access, boolean toldAccess, boolean sentSnapshot) {}

    private static final class Session {
        final Path file;
        final SharedWaypointRegistry registry = new SharedWaypointRegistry();
        final ExecutorService saver =
                Executors.newSingleThreadExecutor(
                        Thread.ofPlatform().daemon().name("pocket-shared-waypoint-save").factory());

        private record Save(long revision, List<SharedWaypoint> waypoints) {}

        private final AtomicReference<Save> pending = new AtomicReference<>();

        Session(Path file) {
            this.file = file;
        }

        void saveAsync() {
            // Only the newest state needs writing while another save is in flight.
            Save next = new Save(registry.revision(), registry.all());
            if (pending.getAndSet(next) != null) return;
            saver.execute(
                    () -> {
                        Save save = pending.getAndSet(null);
                        String json = WaypointJson.writeShared(save.revision(), save.waypoints());
                        registry.saveJson(file, json, Pocket.LOGGER::warn);
                    });
        }

        void close() {
            // No more mutations after SERVER_STOPPED. Drain before another world can open.
            saver.close();
        }
    }

    private static final Map<ServerGamePacketListenerImpl, ClientAccess> clients = new HashMap<>();
    private static final Map<ServerGamePacketListenerImpl, WaypointRateLimiter> rateLimiters =
            new HashMap<>();
    private static @Nullable Session activeSession;

    private WaypointServerService() {}

    public static void register() {
        WaypointPayloads.register();
        ServerLifecycleEvents.SERVER_STARTING.register(WaypointServerService::onServerStarting);
        ServerLifecycleEvents.SERVER_STOPPED.register(WaypointServerService::onServerStopped);
        ServerPlayConnectionEvents.DISCONNECT.register(
                (handler, server) ->
                        server.execute(
                                () -> {
                                    clients.remove(handler);
                                    rateLimiters.remove(handler);
                                }));
        ServerTickEvents.END_SERVER_TICK.register(WaypointServerService::updateAccess);

        ServerPlayNetworking.registerGlobalReceiver(
                WaypointPayloads.Create.TYPE,
                (payload, context) -> handleCreate(context.server(), context.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(
                WaypointPayloads.Update.TYPE,
                (payload, context) -> handleUpdate(context.server(), context.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(
                WaypointPayloads.Delete.TYPE,
                (payload, context) -> handleDelete(context.server(), context.player(), payload));
    }

    private static void onServerStarting(MinecraftServer server) {
        clients.clear();
        rateLimiters.clear();
        Path file = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(FILE_NAME);
        Session session = new Session(file);
        session.registry.load(file, Pocket.LOGGER::warn);
        activeSession = session;
    }

    private static void onServerStopped(MinecraftServer server) {
        clients.clear();
        rateLimiters.clear();
        Session session = activeSession;
        activeSession = null;
        if (session != null) {
            session.close();
            session.registry.clear();
        }
    }

    /** Called when server config changes so clients receive updated access/snapshots right away. */
    public static void onConfigChanged(@Nullable MinecraftServer server) {
        if (server != null) updateAccess(server);
    }

    private static WaypointPayloads.Access accessOf(MapServerConfig cfg, boolean operator) {
        if (!cfg.waypointSync(operator)) return WaypointPayloads.Access.NONE;
        return new WaypointPayloads.Access(true, cfg.maxSharedWaypoints, operator);
    }

    private static void updateAccess(MinecraftServer server) {
        Session session = activeSession;
        if (session == null) return;
        MapServerConfig cfg = MapServerService.config();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            ServerGamePacketListenerImpl connection = player.connection;
            boolean operator = Operators.isOperator(player);
            WaypointPayloads.Access now = accessOf(cfg, operator);
            ClientAccess before = clients.get(connection);
            boolean canSendAccess =
                    ServerPlayNetworking.canSend(player, WaypointPayloads.Access.TYPE);
            boolean canSendSnapshot =
                    ServerPlayNetworking.canSend(player, WaypointPayloads.Snapshot.TYPE);

            boolean accessChanged = before == null || !before.access().equals(now);
            boolean needAccess = accessChanged || !before.toldAccess();
            boolean needSnapshot =
                    now.allowed()
                            && (before == null
                                    || !before.access().allowed()
                                    || !before.sentSnapshot());

            boolean toldAccess = !accessChanged && before.toldAccess();
            if (needAccess && canSendAccess) {
                ServerPlayNetworking.send(player, now);
                toldAccess = true;
            }
            boolean sentSnapshot = now.allowed() && !needSnapshot;
            if (needSnapshot && canSendSnapshot) {
                ServerPlayNetworking.send(player, session.registry.snapshot());
                sentSnapshot = true;
            }
            clients.put(connection, new ClientAccess(now, toldAccess, sentSnapshot));
        }
    }

    private static boolean checkRateAndAccess(
            ServerPlayer player, UUID waypointId, MapServerConfig cfg, boolean operator) {
        long now = System.nanoTime();
        WaypointRateLimiter limiter =
                rateLimiters.computeIfAbsent(
                        player.connection, ignored -> new WaypointRateLimiter(now));
        if (!limiter.tryAcquire(now)) {
            if (limiter.shouldNotify(now)) {
                sendError(
                        player,
                        waypointId,
                        WaypointPayloads.ERROR_RATE_LIMITED,
                        "Too many waypoint changes. Slow down.");
            }
            return false;
        }
        if (!cfg.allowWaypointSync) {
            sendError(
                    player,
                    waypointId,
                    WaypointPayloads.ERROR_DISABLED,
                    "Shared waypoints are disabled on this server.");
            return false;
        }
        if (cfg.waypointSyncOperatorsOnly && !operator) {
            sendError(
                    player,
                    waypointId,
                    WaypointPayloads.ERROR_OPS_ONLY,
                    "Only operators may change shared waypoints.");
            return false;
        }
        return true;
    }

    private static void handleCreate(
            MinecraftServer server, ServerPlayer player, WaypointPayloads.Create payload) {
        Session session = activeSession;
        if (session == null) return;
        MapServerConfig cfg = MapServerService.config();
        boolean operator = Operators.isOperator(player);
        if (!checkRateAndAccess(player, payload.id(), cfg, operator)) return;
        SharedWaypointRegistry.Outcome outcome =
                session.registry.create(
                        payload.id(),
                        payload.name(),
                        payload.dimension().toString(),
                        payload.x(),
                        payload.y(),
                        payload.z(),
                        payload.color(),
                        player.getUUID(),
                        player.getScoreboardName(),
                        System.currentTimeMillis(),
                        cfg.maxSharedWaypoints);
        if (!outcome.ok()) {
            sendError(player, payload.id(), outcome.errorReason(), outcome.errorMessage());
            return;
        }
        session.saveAsync();
        broadcast(server, new WaypointPayloads.Upsert(outcome.waypoint()));
    }

    private static void handleUpdate(
            MinecraftServer server, ServerPlayer player, WaypointPayloads.Update payload) {
        Session session = activeSession;
        if (session == null) return;
        MapServerConfig cfg = MapServerService.config();
        boolean operator = Operators.isOperator(player);
        if (!checkRateAndAccess(player, payload.id(), cfg, operator)) return;
        SharedWaypointRegistry.Outcome outcome =
                session.registry.update(
                        payload.id(),
                        payload.name(),
                        payload.dimension().toString(),
                        payload.x(),
                        payload.y(),
                        payload.z(),
                        payload.color(),
                        player.getUUID(),
                        operator);
        if (!outcome.ok()) {
            sendError(player, payload.id(), outcome.errorReason(), outcome.errorMessage());
            return;
        }
        if (outcome.changed()) {
            session.saveAsync();
            broadcast(server, new WaypointPayloads.Upsert(outcome.waypoint()));
        }
    }

    private static void handleDelete(
            MinecraftServer server, ServerPlayer player, WaypointPayloads.Delete payload) {
        Session session = activeSession;
        if (session == null) return;
        MapServerConfig cfg = MapServerService.config();
        boolean operator = Operators.isOperator(player);
        if (!checkRateAndAccess(player, payload.id(), cfg, operator)) return;
        SharedWaypointRegistry.Outcome outcome =
                session.registry.delete(payload.id(), player.getUUID(), operator);
        if (!outcome.ok()) {
            sendError(player, payload.id(), outcome.errorReason(), outcome.errorMessage());
            return;
        }
        session.saveAsync();
        broadcast(server, new WaypointPayloads.Remove(outcome.revision(), payload.id()));
    }

    private static void broadcast(MinecraftServer server, CustomPacketPayload payload) {
        for (ServerPlayer target : server.getPlayerList().getPlayers()) {
            ClientAccess state = clients.get(target.connection);
            if (state != null
                    && state.access().allowed()
                    && state.sentSnapshot()
                    && ServerPlayNetworking.canSend(target, payload.type())) {
                ServerPlayNetworking.send(target, payload);
            }
        }
    }

    private static void sendError(
            ServerPlayer player, UUID waypointId, byte reason, String message) {
        if (ServerPlayNetworking.canSend(player, WaypointPayloads.Error.TYPE)) {
            ServerPlayNetworking.send(
                    player, new WaypointPayloads.Error(waypointId, reason, message));
        }
    }
}
