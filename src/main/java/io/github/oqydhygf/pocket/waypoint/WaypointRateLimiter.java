package io.github.oqydhygf.pocket.waypoint;

/**
 * Per-connection token bucket limiting mutating shared-waypoint requests (create, update, delete),
 * plus a cooldown on rate-limit error notices to avoid reply amplification.
 */
final class WaypointRateLimiter {
    static final double DEFAULT_BURST = 10.0;
    static final double DEFAULT_REFILL_PER_SECOND = 2.0;
    static final long NOTICE_COOLDOWN_NANOS = 2_000_000_000L;

    private final double burst;
    private final double refillPerSecond;
    private double tokens;
    private long lastRefillNanos;
    private long lastNoticeNanos;
    private boolean notified;

    WaypointRateLimiter(long nowNanos) {
        this(DEFAULT_BURST, DEFAULT_REFILL_PER_SECOND, nowNanos);
    }

    WaypointRateLimiter(double burst, double refillPerSecond, long nowNanos) {
        this.burst = Math.max(1.0, burst);
        this.refillPerSecond = Math.max(0.01, refillPerSecond);
        this.tokens = this.burst;
        this.lastRefillNanos = nowNanos;
    }

    boolean tryAcquire(long nowNanos) {
        refill(nowNanos);
        if (tokens >= 1.0) {
            tokens -= 1.0;
            return true;
        }
        return false;
    }

    boolean shouldNotify(long nowNanos) {
        if (notified && nowNanos - lastNoticeNanos < NOTICE_COOLDOWN_NANOS) return false;
        notified = true;
        lastNoticeNanos = nowNanos;
        return true;
    }

    double tokens(long nowNanos) {
        refill(nowNanos);
        return tokens;
    }

    private void refill(long nowNanos) {
        double maxWindow = burst / refillPerSecond;
        double dt = Math.clamp((nowNanos - lastRefillNanos) * 1e-9, 0.0, maxWindow);
        lastRefillNanos = nowNanos;
        tokens = Math.min(burst, tokens + dt * refillPerSecond);
    }
}
