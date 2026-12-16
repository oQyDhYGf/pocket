package io.github.oqydhygf.pocket.sync;

import io.github.oqydhygf.pocket.Operators;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.map.MapServerConfig;
import io.github.oqydhygf.pocket.map.MapServerService;
import io.github.oqydhygf.pocket.visualization.ExplosionKind;
import io.github.oqydhygf.pocket.visualization.ExposureSamples;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Server half of the optional sync. All state is touched on the server thread only. */
public final class ServerSync {
    /** Matches the client's retained exposure budget; vanilla only sends explosions within 64. */
    private static final int MAX_EXPOSURE_POINTS = 32_768;

    private static final int MAX_EXPOSED_ENTITIES = 256;

    /**
     * Rays per server tick across every explosion, so TNT chains cannot multiply the cost. It
     * matches the client's capture budget per tick, which bounds what a client can display.
     */
    private static final int MAX_EXPOSURE_POINTS_PER_TICK = 8_192;

    /**
     * Entities reported to a player who is not an operator, per list (inspected, then tracked).
     * Each costs up to about 150 bytes a tick while it changes; operators get the client's whole
     * watch, {@link SyncPayloads#MAX_WATCHED} per list.
     */
    static final int MAX_PLAYER_WATCHED = 256;

    private static final double EXPLOSION_PACKET_DISTANCE_SQUARED = 4096;
    // Keyed by connection: unlike the player object, it survives respawns and dimension changes.
    private static final Map<ServerGamePacketListenerImpl, EntityWatch> watchers = new HashMap<>();
    // What each watching client holds, kept across watch changes so they cost no full report.
    private static final Map<ServerGamePacketListenerImpl, SentEntities> sentEntities =
            new HashMap<>();
    private static final Map<ServerGamePacketListenerImpl, BlockWatch<SyncPayloads.Pistons>>
            pistonWatchers = new HashMap<>();
    private static final Map<ServerGamePacketListenerImpl, BlockWatch<SyncPayloads.Shulkers>>
            shulkerWatchers = new HashMap<>();
    // What each player may get this tick, and whether their client was told.
    private static final Map<ServerGamePacketListenerImpl, Granted> granted = new HashMap<>();
    private static boolean windCharged;
    private static int exposureBudget = MAX_EXPOSURE_POINTS_PER_TICK;
    private static boolean explosionFailureReported;

    private ServerSync() {}

    private record Granted(SyncPayloads.Access access, boolean told) {}

    /**
     * A client's entity watch, prepared once when it arrives: repeats are dropped (each would cost
     * a lookup and a copy every tick) and inspected entities are taken out of the tracked ones.
     * Players who are not operators get the first {@code playerLimit} of each list only, so they
     * have lists of their own.
     */
    record EntityWatch(
            boolean exposure,
            int[] inspected,
            int[] trackedOnly,
            int[] playerInspected,
            int[] playerTrackedOnly) {
        static EntityWatch of(SyncPayloads.Watch watch) {
            return of(watch, MAX_PLAYER_WATCHED);
        }

        static EntityWatch of(SyncPayloads.Watch watch, int playerLimit) {
            int[] inspected = Arrays.stream(watch.inspected()).distinct().toArray();
            int[] tracked = Arrays.stream(watch.tracked()).distinct().toArray();
            int[] playerInspected =
                    Arrays.copyOf(inspected, Math.min(playerLimit, inspected.length));
            int[] playerTracked = without(tracked, playerInspected);
            return new EntityWatch(
                    watch.exposure(),
                    inspected,
                    without(tracked, inspected),
                    playerInspected,
                    Arrays.copyOf(playerTracked, Math.min(playerLimit, playerTracked.length)));
        }

        private static int[] without(int[] ids, int[] excluded) {
            IntOpenHashSet skip = new IntOpenHashSet(excluded);
            return Arrays.stream(ids).filter(id -> !skip.contains(id)).toArray();
        }

        boolean wantsEntities() {
            return inspected.length + trackedOnly.length > 0;
        }
    }

    /**
     * A client's piston or shulker watch, grouped by chunk so each chunk is checked once, and the
     * report it was last sent, so an unchanged one is not sent again.
     */
    static final class BlockWatch<T> {
        final Identifier dimension;
        final Long2ObjectMap<List<BlockPos>> byChunk;
        @Nullable T lastSent;

