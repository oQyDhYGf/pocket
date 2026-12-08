package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class MapTokenBucketTest {
    private static final long SECOND = 1_000_000_000L;
    private static final long TICK = SECOND / 20;

    @Test
    void startsWithBurstAndRefillsUpToIt() {
        MapTokenBucket bucket = new MapTokenBucket(64, 0L);
        assertEquals(128.0, bucket.tokens(), 1e-9);

        bucket.take(100.0);
        bucket.refill(SECOND / 2, 64);
        assertEquals(60.0, bucket.tokens(), 1e-9);

        bucket.refill(10 * SECOND, 64);
        assertEquals(128.0, bucket.tokens(), 1e-9);
    }

    @Test
    void deferredChargesApplyOnNextCheckAndCanGoNegative() throws InterruptedException {
        MapTokenBucket bucket = new MapTokenBucket(1, 0L);
        Thread worker = new Thread(() -> bucket.chargeLater(5.0));
        worker.start();
        worker.join();

        assertFalse(bucket.has(MapTokenBucket.CHECK_COST));
        assertEquals(-3.0, bucket.tokens(), 1e-6);
        bucket.refill(SECOND * 2, 1);
        assertEquals(-1.0, bucket.tokens(), 1e-6);
    }

    @Test
    void unchangedRefreshCostsOnlyTheCheck() {
        MapTokenBucket bucket = new MapTokenBucket(64, 0L);
        bucket.take(MapTokenBucket.CHECK_COST);
        bucket.settleCheck(false);
        assertEquals(128.0 - MapTokenBucket.CHECK_COST, bucket.tokens(), 1e-6);
    }

    @Test
    void changedRefreshCostsAsMuchAsAFill() {
        MapTokenBucket bucket = new MapTokenBucket(64, 0L);
        bucket.take(MapTokenBucket.CHECK_COST);
        bucket.settleCheck(true);
        assertEquals(128.0 - MapTokenBucket.SURFACE_COST, bucket.tokens(), 1e-6);
    }

    /** A client whose refreshes always return new data must not outpace the fill rate. */
    @Test
    void changedRefreshesAreLimitedToTheSurfaceRate() {
        double rate = 64;
        int seconds = 30;
        MapTokenBucket bucket = new MapTokenBucket(rate, 0L);
        int served = 0;
        for (long now = 0; now <= seconds * SECOND; now += TICK) {
            bucket.refill(now, rate);
            while (bucket.has(MapTokenBucket.CHECK_COST)) {
                bucket.take(MapTokenBucket.CHECK_COST);
                bucket.settleCheck(true);
                served++;
            }
        }
        double burst = rate * MapTokenBucket.BURST_SECONDS;
        assertTrue(
                served <= rate * seconds + burst + 1,
                "served " + served + " surfaces in " + seconds + " s at " + rate + "/s");
    }

    @Test
    void unchangedRefreshChecksStillRunAtEightTimesTheRate() {
        double rate = 64;
        int seconds = 10;
        MapTokenBucket bucket = new MapTokenBucket(rate, 0L);
        int checked = 0;
        for (long now = 0; now <= seconds * SECOND; now += TICK) {
            bucket.refill(now, rate);
            while (bucket.has(MapTokenBucket.CHECK_COST)) {
                bucket.take(MapTokenBucket.CHECK_COST);
                bucket.settleCheck(false);
                checked++;
            }
        }
        assertTrue(checked >= rate * seconds * 8, "checked " + checked);
    }
}
