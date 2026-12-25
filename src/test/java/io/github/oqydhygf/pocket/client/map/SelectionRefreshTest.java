package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.map.MapPayloads;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.List;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

final class SelectionRefreshTest {
    /** Chunks {@code (x, z)} for x and z from 0 to {@code side - 1}. */
    private static LongArrayList square(int side) {
        LongArrayList chunks = new LongArrayList();
        for (int z = 0; z < side; z++) {
            for (int x = 0; x < side; x++) chunks.add(ChunkPos.pack(x, z));
        }
        return chunks;
    }

    @Test
    void aLargeSelectionIsSplitIntoRequestsTheServerTakes() {
        LongArrayList chunks = square(20);
        // Asked twice, sent once.
        chunks.add(ChunkPos.pack(3, 4));
        List<long[]> batches = SelectionRefresh.batches(chunks, MapPayloads.MAX_SURFACE_CHUNKS);
        assertEquals(List.of(128, 128, 128, 16), batches.stream().map(b -> b.length).toList());
        LongOpenHashSet seen = new LongOpenHashSet();
        for (long[] batch : batches) {
            for (long chunk : batch) assertTrue(seen.add(chunk), "No chunk is asked twice");
        }
        assertEquals(400, seen.size(), "Every chunk is asked about");
        // Row by row: the first request asks about the first rows.
        assertEquals(ChunkPos.pack(0, 0), batches.getFirst()[0]);
        assertEquals(ChunkPos.pack(7, 6), batches.getFirst()[127]);
        assertTrue(SelectionRefresh.batches(new LongArrayList(), 128).isEmpty());
    }

    @Test
    void sendsAFewAtATimeAndKnowsWhichRequestsTheMapViewMayCancel() {
        SelectionRefresh refresh = new SelectionRefresh();
        refresh.start("minecraft:overworld", square(20));
        assertTrue(refresh.running());
        assertEquals(400, refresh.total());
        assertEquals(Integer.MAX_VALUE, refresh.oldestAwaited(), "None awaited yet");
        long[] first = refresh.next(2);
        refresh.sent(10, first);
        long[] second = refresh.next(2);
        refresh.sent(11, second);
        assertNull(refresh.next(2), "At most two are awaited");
        assertEquals(first.length + second.length, refresh.awaitedChunks());

        assertArrayEquals(first, refresh.answered(10));
        assertNull(refresh.answered(10), "Each answer counts once");
        assertEquals(second.length, refresh.awaitedChunks());
        assertNull(refresh.answered(99), "Not a refresh request");
        assertEquals(128.0 / 400, refresh.progress(), 1e-9);

        // The map view cancels only its requests sent before the second.
        assertEquals(11, refresh.oldestAwaited());
        assertEquals(2, refresh.pendingForTest().size(), "The two not sent yet");
        assertArrayEquals(second, refresh.answered(11));
        for (int id = 20; refresh.running(); id++) {
            long[] batch = refresh.next(2);
            if (batch != null) refresh.sent(id, batch);
            refresh.answered(id);
        }
        assertEquals(1.0, refresh.progress(), 1e-9);
        assertEquals(1, refresh.finished());

        // One cancelled has not finished.
        refresh.start("minecraft:overworld", square(2));
        refresh.cancel();
        assertFalse(refresh.running());
        assertEquals(1, refresh.finished());
    }
}
