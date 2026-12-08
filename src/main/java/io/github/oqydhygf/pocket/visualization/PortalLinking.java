package io.github.oqydhygf.pocket.visualization;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;

/**
 * Vanilla nether portal linking, as NetherPortalBlock and PortalForcer perform it.
 *
 * <p>An entity counts as inside a portal while its hitbox overlaps a portal block's whole cell. On
 * teleport, the entity's own position (not the portal block's) is multiplied by the coordinate
 * scale and floored into the exit search center. The destination then picks the portal block whose
 * corner is nearest that center within a square of 16 (into the Nether) or 128 (into the Overworld)
 * blocks horizontally, over the full world height; ties go to the lowest block.
 */
public final class PortalLinking {
    public static final int NETHER_SEARCH_RADIUS = 16;
    public static final int OVERWORLD_SEARCH_RADIUS = 128;

    /** Most exit centers sampled for one portal; extremes are always included. */
    static final int MAX_SAMPLES = 4096;

    private PortalLinking() {}

    /** Inclusive block range. */
    public record Range(int min, int max) {
        public Range {
            if (max < min) throw new IllegalArgumentException(min + " > " + max);
        }

        public int size() {
            return max - min + 1;
        }

        Range clamp(int low, int high) {
            return new Range(Mth.clamp(min, low, high), Mth.clamp(max, low, high));
        }
    }

    /**
     * Portal interior in block coordinates (inclusive), the horizontal axis it runs along, and the
     * size of the entity that walks in. The obsidian frame keeps the hitbox inside the portal along
     * its axis and under its top; only across the thin axis can it reach in from either side.
     */
    public record Source(
            BlockPos min,
            BlockPos max,
            Direction.Axis axis,
            double entityWidth,
            double entityHeight) {
        public Source {
            if (max.getX() < min.getX() || max.getY() < min.getY() || max.getZ() < min.getZ())
                throw new IllegalArgumentException("Inverted portal bounds");
            if (axis == Direction.Axis.Y)
                throw new IllegalArgumentException("Nether portals run along X or Z");
        }
    }

    /**
     * Exit search centers the portal can produce: every floored, scaled entity position. Y is not
     * scaled; it is the feet block, from the portal's floor up to where the head meets its top.
     */
    public record Targets(Range x, Range y, Range z) {
        public BlockPos min() {
            return new BlockPos(x.min(), y.min(), z.min());
        }

        public BlockPos max() {
            return new BlockPos(x.max(), y.max(), z.max());
        }

        /** Horizontal square that can hold a linked portal for at least one entry position. */
        public Range searchX(int radius) {
            return new Range(x.min() - radius, x.max() + radius);
        }

        public Range searchZ(int radius) {
            return new Range(z.min() - radius, z.max() + radius);
        }
    }

    /** Search radius in the destination: 16 into the Nether, 128 everywhere else. */
    public static int searchRadius(boolean toNether) {
        return toNether ? NETHER_SEARCH_RADIUS : OVERWORLD_SEARCH_RADIUS;
    }

    /**
     * Scaled exit centers. {@code border} is the destination world border as block bounds
     * (inclusive); vanilla clamps the scaled position into it before searching.
     */
    public static Targets targets(Source source, double scale, Range borderX, Range borderZ) {
        double half = source.entityWidth() / 2;
        boolean alongX = source.axis() == Direction.Axis.X;
        int minX = source.min().getX(), maxX = source.max().getX();
        int minZ = source.min().getZ(), maxZ = source.max().getZ();
        return new Targets(
                (alongX ? framed(minX, maxX, half, scale) : across(minX, maxX, half, scale))
                        .clamp(borderX.min(), borderX.max()),
                feet(source.min().getY(), source.max().getY(), source.entityHeight()),
                (alongX ? across(minZ, maxZ, half, scale) : framed(minZ, maxZ, half, scale))
                        .clamp(borderZ.min(), borderZ.max()));
    }

    /**
     * Across the thin axis the hitbox overlaps the portal from either side: entity centers strictly
     * inside (min - half, max + 1 + half). The open upper end never reaches the next block, so the
     * top value is just below it.
     */
    static Range across(int min, int max, double half, double scale) {
        int first = Mth.floor((min - half) * scale);
        int last = Mth.floor(Math.nextDown((max + 1 + half) * scale));
        return new Range(first, Math.max(first, last));
    }

    /**
     * Along the portal the frame stops the hitbox: entity centers in [min + half, max + 1 - half].
     */
    static Range framed(int min, int max, double half, double scale) {
        int first = Mth.floor((min + half) * scale);
        int last = Mth.floor((max + 1 - half) * scale);
        return new Range(first, Math.max(first, last));
    }

