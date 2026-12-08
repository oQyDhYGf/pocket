package io.github.oqydhygf.pocket.visualization;

/**
 * Chunk borders of the portal-linked dimension, drawn in this one. A border at block {@code b}
 * there lies at {@code b * otherScale / thisScale} here: Nether chunks span 128 Overworld blocks,
 * and Overworld chunks span 2 Nether blocks.
 */
public record ScaledChunkGrid(double cellSize) {
    /**
     * {@code thisScale} and {@code otherScale} are the dimension types' coordinate scales
     * (Overworld 1, Nether 8).
     */
    public static ScaledChunkGrid between(double thisScale, double otherScale) {
        if (!(thisScale > 0) || !(otherScale > 0))
            throw new IllegalArgumentException("Coordinate scales must be positive");
        return new ScaledChunkGrid(16 * otherScale / thisScale);
    }

    /** Index of the other dimension's chunk containing this coordinate. */
    public long cell(double coordinate) {
        return (long) Math.floor(coordinate / cellSize);
    }

    /** This dimension's coordinate of the border before chunk {@code cell}. */
    public double border(long cell) {
        return cell * cellSize;
    }
}
