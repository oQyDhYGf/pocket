package io.github.oqydhygf.pocket.sync;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

class ServerSyncTest {
    @Test
    void entityWatchDropsRepeatsAndTakesInspectedOutOfTracked() {
        var watch =
                ServerSync.EntityWatch.of(
                        new SyncPayloads.Watch(
                                true, new int[] {5, 1, 2, 5, 3}, new int[] {2, 7, 2}));
        assertTrue(watch.exposure());
        assertArrayEquals(new int[] {2, 7}, watch.inspected());
        assertArrayEquals(new int[] {5, 1, 3}, watch.trackedOnly());
        assertTrue(watch.wantsEntities());
    }

    @Test
    void emptyEntityWatchWantsNothing() {
        var watch = ServerSync.EntityWatch.of(new SyncPayloads.Watch(true, new int[0], new int[0]));
        assertFalse(watch.wantsEntities(), "An exposure-only watch sends no entity reports");
    }

    @Test
    void watchedBlocksAreGroupedByChunkOnce() {
        var a = new BlockPos(1, 64, 1);
        var b = new BlockPos(15, 70, 0);
        var c = new BlockPos(16, 64, 0);
        var d = new BlockPos(-1, 64, -1);
        var chunks = ServerSync.byChunk(List.of(a, c, b, a, d));
        assertEquals(3, chunks.size());
        assertEquals(List.of(a, b), chunks.get(ChunkPos.pack(0, 0)));
        assertEquals(List.of(c), chunks.get(ChunkPos.pack(1, 0)));
        assertEquals(List.of(d), chunks.get(ChunkPos.pack(-1, -1)));
    }
}
