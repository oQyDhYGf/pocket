package io.github.oqydhygf.pocket.client.sync;

import io.github.oqydhygf.pocket.sync.EntitySnapshot;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Exact server state, available only when the server runs this mod (always in singleplayer).
 * Callers fall back to their client-side estimates whenever a value is missing.
 */
public final class ServerData {
    public record TimedBox(long tick, AABB box) {}

    private record PistonShape(PistonMovingBlockEntity subject, PistonMovingBlockEntity snapshot) {}

    private record ShulkerShape(
            ShulkerBoxBlockEntity subject, BlockState state, AABB box, VoxelShape shape) {}

    /** Never active; used by components created outside the running client, such as tests. */
    public static final ServerData INACTIVE = new ServerData();

    private static final int MAX_PENDING_EXPLOSIONS = 16;
    private static final int MAX_PENDING_BOXES = 64;

    // Keyed by UUID: unlike IDs, it exists before an entity joins a level and is never reused.
    // Mirrors what the server knows this client holds: only its reports change it (reads filter
    // out entities no longer watched), so each report can carry only what changed.
    private final Map<UUID, EntitySnapshot> snapshots = new HashMap<>();
    // Set when the snapshots are forgotten here: reports are ignored until a full one arrives.
    private boolean awaitingFullReport = true;
    private Set<UUID> watched = Set.of();
    private Set<UUID> historyWatched = Set.of();
    private final Map<UUID, ArrayDeque<TimedBox>> boxes = new HashMap<>();
    private final ArrayDeque<SyncPayloads.Explosion> explosions = new ArrayDeque<>();
    private SyncPayloads.Watch sent;
    // The sent watch's lists, sorted, for comparisons that ignore their (priority) order.
    private int[] sentTracked, sentInspected;
    private SyncPayloads.WatchPistons sentPistons;
    private SyncPayloads.WatchShulkers sentShulkers;
    private final Map<BlockPos, PistonShape> pistons = new HashMap<>();
    private Map<BlockPos, ShulkerShape> shulkers = new HashMap<>();
    private ClientLevel world;
    private long gameTime;
    // Loot tables are the same in every dimension, so reports last until a reload or disconnecting.
    private final Map<EntityType<?>, SyncPayloads.LootReport> loot = new HashMap<>();
    private final Set<EntityType<?>> lootRequested = new HashSet<>();

    /** The connection the drops and requests belong to; another connection starts over. */
    private Object lootConnection;

    // What the server's settings let this player get; servers that never say allow everything.
    private SyncPayloads.Access access = SyncPayloads.Access.ALL;

