package io.github.oqydhygf.pocket.map;

import java.util.concurrent.atomic.AtomicLong;

/**
 * One player's map request budget: refills at a configured rate and holds at most {@link
 * #BURST_SECONDS} seconds of tokens. The server thread takes tokens before it starts a chunk; map
 * workers that only learn a chunk's real cost when it finishes add the difference with {@link
 * #chargeLater}, from any thread. Deferred charges apply the next time the server thread checks the
 * bucket and may leave it negative, which holds back further work until it is repaid.
 */
final class MapTokenBucket {
    static final double BURST_SECONDS = 2.0;

    /** Cost of sending one chunk's surface. */
    static final double SURFACE_COST = 1.0;

    /** Up-front cost of each requested chunk, which may turn out unchanged. */
    static final double CHECK_COST = 0.125;

    private static final double MICROS_PER_TOKEN = 1_000_000.0;

    private final AtomicLong deferredMicros = new AtomicLong();
    private double tokens;
    private long lastRefillNanos;

    MapTokenBucket(double ratePerSecond, long nowNanos) {
        this.tokens = ratePerSecond * BURST_SECONDS;
        this.lastRefillNanos = nowNanos;
    }

    /** Server thread: adds the tokens earned since the last refill, up to the burst size. */
    void refill(long nowNanos, double ratePerSecond) {
        applyDeferred();
        double dt = Math.clamp((nowNanos - lastRefillNanos) * 1e-9, 0.0, BURST_SECONDS);
        lastRefillNanos = nowNanos;
        tokens = Math.min(ratePerSecond * BURST_SECONDS, tokens + dt * ratePerSecond);
    }

    /** Server thread: whether {@code cost} tokens are available, after deferred charges. */
    boolean has(double cost) {
        applyDeferred();
        return tokens >= cost;
    }

    /** Server thread: spends {@code cost} tokens. */
    void take(double cost) {
        tokens -= cost;
    }

    /** Any thread: charges {@code cost} more tokens the next time the server thread checks. */
    void chargeLater(double cost) {
        deferredMicros.addAndGet(Math.round(cost * MICROS_PER_TOKEN));
    }

    /**
     * Any thread: settles a chunk that was charged {@link #CHECK_COST} up front. One that sent its
     * surface costs {@link #SURFACE_COST} in total.
     */
    void settleCheck(boolean sentSurface) {
        if (sentSurface) chargeLater(SURFACE_COST - CHECK_COST);
    }

    double tokens() {
        applyDeferred();
        return tokens;
    }

    private void applyDeferred() {
        long micros = deferredMicros.getAndSet(0L);
        if (micros != 0L) tokens -= micros / MICROS_PER_TOKEN;
    }
}
