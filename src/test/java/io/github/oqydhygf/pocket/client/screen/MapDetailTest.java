package io.github.oqydhygf.pocket.client.screen;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class MapDetailTest {
    private static void build(MapDetailBatch batch, int quads) {
        batch.reset();
        for (int i = 0; i < quads; i++) batch.rect(0, 0, 1, 1, 0, 0, 1, 1, -1);
    }

    @Test
    void batchShrinksOnceASpikeHasPassed() {
        MapDetailBatch batch = new MapDetailBatch();
        int start = batch.capacity();
        build(batch, 100_000);
        int peak = batch.capacity();
        assertTrue(peak >= 400_000);
        // A few small builds keep the room, in case the spike comes back.
        for (int i = 0; i < MapDetailBatch.SHRINK_AFTER_BUILDS - 1; i++) build(batch, 1000);
        assertEquals(peak, batch.capacity());
        build(batch, 1000);
        build(batch, 0);
        assertTrue(batch.capacity() < peak);
        assertTrue(batch.capacity() >= 4000, "keeps twice what the recent builds needed");
        batch.release();
        assertEquals(start, batch.capacity());
        assertTrue(batch.isEmpty());
    }

    @Test
    void aBigBuildKeepsTheRoom() {
        MapDetailBatch batch = new MapDetailBatch();
        build(batch, 100_000);
        int peak = batch.capacity();
        for (int i = 0; i < MapDetailBatch.SHRINK_AFTER_BUILDS * 2; i++) {
            build(batch, i % 10 == 0 ? 90_000 : 1000);
        }
        assertEquals(peak, batch.capacity());
    }

    @Test
    void texturesFadeInWithZoomAndOnBigScreens() {
        assertEquals(0.0, MapDetailLayer.detailFade(2.9, 1000));
        assertEquals(1.0, MapDetailLayer.detailFade(3.6, 1000));
        assertEquals(1.0, MapDetailLayer.detailFade(4.0, 40_000));
        // A screen showing too many columns fades them in as the view narrows, not all at once.
        assertEquals(0.0, MapDetailLayer.detailFade(4.0, 52_000));
        double half = MapDetailLayer.detailFade(4.0, 46_000);
        assertTrue(half > 0.4 && half < 0.6, "half way: " + half);
    }
}
