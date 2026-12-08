package io.github.oqydhygf.pocket.client.encyclopedia;

/**
 * Multiple filters must all match the same state; numeric gaps match a measured value in the range.
 */
public record BlockFilter(Boolean flag, Double min, Double max) {
    public static BlockFilter any() {
        return new BlockFilter(null, null, null);
    }

    public boolean active() {
        return flag != null || min != null || max != null;
    }

    public boolean matches(MetricValue value) {
        if (!active()) return true;
        if (!value.available()) return false;
        if (flag != null) return value.yes() == flag;
        return (min == null || value.max() >= min) && (max == null || value.min() <= max);
    }

    public boolean matchesGap(CollisionGeometry.FaceGaps gaps) {
        return gaps.pixels().stream().anyMatch(pixel -> matches(MetricValue.number(pixel)));
    }
}