    public void register() {
        ClientPlayNetworking.registerGlobalReceiver(
                SyncPayloads.Entities.TYPE, (payload, context) -> receive(payload));
        ClientPlayNetworking.registerGlobalReceiver(
                SyncPayloads.Pistons.TYPE, (payload, context) -> receive(payload));
        ClientPlayNetworking.registerGlobalReceiver(
                SyncPayloads.Shulkers.TYPE, (payload, context) -> receive(payload));
        ClientPlayNetworking.registerGlobalReceiver(
                SyncPayloads.Explosion.TYPE,
                (payload, context) -> {
                    explosions.addLast(payload);
                    while (explosions.size() > MAX_PENDING_EXPLOSIONS) explosions.removeFirst();
                });
        ClientPlayNetworking.registerGlobalReceiver(
                SyncPayloads.LootReport.TYPE,
                (payload, context) -> loot.put(payload.entityType(), payload));
        ClientPlayNetworking.registerGlobalReceiver(
                SyncPayloads.LootReset.TYPE,
                (payload, context) -> {
                    loot.clear();
                    lootRequested.clear();
                });
        ClientPlayNetworking.registerGlobalReceiver(
                SyncPayloads.Access.TYPE, (payload, context) -> receive(payload));
        // Fabric may fire this on the network thread, while the client thread reads these maps.
        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) ->
                        client.execute(
                                () -> {
                                    reset(null);
                                    loot.clear();
                                    lootRequested.clear();
                                    lootConnection = null;
                                    access = SyncPayloads.Access.ALL;
                                }));
    }

    /** Applies what the server now lets this player get, dropping data it no longer may. */
    void receive(SyncPayloads.Access next) {
        SyncPayloads.Access before = access;
        access = next;
        if (before.entities() != next.entities()) {
            // Watch again from scratch: with nothing while denied, with everything once allowed.
            forgetSnapshots();
            watched = Set.of();
            historyWatched = Set.of();
            sentPistons = null;
            sentShulkers = null;
            pistons.clear();
            shulkers.clear();
        }
        if (before.explosions() != next.explosions()) {
            explosions.clear();
            // The watch carries whether to sample exposure.
            sent = null;
        }
        // Requests made while denied went unanswered; ask again once allowed.
        if (!before.loot() && next.loot()) lootRequested.clear();
    }

    /** What the server's settings let this player get. */
    public SyncPayloads.Access access() {
        return access;
    }

    /** True while connected to a server that accepts this mod's requests. */
    public boolean active() {
        if (this == INACTIVE || Minecraft.getInstance().getConnection() == null) return false;
        try {
            return ClientPlayNetworking.canSend(SyncPayloads.Watch.TYPE);
        } catch (IllegalStateException exception) {
            return false;
        }
    }

    /** True while connected to a server that answers drop requests, its settings aside. */
    public boolean lootServer() {
        if (this == INACTIVE || Minecraft.getInstance().getConnection() == null) return false;
        try {
            return ClientPlayNetworking.canSend(SyncPayloads.LootRequest.TYPE);
        } catch (IllegalStateException exception) {
            return false;
        }
    }

    /** True while connected to a server that answers this player's drop requests. */
    public boolean lootAvailable() {
        return access.loot() && lootServer();
    }

    /** The server's drops for a type, asking for them the first time; null until they arrive. */
    public SyncPayloads.@Nullable LootReport loot(EntityType<?> type) {
        // A request the last world never answered must not stop this one from asking.
        Object connection = Minecraft.getInstance().getConnection();
        if (connection != lootConnection) {
            loot.clear();
            lootRequested.clear();
            lootConnection = connection;
        }
        var report = loot.get(type);
        if (report == null && lootAvailable() && lootRequested.add(type))
            ClientPlayNetworking.send(new SyncPayloads.LootRequest(type));
        return report;
    }

    /**
     * Forgets the previous level's data once the client is in another. Run before anything reads
     * snapshots in a tick, so a portal trip never mixes the two dimensions.
     */
    public void sync(ClientLevel level) {
        if (world != level) reset(level);
    }

    private void reset(ClientLevel level) {
        world = level;
        forgetSnapshots();
        watched = Set.of();
        historyWatched = Set.of();
        explosions.clear();
        sentPistons = null;
        sentShulkers = null;
        pistons.clear();
        shulkers.clear();
        gameTime = 0;
    }

    /** Forgets every entity snapshot; the next watch asks the server to send them all again. */
    private void forgetSnapshots() {
        snapshots.clear();
        awaitingFullReport = true;
        boxes.clear();
        sent = null;
        sentTracked = sentInspected = null;
    }

    public void requestPistons(Minecraft client, Collection<BlockPos> positions) {
        var watched = prepareBlockWatch(client, positions, SyncPayloads.WatchPistons.TYPE);
        if (watched == null) return;
        var watch = new SyncPayloads.WatchPistons(world.dimension().identifier(), watched);
        if (watch.equals(sentPistons)) return;
        pistons.keySet().retainAll(watched);
        sentPistons = watch;
        ClientPlayNetworking.send(watch);
    }

    /** The positions to send on {@code channel}, or null when the server does not accept it. */
    private @Nullable List<BlockPos> prepareBlockWatch(
            Minecraft client, Collection<BlockPos> positions, CustomPacketPayload.Type<?> channel) {
        if (world != client.level) reset(client.level);
        if (world == null
                || !access.entities()
                || !active()
                || !ClientPlayNetworking.canSend(channel)) return null;
        return positions.stream().distinct().sorted().limit(SyncPayloads.MAX_WATCHED).toList();
    }

    private void receive(SyncPayloads.Pistons payload) {
        if (world == null
                || world != Minecraft.getInstance().level
                || sentPistons == null
                || !world.dimension().identifier().equals(payload.dimension())) return;
        pistons.clear();
        for (var piston : payload.pistons()) {
            var pos = piston.position();
            if (!sentPistons.positions().contains(pos)
                    || !(world.getBlockEntity(pos) instanceof PistonMovingBlockEntity subject))
                continue;
            // Query a detached copy. Never advance the real client block entity or move entities.
            var snapshot = new PistonMovingBlockEntity(pos, subject.getBlockState());
            snapshot.loadCustomOnly(
                    TagValueInput.create(
                            ProblemReporter.DISCARDING, world.registryAccess(), piston.data()));
            if (subject.getMovedState() == snapshot.getMovedState()
                    && subject.getDirection() == snapshot.getDirection()
                    && subject.isExtending() == snapshot.isExtending()
                    && subject.isSourcePiston() == snapshot.isSourcePiston())
                pistons.put(pos, new PistonShape(subject, snapshot));
        }
    }

    public @Nullable VoxelShape pistonShape(ClientLevel level, BlockPos pos) {
        if (world != level) return null;
        var piston = pistons.get(pos);
        if (piston == null || level.getBlockEntity(pos) != piston.subject()) return null;
        return piston.snapshot().getCollisionShape(level, pos);
    }

    public void requestShulkers(Minecraft client, Collection<BlockPos> positions) {
        var watched = prepareBlockWatch(client, positions, SyncPayloads.WatchShulkers.TYPE);
        if (watched == null) return;
        var watch = new SyncPayloads.WatchShulkers(world.dimension().identifier(), watched);
        if (watch.equals(sentShulkers)) return;
        shulkers.keySet().retainAll(watched);
        sentShulkers = watch;
        ClientPlayNetworking.send(watch);
    }

    private void receive(SyncPayloads.Shulkers payload) {
        if (world == null
                || world != Minecraft.getInstance().level
                || sentShulkers == null
                || !world.dimension().identifier().equals(payload.dimension())) return;
        var received = new HashMap<BlockPos, ShulkerShape>();
        for (var shulker : payload.shulkers()) {
            var pos = shulker.position();
            if (sentShulkers.positions().contains(pos)
                    && world.getBlockState(pos) == shulker.state()
                    && world.getBlockEntity(pos) instanceof ShulkerBoxBlockEntity subject) {
                var previous = shulkers.get(pos);
                received.put(
                        pos,
                        previous != null
                                        && previous.subject() == subject
                                        && previous.state() == shulker.state()
                                        && previous.box().equals(shulker.box())
                                ? previous
                                : new ShulkerShape(
                                        subject,
                                        shulker.state(),
                                        shulker.box(),
                                        Shapes.create(shulker.box())));
            }
        }
        shulkers = received;
    }

    public @Nullable VoxelShape shulkerShape(ClientLevel level, BlockPos pos) {
        if (world != level) return null;
        var shulker = shulkers.get(pos);
        return shulker == null
                        || level.getBlockEntity(pos) != shulker.subject()
                        || level.getBlockState(pos) != shulker.state()
                ? null
                : shulker.shape();
    }

    /**
     * Sends display candidates, only when they or the preferences change. Inspected entities come
     * in two groups, so callers need not join them every tick.
     */
    public void request(
            Minecraft client,
            boolean exposure,
            Collection<Entity> tracked,
            Collection<Entity> inspected,
            Collection<Entity> moreInspected) {
        if (world != client.level) reset(client.level);
        if (world == null || !active()) return;
        if (!access.entities()) tracked = inspected = moreInspected = List.of();
        if (!access.explosions()) exposure = false;
        int[] trackedOrder = ids(tracked, List.of());
        int[] inspectedOrder = ids(inspected, moreInspected);
        int[] trackedIds = sorted(trackedOrder);
        int[] inspectedIds = sorted(inspectedOrder);
        // IDs are never reused within a level, so the same IDs mean the same entities.
        if (sent != null
                && sent.exposure() == exposure
                && Arrays.equals(sentTracked, trackedIds)
                && Arrays.equals(sentInspected, inspectedIds)) return;
        // The first watch since the snapshots were forgotten asks the server to start over.
        var watch = new SyncPayloads.Watch(exposure, trackedOrder, inspectedOrder, sent == null);
        Set<UUID> requested = new HashSet<>();
        Set<UUID> history = new HashSet<>();
        for (Entity entity : tracked) {
            if (Arrays.binarySearch(trackedIds, entity.getId()) >= 0) {
                requested.add(entity.getUUID());
                history.add(entity.getUUID());
            } else if (Arrays.binarySearch(inspectedIds, entity.getId()) >= 0)
                requested.add(entity.getUUID());
        }
        for (Collection<Entity> group : List.of(inspected, moreInspected))
            for (Entity entity : group)
                if (Arrays.binarySearch(trackedIds, entity.getId()) >= 0
                        || Arrays.binarySearch(inspectedIds, entity.getId()) >= 0)
                    requested.add(entity.getUUID());
        sent = watch;
        sentTracked = trackedIds;
        sentInspected = inspectedIds;
        watched = Set.copyOf(requested);
        historyWatched = Set.copyOf(history);
        boxes.keySet().retainAll(historyWatched);
        ClientPlayNetworking.send(watch);
    }

    private static final int[] NO_IDS = new int[0];

    /** Distinct IDs in the callers' priority order, capped; the server may take the first ones. */
    private static int[] ids(Collection<Entity> first, Collection<Entity> second) {
        if (first.isEmpty() && second.isEmpty()) return NO_IDS;
        IntLinkedOpenHashSet ids = new IntLinkedOpenHashSet();
        for (Collection<Entity> group : List.of(first, second))
            for (Entity entity : group) {
                if (ids.size() >= SyncPayloads.MAX_WATCHED) break;
                ids.add(entity.getId());
            }
        return ids.toIntArray();
    }

    private static int[] sorted(int[] ids) {
        int[] sorted = ids.clone();
        Arrays.sort(sorted);
        return sorted;
    }

    private void receive(SyncPayloads.Entities payload) {
        if (world == null || world != Minecraft.getInstance().level) return;
        apply(payload);
    }

    /** Brings the held snapshots to what the server reports. */
    void apply(SyncPayloads.Entities payload) {
        if (payload.full()) {
            snapshots.clear();
            awaitingFullReport = false;
        } else if (awaitingFullReport) return;
        else {
            // Unchanged snapshots still stand, with their tick counts following the game time.
            long ticks = payload.gameTime() - gameTime;
            if (ticks != 0) snapshots.replaceAll((id, snapshot) -> snapshot.advancedBy(ticks));
            payload.removed().forEach(snapshots::remove);
        }
        gameTime = payload.gameTime();
        for (EntitySnapshot snapshot : payload.changed()) snapshots.put(snapshot.uuid(), snapshot);
        // A server following the watch never leaves more than its lists name. One that does could
        // keep adding entities forever, so drop them all and ask it to start over.
        if (snapshots.size() > SyncPayloads.MAX_SNAPSHOTS) {
            forgetSnapshots();
            return;
        }
        for (UUID id : historyWatched) {
            EntitySnapshot snapshot = snapshots.get(id);
            if (snapshot == null) continue;
            // Labels, ranges and exposure need current snapshots, not a backlog of past boxes.
            var queue = boxes.computeIfAbsent(id, uuid -> new ArrayDeque<>());
            queue.addLast(new TimedBox(payload.gameTime(), snapshot.box()));
            while (queue.size() > MAX_PENDING_BOXES) queue.removeFirst();
        }
        boxes.keySet().retainAll(snapshots.keySet());
    }

    /** How many entity snapshots are held (for tests). */
    int heldSnapshots() {
        return snapshots.size();
    }

    /** Game time of the latest server report; it advances only while the server ticks. */
    public long gameTime() {
        return gameTime;
    }

    public @Nullable EntitySnapshot snapshot(Entity entity) {
        // The local player keeps its UUID through a portal; its old snapshot is another level's.
        if (entity.level() != world || !watched.contains(entity.getUUID())) return null;
        return snapshots.get(entity.getUUID());
    }

    public EntitySnapshot.@Nullable Details details(Entity entity) {
        EntitySnapshot snapshot = snapshot(entity);
        return snapshot == null ? null : snapshot.details();
    }

    public AABB box(Entity entity) {
        var snapshot = snapshot(entity);
        return snapshot == null ? entity.getBoundingBox() : snapshot.box();
    }

    public Vec3 position(Entity entity) {
        var details = details(entity);
        return details == null ? entity.position() : details.position();
    }

    /** Server geometry stays at its reported tick; client-only estimates follow the model. */
    public Vec3 renderPosition(Entity entity, float partialTick) {
        var details = details(entity);
        return details == null ? entity.getPosition(partialTick) : details.position();
    }

    public double distanceToSqr(Entity entity, Vec3 camera) {
        var details = details(entity);
        if (details != null) return details.position().distanceToSqr(camera);
        var snapshot = snapshot(entity);
        return snapshot == null
                ? entity.distanceToSqr(camera)
                : snapshot.box().getCenter().distanceToSqr(camera);
    }

    /** Server boxes received since the last call, oldest first. */
    public List<TimedBox> drainBoxes(Entity entity) {
        if (entity.level() != world) return List.of();
        var queue = boxes.get(entity.getUUID());
        if (queue == null || queue.isEmpty()) return List.of();
        var drained = List.copyOf(queue);
        queue.clear();
        return drained;
    }

    /** The server's description of this explosion packet, which it sent just before it. */
    public SyncPayloads.@Nullable Explosion takeExplosion(ClientboundExplodePacket packet) {
        while (!explosions.isEmpty()) {
            SyncPayloads.Explosion explosion = explosions.removeFirst();
            if (explosion.center().equals(packet.center()) && explosion.radius() == packet.radius())
                return explosion;
        }
        return null;
    }
}
