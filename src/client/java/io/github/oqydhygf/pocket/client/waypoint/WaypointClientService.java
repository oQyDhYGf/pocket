package io.github.oqydhygf.pocket.client.waypoint;

import io.github.oqydhygf.pocket.text.UiText;
import io.github.oqydhygf.pocket.waypoint.SharedWaypoint;
import io.github.oqydhygf.pocket.waypoint.WaypointPayloads;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Client networking half of shared waypoint sync. Keeps {@link WaypointStore}'s shared layer in
 * sync with a Pocket server, tracks pending publish/unshare promotions so failures never lose a
 * waypoint, and surfaces server rejection notices in chat.
 */
public final class WaypointClientService {
    private static final int ERROR_COLOR = 0xFFE5686B;

    private final WaypointStore store;
    private final Map<UUID, String> pendingPublish = new HashMap<>();
    private final Set<UUID> preHiddenPublish = new HashSet<>();
    private final Map<UUID, Waypoint> pendingUnshare = new HashMap<>();

    public WaypointClientService(WaypointStore store) {
        this.store = store;
    }

    public void register() {
        ClientPlayNetworking.registerGlobalReceiver(
                WaypointPayloads.Access.TYPE,
                (payload, context) -> store.applySharedAccess(payload));
        ClientPlayNetworking.registerGlobalReceiver(
                WaypointPayloads.Snapshot.TYPE,
                (payload, context) ->
                        store.applySharedSnapshot(payload.revision(), payload.waypoints()));
        ClientPlayNetworking.registerGlobalReceiver(
                WaypointPayloads.Upsert.TYPE,
                (payload, context) -> {
                    SharedWaypoint wp = payload.waypoint();
                    if (store.applySharedUpsert(wp)) {
                        String localId = pendingPublish.remove(wp.id());
                        preHiddenPublish.remove(wp.id());
                        if (localId != null) store.promoteLocalToShared(localId);
                    }
                });
        ClientPlayNetworking.registerGlobalReceiver(
                WaypointPayloads.Remove.TYPE,
                (payload, context) -> {
                    if (store.applySharedRemove(payload.revision(), payload.id())) {
                        Waypoint localCopy = pendingUnshare.remove(payload.id());
                        if (localCopy != null) {
                            store.setSharedVisible(payload.id().toString(), true);
                            store.add(localCopy);
                        }
                    }
                });
        ClientPlayNetworking.registerGlobalReceiver(
                WaypointPayloads.Error.TYPE,
                (payload, context) -> {
                    UUID id = payload.waypointId();
                    pendingPublish.remove(id);
                    pendingUnshare.remove(id);
                    if (preHiddenPublish.remove(id)) {
                        store.setSharedVisible(id.toString(), true);
                    }
                    announceError(context.client(), errorMessage(payload.reason()));
                });
        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> client.execute(this::worldClosed));
    }

    public void worldClosed() {
        pendingPublish.clear();
        preHiddenPublish.clear();
        pendingUnshare.clear();
        store.clearShared();
    }

    public boolean canSendCreate() {
        if (!store.canShareToServer()) return false;
        try {
            return ClientPlayNetworking.canSend(WaypointPayloads.Create.TYPE);
        } catch (IllegalStateException exception) {
            return false;
        }
    }

    public boolean canModify(String id) {
        Minecraft client = Minecraft.getInstance();
        UUID playerId = client.player == null ? null : client.player.getUUID();
        if (!store.canEditShared(id, playerId)) return false;
        try {
            return ClientPlayNetworking.canSend(WaypointPayloads.Update.TYPE)
                    && ClientPlayNetworking.canSend(WaypointPayloads.Delete.TYPE);
        } catch (IllegalStateException exception) {
            return false;
        }
    }

    /** Creates a brand-new shared waypoint on the server, preserving local visibility. */
    public boolean create(Waypoint waypoint) {
        if (!canSendCreate()) return false;
        String dim = SharedWaypoint.syncDimensionId(waypoint.dimension());
        if (dim == null) return false;
        UUID id = SharedWaypoint.parseUuid(waypoint.id());
        if (id == null || store.isShared(id.toString())) id = UUID.randomUUID();
        if (!waypoint.visible()) {
            store.setSharedVisible(id.toString(), false);
            preHiddenPublish.add(id);
        }
        ClientPlayNetworking.send(
                new WaypointPayloads.Create(
                        id,
                        waypoint.name(),
                        Identifier.parse(dim),
                        waypoint.x(),
                        waypoint.y(),
                        waypoint.z(),
                        waypoint.color()));
        return true;
    }

    /**
     * Publishes an existing local waypoint to the server. The local copy is only removed once the
     * server confirms the upsert, so a rejection never loses it.
     */
    public boolean publishLocal(Waypoint local) {
        if (!canSendCreate()) return false;
        String dim = SharedWaypoint.syncDimensionId(local.dimension());
        if (dim == null) return false;
        UUID targetId = SharedWaypoint.parseUuid(local.id());
        if (targetId == null || store.isShared(targetId.toString())) targetId = UUID.randomUUID();
        pendingPublish.put(targetId, local.id());
        if (!local.visible()) {
            store.setSharedVisible(targetId.toString(), false);
            preHiddenPublish.add(targetId);
        }
        ClientPlayNetworking.send(
                new WaypointPayloads.Create(
                        targetId,
                        local.name(),
                        Identifier.parse(dim),
                        local.x(),
                        local.y(),
                        local.z(),
                        local.color()));
        return true;
    }

    /** Updates a shared waypoint if permitted, always applying visibility locally only. */
    public void update(Waypoint original, Waypoint next) {
        SharedWaypoint existing = store.sharedById(next.id()).orElse(null);
        if (existing == null) return;
        store.setSharedVisible(next.id(), next.visible());
        // A visibility-only edit must not send stale fields over another player's edit.
        if (original.withVisible(next.visible()).equals(next) || !canModify(next.id())) return;
        String dim = SharedWaypoint.syncDimensionId(next.dimension());
        if (dim == null) return;
        String sanitized = SharedWaypoint.sanitizeName(next.name());
        int color = SharedWaypoint.opaqueColor(next.color());
        if (existing.name().equals(sanitized)
                && existing.dimension().equals(dim)
                && existing.x() == next.x()
                && existing.y() == next.y()
                && existing.z() == next.z()
                && existing.color() == color) {
            return;
        }
        ClientPlayNetworking.send(
                new WaypointPayloads.Update(
                        existing.id(),
                        sanitized,
                        Identifier.parse(dim),
                        next.x(),
                        next.y(),
                        next.z(),
                        color));
    }

    public boolean delete(String id) {
        UUID uuid = SharedWaypoint.parseUuid(id);
        if (uuid == null || !canModify(id)) return false;
        ClientPlayNetworking.send(new WaypointPayloads.Delete(uuid));
        return true;
    }

    /**
     * Deletes a shared waypoint from the server and restores a local personal copy once confirmed.
     */
    public boolean unshare(Waypoint shared) {
        UUID uuid = SharedWaypoint.parseUuid(shared.id());
        if (uuid == null || !canModify(shared.id())) return false;
        pendingUnshare.put(uuid, shared);
        ClientPlayNetworking.send(new WaypointPayloads.Delete(uuid));
        return true;
    }

    private static Component errorMessage(byte reason) {
        return switch (reason) {
            case WaypointPayloads.ERROR_DISABLED ->
                    UiText.component("Shared waypoints are disabled on this server.");
            case WaypointPayloads.ERROR_OPS_ONLY ->
                    UiText.component("Only operators may change shared waypoints.");
            case WaypointPayloads.ERROR_PERMISSION ->
                    UiText.component(
                            "Only the owner or an operator can change this shared waypoint.");
            case WaypointPayloads.ERROR_LIMIT ->
                    UiText.component("The server has reached its shared waypoint limit.");
            case WaypointPayloads.ERROR_RATE_LIMITED ->
                    UiText.component("Too many waypoint changes. Slow down.");
            case WaypointPayloads.ERROR_NOT_FOUND ->
                    UiText.component("That shared waypoint no longer exists.");
            case WaypointPayloads.ERROR_DUPLICATE ->
                    UiText.component("A shared waypoint with that ID already exists.");
            default -> UiText.component("The server rejected that waypoint change.");
        };
    }

    private static void announceError(Minecraft client, Component message) {
        if (client.gui != null && client.gui.hud != null) {
            client.gui.hud.getChat().addClientSystemMessage(message.copy().withColor(ERROR_COLOR));
        }
    }
}
