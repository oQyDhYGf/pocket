package io.github.oqydhygf.pocket.client.data;

import io.github.oqydhygf.pocket.client.sync.ServerData;
import io.github.oqydhygf.pocket.collection.NearestSelection;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.data.EntityOwnerData;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

/** Shared, bounded nearest-label selection refreshed once per client tick. */
final class EntityLabelSelection {
    private final PocketSettings settings;
    private final ServerData server;
    private final Function<Entity, List<EntityDataRegistry.Value>> read;
    private final EntityTypeFilter types = new EntityTypeFilter();
    private List<Entity> candidates = List.of();
    private List<Entity> inspected = List.of();
    private List<Entity> ownerCandidates = List.of();
    private List<EntityDataRegistry.Label> labels = List.of();

    List<Entity> ownerCandidates() {
        return ownerCandidates;
    }

    EntityLabelSelection(
            PocketSettings settings,
            ServerData server,
            Function<Entity, List<EntityDataRegistry.Value>> read) {
        this.settings = settings;
        this.server = server;
        this.read = read;
    }

    List<Entity> inspected() {
        return inspected;
    }

    List<Entity> candidates() {
        return candidates;
    }

    List<EntityDataRegistry.Label> labels() {
        return labels;
    }

    void refresh(Minecraft client) {
        candidates = List.of();
        inspected = List.of();
        ownerCandidates = List.of();
        labels = List.of();
        if (client.level == null || client.player == null || !settings.entityDataActive()) return;
        types.update(settings.entityTypes.get());
        var camera = client.gameRenderer.mainCamera().position();
        double distanceSquared = Math.pow(settings.entityDistance.get(), 2);
        int limit = settings.entityLimit.get().intValue();
        Comparator<Entity> nearest =
                Comparator.comparingDouble(entity -> server.distanceToSqr(entity, camera));
        var queries =
                new NearestSelection<Entity>(
                        server.active() ? SyncPayloads.MAX_WATCHED : 0, nearest);
        List<Entity> eligible = new ArrayList<>();
        List<Entity> owners = new ArrayList<>();
        for (Entity entity : client.level.entitiesForRendering()) {
            if (entity.isRemoved()
                    || entity == client.player
                    || entity == client.getCameraEntity()
                    || !types.matches(entity)) continue;
            queries.add(entity);
            if (server.distanceToSqr(entity, camera) > distanceSquared) continue;
            if (EntityOwnerData.supported(entity)) owners.add(entity);
            eligible.add(entity);
        }
        eligible.sort(nearest);
        List<EntityDataRegistry.Label> selected = new ArrayList<>();
        for (Entity entity : eligible) {
            List<EntityDataRegistry.Value> values = read.apply(entity);
            if (!values.isEmpty()) selected.add(new EntityDataRegistry.Label(entity, values));
            if (selected.size() == limit) break;
        }
        labels = List.copyOf(selected);
        inspected = queries.sorted();
        candidates = labels.stream().map(EntityDataRegistry.Label::entity).toList();
        ownerCandidates = List.copyOf(owners);
    }
}