        BlockWatch(Identifier dimension, List<BlockPos> positions) {
            this.dimension = dimension;
            this.byChunk = byChunk(positions);
        }
    }

    /** Distinct positions grouped by chunk, in their original order. */
    static Long2ObjectMap<List<BlockPos>> byChunk(List<BlockPos> positions) {
        Long2ObjectMap<List<BlockPos>> chunks = new Long2ObjectLinkedOpenHashMap<>();
        for (BlockPos pos : new LinkedHashSet<>(positions))
            chunks.computeIfAbsent(ChunkPos.pack(pos), ignored -> new ArrayList<>()).add(pos);
        return chunks;
    }

    public static void register() {
        SyncPayloads.register();
        ServerPlayNetworking.registerGlobalReceiver(
                SyncPayloads.Watch.TYPE,
                (watch, context) -> {
                    var connection = context.player().connection;
                    EntityWatch entities = EntityWatch.of(watch);
                    if (entities.exposure() || entities.wantsEntities())
                        watchers.put(connection, entities);
                    else watchers.remove(connection);
                    // A new tracker starts with a full report, which also replaces whatever the
                    // client holds when it asked for a fresh start.
                    if (watch.fresh() || !entities.wantsEntities()) sentEntities.remove(connection);
                });
        // A new watch always gets a report, even one equal to the last.
        ServerPlayNetworking.registerGlobalReceiver(
                SyncPayloads.WatchPistons.TYPE,
                (watch, context) -> {
                    if (watch.positions().isEmpty())
                        pistonWatchers.remove(context.player().connection);
                    else
                        pistonWatchers.put(
                                context.player().connection,
                                new BlockWatch<>(watch.dimension(), watch.positions()));
                });
        ServerPlayNetworking.registerGlobalReceiver(
                SyncPayloads.WatchShulkers.TYPE,
                (watch, context) -> {
                    if (watch.positions().isEmpty())
                        shulkerWatchers.remove(context.player().connection);
                    else
                        shulkerWatchers.put(
                                context.player().connection,
                                new BlockWatch<>(watch.dimension(), watch.positions()));
                });
        // Fabric may fire this on the network thread, while ticks iterate these maps.
        ServerPlayConnectionEvents.DISCONNECT.register(
                (handler, server) ->
                        server.execute(
                                () -> {
                                    watchers.remove(handler);
                                    sentEntities.remove(handler);
                                    pistonWatchers.remove(handler);
                                    shulkerWatchers.remove(handler);
                                    granted.remove(handler);
                                }));
        ServerLifecycleEvents.SERVER_STOPPED.register(
                server -> {
                    watchers.clear();
                    sentEntities.clear();
                    pistonWatchers.clear();
                    shulkerWatchers.clear();
                    granted.clear();
                });
        ServerTickEvents.START_SERVER_TICK.register(
                server -> exposureBudget = MAX_EXPOSURE_POINTS_PER_TICK);
        ServerTickEvents.END_SERVER_TICK.register(ServerSync::updateAccess);
        ServerTickEvents.END_SERVER_TICK.register(ServerSync::sendEntities);
        ServerTickEvents.END_SERVER_TICK.register(ServerSync::sendPistons);
        ServerTickEvents.END_SERVER_TICK.register(ServerSync::sendShulkers);
    }

    /** What the server's settings let this player get now. */
    static SyncPayloads.Access accessOf(MapServerConfig cfg, boolean operator) {
        return new SyncPayloads.Access(
                cfg.entitySync(operator), cfg.explosionSync(operator), cfg.lootSync(operator));
    }

    /**
     * What this player may get, as worked out at the end of the last tick, so every feature and the
     * client's notice agree.
     */
    public static SyncPayloads.Access access(ServerPlayer player) {
        Granted known = granted.get(player.connection);
        return known != null
                ? known.access()
                : accessOf(MapServerService.config(), Operators.isOperator(player));
    }

