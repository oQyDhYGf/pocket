package io.github.oqydhygf.pocket.scan;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PendingChunksTest {
    @Test
    void previewsTrillionChunkAreasWithoutEnumeratingThem() {
        var area = new PendingChunks.Area(-1_875_000, -1_875_000, -875_000, -875_000, Set.of());
        var result =
                assertTimeoutPreemptively(
                        Duration.ofSeconds(1),
                        () -> PendingChunks.sample(List.of(area), List.of(), 3));
        assertEquals(
                List.of(
                        new PendingChunks.Chunk(-1_875_000, -1_875_000),
                        new PendingChunks.Chunk(-1_875_000, -1_874_999),
                        new PendingChunks.Chunk(-1_875_000, -1_874_998)),
                result);
    }

    @Test
    void skipsCheckedChunksAndDeduplicatesOverlapsAndQueuedWork() {
        var checked = Set.of(PendingChunks.pack(-2, -1), PendingChunks.pack(-2, 0));
        var area = new PendingChunks.Area(-2, -1, 0, 1, checked);
        var result =
                PendingChunks.sample(
                        List.of(area, area),
                        List.of(PendingChunks.pack(-2, 1), PendingChunks.pack(-2, 1)),
                        10);
        assertEquals(7, result.size());
        assertEquals(7, result.stream().distinct().count());
        assertFalse(result.stream().anyMatch(chunk -> checked.contains(chunk.key())));
        assertEquals(new PendingChunks.Chunk(-2, 1), result.getFirst());
    }

    @Test
    void zeroLimitAndEmptyAreasProduceNoCoordinates() {
        assertTrue(
                PendingChunks.sample(
                                List.of(new PendingChunks.Area(0, 0, 0, 0, Set.of())), List.of(), 0)
                        .isEmpty());
        assertTrue(PendingChunks.sample(List.of(), List.of(), 3).isEmpty());
        assertTrue(
                PendingChunks.sample(
                                List.of(new PendingChunks.Area(0, 0, 0, 0, Set.of(0L))),
                                List.of(),
                                3)
                        .isEmpty());
    }

    @Test
    void coordinatesKeepSignedXZAtIntegerExtremes() {
        var result =
                PendingChunks.sample(
                        List.of(
                                new PendingChunks.Area(
                                        Integer.MAX_VALUE,
                                        Integer.MIN_VALUE,
                                        Integer.MAX_VALUE,
                                        Integer.MIN_VALUE,
                                        Set.of())),
                        List.of(),
                        3);
        assertEquals(
                List.of(new PendingChunks.Chunk(Integer.MAX_VALUE, Integer.MIN_VALUE)), result);
        assertEquals(result, PendingChunks.sample(List.of(), List.of(result.getFirst().key()), 3));
    }
}
