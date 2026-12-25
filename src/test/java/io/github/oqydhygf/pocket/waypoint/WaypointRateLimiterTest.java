package io.github.oqydhygf.pocket.waypoint;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class WaypointRateLimiterTest {
    @Test
    void allowsBurstThenThrottlesAndRefills() {
        long t = 1_000_000_000L;
        WaypointRateLimiter limiter = new WaypointRateLimiter(3.0, 2.0, t);
        assertTrue(limiter.tryAcquire(t));
        assertTrue(limiter.tryAcquire(t));
        assertTrue(limiter.tryAcquire(t));
        assertFalse(limiter.tryAcquire(t));

        assertTrue(limiter.shouldNotify(t));
        assertFalse(limiter.shouldNotify(t + 500_000_000L));
        assertTrue(limiter.shouldNotify(t + WaypointRateLimiter.NOTICE_COOLDOWN_NANOS));

        // After 0.5 seconds at 2/sec, one token has refilled.
        assertTrue(limiter.tryAcquire(t + 500_000_000L));
        assertFalse(limiter.tryAcquire(t + 500_000_000L));

        // Huge idle time refills up to burst, never past it.
        long later = t + 60_000_000_000L;
        for (int i = 0; i < 3; i++) assertTrue(limiter.tryAcquire(later));
        assertFalse(limiter.tryAcquire(later));
    }
}