    /**
     * Works out each player's access, which the config and operator status decide, and tells
     * clients when it changes. A client that loses entity data is sent a report that empties it, so
     * it never shows what it held as current.
     */
    private static void updateAccess(MinecraftServer server) {
        MapServerConfig cfg = MapServerService.config();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            var connection = player.connection;
            SyncPayloads.Access now = accessOf(cfg, Operators.isOperator(player));
            Granted before = granted.get(connection);
            // Channels finish negotiating after joining, so a client may only now be reachable.
            boolean tell = ServerPlayNetworking.canSend(player, SyncPayloads.Access.TYPE);
            if (before != null && before.access().equals(now) && (before.told() || !tell)) continue;
            if (before != null && before.access().entities() && !now.entities()) {
                SentEntities sent = sentEntities.get(connection);
                if (sent != null
                        && ServerPlayNetworking.canSend(player, SyncPayloads.Entities.TYPE))
                    ServerPlayNetworking.send(
                            player, sent.report(player.level().getGameTime(), List.of()));
            }
            if (tell) ServerPlayNetworking.send(player, now);
            granted.put(connection, new Granted(now, tell));
        }
    }

    /**
     * The watched positions in chunks this player can see. A request must neither load a chunk nor
     * reveal blocks the client cannot see.
     */
    private static void forVisible(
            ServerPlayer player,
            ServerLevel level,
            BlockWatch<?> watch,
            Consumer<BlockPos> action) {
        for (var chunk : watch.byChunk.long2ObjectEntrySet()) {
            int x = ChunkPos.getX(chunk.getLongKey()), z = ChunkPos.getZ(chunk.getLongKey());
            if (level.getChunkSource().getChunkNow(x, z) == null
                    || !PlayerLookup.tracking(level, new ChunkPos(x, z)).contains(player)) continue;
            chunk.getValue().forEach(action);
        }
    }

    /** Sends a report unless the client already has an equal one for this watch. */
    private static <T extends CustomPacketPayload> void sendChanged(
            ServerPlayer player, BlockWatch<T> watch, T report) {
        if (report.equals(watch.lastSent)) return;
        watch.lastSent = report;
        ServerPlayNetworking.send(player, report);
    }

    private static <P extends CustomPacketPayload, S> void sendBlockWatches(
            Map<ServerGamePacketListenerImpl, BlockWatch<P>> blockWatchers,
            CustomPacketPayload.Type<P> type,
            BiFunction<ServerLevel, BlockPos, S> snapshot,
            BiFunction<Identifier, List<S>, P> packet) {
        blockWatchers.forEach(
                (connection, watch) -> {
                    ServerPlayer player = connection.player;
                    ServerLevel level = player.level();
                    if (!level.dimension().identifier().equals(watch.dimension)
                            || !ServerPlayNetworking.canSend(player, type)) return;
                    // Empties what the client holds once, then sends nothing more.
                    if (!access(player).entities()) {
                        sendChanged(player, watch, packet.apply(watch.dimension, List.of()));
                        return;
                    }
                    var snapshots = new ArrayList<S>();
                    forVisible(
                            player,
                            level,
                            watch,
                            pos -> {
                                S entry = snapshot.apply(level, pos);
                                if (entry != null) snapshots.add(entry);
                            });
                    sendChanged(
                            player, watch, packet.apply(watch.dimension, List.copyOf(snapshots)));
                });
    }

    private static void sendShulkers(MinecraftServer server) {
        sendBlockWatches(
                shulkerWatchers,
                SyncPayloads.Shulkers.TYPE,
                (level, pos) -> {
                    if (!(level.getBlockEntity(pos) instanceof ShulkerBoxBlockEntity shulker))
                        return null;
                    var state = level.getBlockState(pos);
                    return new SyncPayloads.Shulker(pos, state, shulker.getBoundingBox(state));
                },
                SyncPayloads.Shulkers::new);
    }

    private static void sendPistons(MinecraftServer server) {
        // The client keeps the last report, so a frozen piston needs no repeats.
        sendBlockWatches(
                pistonWatchers,
                SyncPayloads.Pistons.TYPE,
                (level, pos) -> {
                    if (!(level.getBlockEntity(pos) instanceof PistonMovingBlockEntity piston))
                        return null;
                    var data = piston.getUpdateTag(level.registryAccess());
                    // Vanilla saves progressO for animation. A collision query uses progress.
                    data.putFloat("progress", piston.getProgress(1));
                    return new SyncPayloads.Piston(pos, data);
                },
                SyncPayloads.Pistons::new);
    }

    private static void sendEntities(MinecraftServer server) {
        watchers.forEach(
                (connection, watch) -> {
                    ServerPlayer player = connection.player;
                    if (!watch.wantsEntities()
                            || !access(player).entities()
                            || !ServerPlayNetworking.canSend(player, SyncPayloads.Entities.TYPE))
                        return;
                    ServerLevel level = player.level();
                    // Owners reveal who lit TNT, threw an item or fired a projectile, which vanilla
                    // never sends. Operators can already read them with vanilla's entity data
                    // query, and hosts own the world; everyone else keeps the owners their client
                    // already knows.
                    boolean operator = Operators.isOperator(player);
                    var snapshots = new ArrayList<EntitySnapshot>();
                    for (int id : operator ? watch.inspected() : watch.playerInspected())
                        add(snapshots, player, level, id, true, operator);
                    for (int id : operator ? watch.trackedOnly() : watch.playerTrackedOnly())
                        add(snapshots, player, level, id, false, operator);
                    ServerPlayNetworking.send(
                            player,
                            sentEntities
                                    .computeIfAbsent(connection, ignored -> new SentEntities())
                                    .report(level.getGameTime(), snapshots));
                });
    }

    private static void add(
            List<EntitySnapshot> snapshots,
            ServerPlayer player,
            ServerLevel level,
            int id,
            boolean detailed,
            boolean owners) {
        Entity entity = level.getEntity(id);
        // Report only what this client is already allowed to see.
        if (entity != null && visibleTo(entity, player))
            snapshots.add(EntitySnapshot.of(entity, detailed, owners));
    }

    private static boolean visibleTo(Entity entity, ServerPlayer player) {
        return entity == player || PlayerLookup.tracking(entity).contains(player);
    }

    /** Set around vanilla's wind-charged death burst, the only source it cannot tell apart. */
    public static void windCharged(boolean active) {
        windCharged = active;
    }

    /** Explosion data captured before blocks break, then sent before each vanilla packet. */
    public static final class Capture {
        private final SyncPayloads.Explosion payload;
        private final List<Collection<ServerPlayer>> viewers;

        private Capture(SyncPayloads.Explosion payload, List<Collection<ServerPlayer>> viewers) {
            this.payload = payload;
            this.viewers = viewers;
        }

        /** Never throws: it runs inside vanilla's explosion, which must finish regardless. */
        public void sendTo(ServerPlayer player) {
            try {
                send(player);
            } catch (RuntimeException exception) {
                reportExplosionFailure(exception);
            }
        }

        private void send(ServerPlayer player) {
            if (!ServerPlayNetworking.canSend(player, SyncPayloads.Explosion.TYPE)
                    || !access(player).explosions()) return;
            EntityWatch watch = watchers.get(player.connection);
            var exposure = new ArrayList<SyncPayloads.Exposed>();
            if (watch != null && watch.exposure())
                for (int i = 0; i < payload.exposure().size(); i++) {
                    SyncPayloads.Exposed exposed = payload.exposure().get(i);
                    if (exposed.id() == player.getId() || viewers.get(i).contains(player))
                        exposure.add(exposed);
                }
            ServerPlayNetworking.send(
                    player,
                    new SyncPayloads.Explosion(
                            payload.center(),
                            payload.radius(),
                            payload.kind(),
                            payload.source(),
                            List.copyOf(exposure)));
        }
    }

    /**
     * Returns null when no nearby player has this mod; vanilla clients cost nothing extra. Never
     * throws: it runs inside vanilla's explosion, which must happen even if sampling fails (a
     * modded entity's hooks, say); the explosion then just goes without Pocket's data.
     */
    public static @Nullable Capture capture(ServerLevel level, ServerExplosion explosion) {
        try {
            return sample(level, explosion);
        } catch (RuntimeException exception) {
            reportExplosionFailure(exception);
            return null;
        }
    }

    /** Logs the first failure only, so a TNT-heavy build cannot flood the log. */
    private static void reportExplosionFailure(RuntimeException exception) {
        if (explosionFailureReported) return;
        explosionFailureReported = true;
        Pocket.LOGGER.warn(
                "Could not send explosion data to Pocket clients; explosions are unaffected",
                exception);
    }

    private static @Nullable Capture sample(ServerLevel level, ServerExplosion explosion) {
        boolean charged = windCharged;
        windCharged = false;
        Vec3 center = explosion.center();
        boolean any = false;
        var exposureViewers = new ArrayList<ServerPlayer>();
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(center) >= EXPLOSION_PACKET_DISTANCE_SQUARED
                    || !ServerPlayNetworking.canSend(player, SyncPayloads.Explosion.TYPE)
                    || !access(player).explosions()) continue;
            any = true;
            EntityWatch watch = watchers.get(player.connection);
            if (watch != null && watch.exposure()) exposureViewers.add(player);
        }
        if (!any) return null;
        Entity source = explosion.getDirectSourceEntity();
        ExplosionKind kind =
                charged
                        ? ExplosionKind.WIND_CHARGED
                        : source == null ? ExplosionKind.OTHER : ExplosionKind.of(source.getType());
        var exposed = new ArrayList<SyncPayloads.Exposed>();
        var viewers = new ArrayList<Collection<ServerPlayer>>();
        if (!exposureViewers.isEmpty())
            sampleExposure(level, explosion, source, exposureViewers, exposed, viewers);
        return new Capture(
                new SyncPayloads.Explosion(
                        center,
                        explosion.radius(),
                        kind,
                        sourceBox(source, kind, center),
                        List.copyOf(exposed)),
                List.copyOf(viewers));
    }

    /**
     * The source's hitbox, anchored so its origin sits on the explosion point. A wind charge that
     * hits a block explodes 0.25 out from the face while the entity itself stops on the face; the
     * hint shows it at the explosion, as the client-side estimate does. Other vanilla sources
     * already explode at their origin, so their boxes are unchanged.
     */
    private static @Nullable AABB sourceBox(
            @Nullable Entity source, ExplosionKind kind, Vec3 center) {
        if (source == null) return null;
        AABB box = source.getBoundingBox();
        if (!ExplosionKind.anchored(source, kind)) return box;
        Vec3 origin = source.position().add(0, ExplosionKind.originOffset(source, kind), 0);
        return box.move(center.subtract(origin));
    }

    /**
     * Mirrors ServerExplosion.hurtEntities' selection and getSeenPercent's rays, only for entities
     * a watching player can see, within the shared per-tick budget.
     */
    private static void sampleExposure(
            ServerLevel level,
            ServerExplosion explosion,
            @Nullable Entity source,
            List<ServerPlayer> watching,
            List<SyncPayloads.Exposed> exposed,
            List<Collection<ServerPlayer>> viewers) {
        float radius = explosion.radius();
        if (radius < 1.0E-5F || exposureBudget <= 0) return;
        Vec3 center = explosion.center();
        float doubleRadius = radius * 2.0F;
        var area =
                new AABB(
                        Mth.floor(center.x - doubleRadius - 1.0),
                        Mth.floor(center.y - doubleRadius - 1.0),
                        Mth.floor(center.z - doubleRadius - 1.0),
                        Mth.floor(center.x + doubleRadius + 1.0),
                        Mth.floor(center.y + doubleRadius + 1.0),
                        Mth.floor(center.z + doubleRadius + 1.0));
        List<Entity> candidates =
                level.getEntities(source, area).stream()
                        .filter(entity -> !entity.ignoreExplosion(explosion))
                        .filter(
                                entity ->
                                        Math.sqrt(entity.distanceToSqr(center)) / doubleRadius
                                                <= 1.0)
                        .sorted(Comparator.comparingDouble(entity -> entity.distanceToSqr(center)))
                        .limit(MAX_EXPOSED_ENTITIES)
                        .toList();
        int budget = Math.min(MAX_EXPOSURE_POINTS, exposureBudget);
        for (Entity entity : candidates) {
            Collection<ServerPlayer> tracking = PlayerLookup.tracking(entity);
            if (watching.stream()
                    .noneMatch(player -> player == entity || tracking.contains(player))) continue;
            AABB box = entity.getBoundingBox();
            List<Vec3> points = ExposureSamples.points(box, budget);
            if (points.isEmpty()) continue;
            budget -= points.size();
            exposureBudget -= points.size();
            var bits = new BitSet(points.size());
            for (int i = 0; i < points.size(); i++)
                if (level.clip(
                                        new ClipContext(
                                                points.get(i),
                                                center,
                                                ClipContext.Block.COLLIDER,
                                                ClipContext.Fluid.NONE,
                                                entity))
                                .getType()
                        == HitResult.Type.MISS) bits.set(i);
            exposed.add(
                    new SyncPayloads.Exposed(
                            entity.getId(),
                            entity.getType(),
                            entity.position(),
                            box,
                            points.size(),
                            bits));
            viewers.add(tracking);
        }
    }
}
