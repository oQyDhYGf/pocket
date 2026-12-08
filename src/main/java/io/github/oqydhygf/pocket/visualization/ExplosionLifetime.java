package io.github.oqydhygf.pocket.visualization;

public final class ExplosionLifetime {
    private ExplosionLifetime() {}

    public static float alpha(double elapsedSeconds, double holdSeconds, double fadeSeconds) {
        if (elapsedSeconds < holdSeconds) return 1;
        if (fadeSeconds <= 0) return 0;
        return (float) Math.clamp(1 - (elapsedSeconds - holdSeconds) / fadeSeconds, 0, 1);
    }
}