    /** Feet stand on the frame's bottom; the head stays under its top. */
    static Range feet(int min, int max, double height) {
        return new Range(min, Math.max(min, Mth.floor(max + 1 - height)));
    }

    /** Portal blocks filling a box (inclusive), all belonging to portal number {@code portal}. */
    public record Candidate(BlockPos min, BlockPos max, int portal) {
        public static Candidate block(BlockPos pos, int portal) {
            return new Candidate(pos, pos, portal);
        }

        /** The box's block nearest {@code center}: each axis clamped into the box. */
        BlockPos nearest(BlockPos center) {
            return new BlockPos(
                    Mth.clamp(center.getX(), min.getX(), max.getX()),
                    Mth.clamp(center.getY(), min.getY(), max.getY()),
                    Mth.clamp(center.getZ(), min.getZ(), max.getZ()));
        }
    }

    /**
     * The portal vanilla picks for one exit center, or -1 when no block is in range (a new portal
     * is then built near the center). Vanilla compares single blocks; in a full box the clamped
     * block is the only nearest one, and it is in the search square whenever any block of the box
     * is, so comparing boxes gives the same answer.
     */
    public static int closest(BlockPos center, List<Candidate> candidates, int radius) {
        int best = -1, bestY = Integer.MAX_VALUE;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (Candidate candidate : candidates) {
            BlockPos pos = candidate.nearest(center);
            if (Math.abs(pos.getX() - center.getX()) > radius
                    || Math.abs(pos.getZ() - center.getZ()) > radius) continue;
            double distance = pos.distSqr(center);
            if (distance < bestDistance || distance == bestDistance && pos.getY() < bestY) {
                best = candidate.portal();
                bestDistance = distance;
                bestY = pos.getY();
            }
        }
        return best;
    }

    /**
     * Portals chosen for any sampled exit center, and whether some center finds none in range, so
     * callers can say a new portal would be built.
     */
    public record Links(Set<Integer> chosen, boolean buildsNew) {}

    public static Links links(Targets targets, List<Candidate> candidates, int radius) {
        List<Candidate> reachable =
                candidates.stream()
                        .filter(
                                candidate ->
                                        candidate.max().getX() >= targets.x().min() - radius
                                                && candidate.min().getX()
                                                        <= targets.x().max() + radius
                                                && candidate.max().getZ()
                                                        >= targets.z().min() - radius
                                                && candidate.min().getZ()
                                                        <= targets.z().max() + radius)
                        .toList();
        Set<Integer> chosen = new LinkedHashSet<>();
        boolean buildsNew = false;
        for (BlockPos center : samples(targets)) {
            int portal = closest(center, reachable, radius);
            if (portal < 0) buildsNew = true;
            else chosen.add(portal);
        }
        return new Links(chosen, buildsNew);
    }

    /**
     * Exit centers to test, strided evenly when a large portal would produce too many. Axes too
     * short to thin keep every value, so the others thin further until the budget holds.
     */
    static List<BlockPos> samples(Targets targets) {
        Range[] ranges = {targets.x(), targets.y(), targets.z()};
        long total = (long) ranges[0].size() * ranges[1].size() * ranges[2].size();
        double shrink = total <= MAX_SAMPLES ? 1 : Math.cbrt((double) total / MAX_SAMPLES);
        int[] counts = new int[3];
        while (true) {
            long product = 1;
            for (int i = 0; i < 3; i++) {
                int size = ranges[i].size();
                counts[i] = Math.min(size, Math.max(2, (int) Math.floor(size / shrink)));
                product *= counts[i];
            }
            if (product <= MAX_SAMPLES) break;
            shrink *= 1.25;
        }
        int[] xs = axis(ranges[0], counts[0]);
        int[] ys = axis(ranges[1], counts[1]);
        int[] zs = axis(ranges[2], counts[2]);
        List<BlockPos> samples = new ArrayList<>(xs.length * ys.length * zs.length);
        for (int x : xs) for (int y : ys) for (int z : zs) samples.add(new BlockPos(x, y, z));
        return samples;
    }

    /** {@code count} evenly spaced values over a range, always keeping both ends. */
    private static int[] axis(Range range, int count) {
        int size = range.size();
        int[] values = new int[count];
        for (int i = 0; i < count; i++)
            values[i] =
                    count == size
                            ? range.min() + i
                            : range.min() + (int) Math.round((double) i * (size - 1) / (count - 1));
        return values;
    }
}
