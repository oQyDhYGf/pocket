package io.github.oqydhygf.pocket.sync;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The entity snapshots one client holds, so each tick's report carries only what changed. The first
 * report is always full, so a fresh instance is safe whatever the client still holds.
 */
final class SentEntities {
    private record Sent(EntitySnapshot snapshot, long gameTime) {}

    private final Map<UUID, Sent> sent = new HashMap<>();
    private boolean full = true;

    /** The report that brings the client from what it holds to {@code current}. */
    SyncPayloads.Entities report(long gameTime, List<EntitySnapshot> current) {
        List<EntitySnapshot> changed = new ArrayList<>();
        Set<UUID> present = new HashSet<>();
        for (EntitySnapshot snapshot : current) {
            if (!present.add(snapshot.uuid())) continue;
            Sent previous = sent.get(snapshot.uuid());
            if (previous != null
                    && previous.snapshot()
                            .advancedBy(gameTime - previous.gameTime())
                            .equals(snapshot)) continue;
            changed.add(snapshot);
            sent.put(snapshot.uuid(), new Sent(snapshot, gameTime));
        }
        List<UUID> removed = new ArrayList<>();
        for (Iterator<UUID> ids = sent.keySet().iterator(); ids.hasNext(); ) {
            UUID id = ids.next();
            if (present.contains(id)) continue;
            ids.remove();
            removed.add(id);
        }
        boolean wasFull = full;
        full = false;
        return new SyncPayloads.Entities(
                gameTime,
                wasFull,
                List.copyOf(changed),
                wasFull ? List.of() : List.copyOf(removed));
    }
}
