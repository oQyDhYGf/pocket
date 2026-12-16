package io.github.oqydhygf.pocket.client.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.oqydhygf.pocket.sync.EntitySnapshot;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

class ServerDataTest {
    private static UUID id(int index) {
        return new UUID(0, index);
    }

    private static List<EntitySnapshot> boxes(int first, int count) {
        var boxes = new ArrayList<EntitySnapshot>(count);
        for (int i = first; i < first + count; i++)
            boxes.add(new EntitySnapshot(id(i), new AABB(i, 0, 0, i + 1, 1, 1), null));
        return boxes;
    }

    private static SyncPayloads.Entities full(long gameTime, List<EntitySnapshot> changed) {
        return new SyncPayloads.Entities(gameTime, true, changed, List.of());
    }

    private static SyncPayloads.Entities changes(
            long gameTime, List<EntitySnapshot> changed, List<UUID> removed) {
        return new SyncPayloads.Entities(gameTime, false, changed, removed);
    }

    @Test
    void reportsAddAndRemoveSnapshots() {
        var data = new ServerData();
        data.apply(changes(1, boxes(0, 2), List.of()));
        assertEquals(0, data.heldSnapshots(), "Changes wait for a full report");
        data.apply(full(2, boxes(0, 3)));
        assertEquals(3, data.heldSnapshots());
        data.apply(changes(3, boxes(3, 1), List.of(id(0))));
        assertEquals(3, data.heldSnapshots());
        assertEquals(3, data.gameTime());
    }

    @Test
    void bothFullWatchListsAreHeld() {
        var data = new ServerData();
        data.apply(full(1, boxes(0, SyncPayloads.MAX_WATCHED)));
        data.apply(
                changes(2, boxes(SyncPayloads.MAX_WATCHED, SyncPayloads.MAX_WATCHED), List.of()));
        assertEquals(SyncPayloads.MAX_SNAPSHOTS, data.heldSnapshots());
    }

    @Test
    void aServerThatKeepsAddingEntitiesIsDroppedUntilItStartsOver() {
        var data = new ServerData();
        data.apply(full(1, boxes(0, SyncPayloads.MAX_SNAPSHOTS)));
        data.apply(changes(2, boxes(SyncPayloads.MAX_SNAPSHOTS, 1), List.of()));
        assertEquals(0, data.heldSnapshots(), "More than both lists name drops every snapshot");
        data.apply(changes(3, boxes(0, 5), List.of()));
        assertEquals(0, data.heldSnapshots(), "Later changes wait for a fresh full report");
        data.apply(full(4, boxes(0, 2)));
        assertEquals(2, data.heldSnapshots());
    }

    @Test
    void losingEntityAccessDropsSnapshotsUntilAFreshFullReport() {
        var data = new ServerData();
        data.apply(full(1, boxes(0, 3)));
        data.receive(new SyncPayloads.Access(false, true, true));
        assertEquals(0, data.heldSnapshots());
        assertEquals(new SyncPayloads.Access(false, true, true), data.access());
        data.apply(changes(2, boxes(3, 1), List.of()));
        assertEquals(0, data.heldSnapshots(), "Changes wait for a full report");
        data.receive(SyncPayloads.Access.ALL);
        data.apply(full(3, boxes(0, 2)));
        assertEquals(2, data.heldSnapshots());
    }
}
