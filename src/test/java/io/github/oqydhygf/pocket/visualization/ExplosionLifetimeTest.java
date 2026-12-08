package io.github.oqydhygf.pocket.visualization;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ExplosionLifetimeTest {
    @Test
    void holdsThenFadesLinearlyThenExpires() {
        assertEquals(1, ExplosionLifetime.alpha(0, 2, 1));
        assertEquals(1, ExplosionLifetime.alpha(1.99, 2, 1));
        assertEquals(1, ExplosionLifetime.alpha(2, 2, 1));
        assertEquals(0.5F, ExplosionLifetime.alpha(2.5, 2, 1));
        assertEquals(0, ExplosionLifetime.alpha(3, 2, 1));
        assertEquals(0, ExplosionLifetime.alpha(100, 2, 1));
    }

    @Test
    void zeroFadeRemovesImmediatelyAfterTheDelay() {
        assertEquals(1, ExplosionLifetime.alpha(1.99, 2, 0));
        assertEquals(0, ExplosionLifetime.alpha(2, 2, 0));
        assertEquals(0, ExplosionLifetime.alpha(0, 0, 0));
    }

    @Test
    void zeroDelayStartsFadingImmediately() {
        assertEquals(1, ExplosionLifetime.alpha(0, 0, 1));
        assertEquals(0.5F, ExplosionLifetime.alpha(0.5, 0, 1));
        assertEquals(0, ExplosionLifetime.alpha(1, 0, 1));
    }
}
