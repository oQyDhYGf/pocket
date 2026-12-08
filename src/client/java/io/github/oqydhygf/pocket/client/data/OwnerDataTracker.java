package io.github.oqydhygf.pocket.client.data;

import io.github.oqydhygf.pocket.client.sync.ServerData;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.data.EntityOwnerData;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.protocol.game.ClientboundTagQueryPacket;
import net.minecraft.network.protocol.game.ServerboundEntityTagQueryPacket;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.TamableAnimal;

/**
 * Ownership that vanilla does not include in ordinary entity update packets. Servers running this
 * mod report it directly; otherwise operators can query it with vanilla's entity tag query.
 */
public final class OwnerDataTracker {
    private record Target(int entityId, UUID uuid) {}

    private record Pending(Target target, long tick) {}

    private final PocketSettings settings;
    private final Setting<Boolean> enabled;
    private final EntityLabelSelection selection;
    private final ServerData server;
    private static final int QUERY_INTERVAL_TICKS = 10;
    private static final int QUERY_TIMEOUT_TICKS = 40;
    private static final int MAX_PENDING_QUERIES = 4;
    private final Map<UUID, EntityOwnerData> snapshots = new HashMap<>();
    private final Map<UUID, Long> lastQueries = new HashMap<>();
    private final Map<Integer, Pending> pending = new HashMap<>();
    private ClientLevel world;
    private long ticks;
    // Vanilla's debug inspector uses nonnegative transaction IDs. Keep its requests independent.
    private int transactionId = -1;

    OwnerDataTracker(
            PocketSettings settings,
            Setting<Boolean> enabled,
            EntityLabelSelection selection,
            ServerData server) {
        this.settings = settings;
        this.enabled = enabled;
        this.selection = selection;
        this.server = server;
    }

    public EntityOwnerData owner(Entity entity) {
        var details = server.details(entity);
        // Null when the server shares owners only with operators; use what the client knows.
        EntityOwnerData data = details == null ? null : details.owner();
        // Tamed-animal ownership is already synchronized continuously by vanilla.
        if (data == null && !(entity instanceof TamableAnimal))
            data = snapshots.get(entity.getUUID());
        if (data == null) data = EntityOwnerData.read(entity);
        if (data.id() != null && data.name() == null && entity.level().isClientSide()) {
            var connection = Minecraft.getInstance().getConnection();
            var info = connection == null ? null : connection.getPlayerInfo(data.id());
            if (info != null) return new EntityOwnerData(data.id(), info.getProfile().name());
        }
        return data;
    }

    public void tick(Minecraft client) {
        if (world != client.level || !settings.entityDataActive() || !enabled.get()) {
            world = client.level;
            snapshots.clear();
            lastQueries.clear();
            pending.clear();
        }
        if (world == null
                || client.player == null
                || !settings.entityDataActive()
                || !enabled.get()) return;
        ticks++;
        List<Entity> candidates = selection.ownerCandidates();
        Set<UUID> active =
                candidates.stream()
                        .map(Entity::getUUID)
                        .collect(Collectors.toCollection(HashSet::new));
        snapshots.keySet().retainAll(active);
        lastQueries.keySet().retainAll(active);
        pending.values()
                .removeIf(
                        request ->
                                ticks - request.tick() >= QUERY_TIMEOUT_TICKS
                                        || !active.contains(request.target().uuid()));
        if (server.active()) {
            // The server reports owners to operators; others keep client-known owners.
            snapshots.clear();
            lastQueries.clear();
        } else if (client.player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
            if (pending.size() >= MAX_PENDING_QUERIES) return;
            candidates.stream()
                    .filter(entity -> !(entity instanceof TamableAnimal))
                    .filter(
                            entity ->
                                    ticks
                                                    - lastQueries.getOrDefault(
                                                            entity.getUUID(),
                                                            -QUERY_INTERVAL_TICKS * 1L)
                                            >= QUERY_INTERVAL_TICKS)
                    .filter(
                            entity ->
                                    pending.values().stream()
                                            .noneMatch(
                                                    request ->
                                                            request.target()
                                                                    .uuid()
                                                                    .equals(entity.getUUID())))
                    .min(
                            Comparator.comparingLong(
                                    entity ->
                                            lastQueries.getOrDefault(
                                                    entity.getUUID(), -QUERY_INTERVAL_TICKS * 1L)))
                    .ifPresent(entity -> requestRemote(client, entity));
        } else {
            snapshots.clear();
            pending.clear();
            lastQueries.clear();
        }
    }

    void requestRemote(Minecraft client, Entity entity) {
        int id = transactionId--;
        pending.put(id, new Pending(new Target(entity.getId(), entity.getUUID()), ticks));
        lastQueries.put(entity.getUUID(), ticks);
        client.getConnection().send(new ServerboundEntityTagQueryPacket(id, entity.getId()));
    }

    public boolean handleResponse(ClientboundTagQueryPacket packet) {
        Pending request = pending.remove(packet.getTransactionId());
        if (request == null) return false;
        if (world == null) return true;
        Entity entity = world.getEntity(request.target().entityId());
        if (entity == null || !entity.getUUID().equals(request.target().uuid())) return true;
        var tag = packet.getTag();
        if (tag != null
                && !tag.read("UUID", UUIDUtil.CODEC)
                        .filter(request.target().uuid()::equals)
                        .isPresent()) return true;
        snapshots.put(entity.getUUID(), EntityOwnerData.fromTag(entity, tag));
        return true;
    }

    boolean queriesPending() {
        return !pending.isEmpty();
    }
}
