package io.github.oqydhygf.pocket.client.encyclopedia;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.TreeSet;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Exact coordinate partitioning, rather than a pixel grid or the shape's single bounding box. */
public final class CollisionGeometry {
    public record FaceGaps(List<Double> pixels, double openFraction) {
        public MetricValue value() {
            if (pixels.isEmpty()) return MetricValue.unavailable();
            return new MetricValue(
                    pixels.getFirst(),
                    pixels.getLast(),
                    UiText.format(
                            "%s px",
                            String.join(", ", pixels.stream().map(MetricValue::format).toList())));
        }
    }

    private final List<AABB> boxes;
    private final List<AABB> internalBoxes;
    private final EnumMap<Direction, FaceGaps> faces = new EnumMap<>(Direction.class);
    private final double width;
    private final double height;
    private final double depth;

    public CollisionGeometry(List<AABB> boxes) {
        this(boxes, boxes);
    }

    public CollisionGeometry(List<AABB> boxes, List<AABB> internalBoxes) {
        this.boxes = List.copyOf(boxes);
        this.internalBoxes = List.copyOf(internalBoxes);
        width = span(0);
        height = span(1);
        depth = span(2);
        for (int axis = 0; axis < 3; axis++) measureAxis(axis);
    }

    public List<AABB> boxes() {
        return boxes;
    }

    public List<AABB> internalBoxes() {
        return internalBoxes;
    }

    public static CollisionGeometry from(VoxelShape shape) {
        return new CollisionGeometry(shape.toAabbs(), VoxelCells.boxes(shape));
    }

    public FaceGaps face(Direction direction) {
        return faces.get(direction);
    }

    public double width() {
        return width;
    }

    public double height() {
        return height;
    }

    public double depth() {
        return depth;
    }

    public MetricValue sideGaps() {
        TreeSet<Double> values = new TreeSet<>();
        for (Direction direction : Direction.Plane.HORIZONTAL)
            values.addAll(face(direction).pixels());
        return new FaceGaps(List.copyOf(values), 0).value();
    }

    private double span(int axis) {
        if (boxes.isEmpty()) return 0;
        double min = boxes.stream().mapToDouble(box -> min(box, axis)).min().orElse(0);
        double max = boxes.stream().mapToDouble(box -> max(box, axis)).max().orElse(0);
        return (max - min) * 16;
    }

    private void measureAxis(int axis) {
        Direction negative =
                Direction.fromAxisAndDirection(
                        Direction.Axis.values()[axis], Direction.AxisDirection.NEGATIVE);
        Direction positive = negative.getOpposite();
        int u = (axis + 1) % 3, v = (axis + 2) % 3;
        List<Double> us = partition(u), vs = partition(v);
        // Sort once per axis; every projected cell can merge this same interval order.
        List<AABB> ordered =
                boxes.stream().sorted(Comparator.comparingDouble(box -> min(box, axis))).toList();
        TreeSet<Double> negativeGaps = new TreeSet<>(), positiveGaps = new TreeSet<>();
        double open = 0;
        for (int i = 1; i < us.size(); i++) {
            double um = (us.get(i - 1) + us.get(i)) / 2;
            List<AABB> column =
                    ordered.stream().filter(box -> um > min(box, u) && um < max(box, u)).toList();
            for (int j = 1; j < vs.size(); j++) {
                double vm = (vs.get(j - 1) + vs.get(j)) / 2;
                boolean covered = false;
                double lo = 0, hi = 0;
                for (AABB box : column) {
                    if (vm <= min(box, v) || vm >= max(box, v)) continue;
                    double nextLo = min(box, axis), nextHi = max(box, axis);
                    if (!covered) {
                        lo = nextLo;
                        hi = nextHi;
                        covered = true;
                    } else if (nextLo <= hi + 1.0E-9) hi = Math.max(hi, nextHi);
                    else {
                        negativeGaps.add(gap(negative, lo, hi));
                        positiveGaps.add(gap(positive, lo, hi));
                        lo = nextLo;
                        hi = nextHi;
                    }
                }
                if (covered) {
                    negativeGaps.add(gap(negative, lo, hi));
                    positiveGaps.add(gap(positive, lo, hi));
                } else open += (us.get(i) - us.get(i - 1)) * (vs.get(j) - vs.get(j - 1));
            }
        }
        faces.put(negative, new FaceGaps(List.copyOf(negativeGaps), Math.clamp(open, 0, 1)));
        faces.put(positive, new FaceGaps(List.copyOf(positiveGaps), Math.clamp(open, 0, 1)));
    }

    private List<Double> partition(int axis) {
        TreeSet<Double> points = new TreeSet<>(List.of(0.0, 1.0));
        for (AABB box : boxes) {
            points.add(Math.clamp(min(box, axis), 0, 1));
            points.add(Math.clamp(max(box, axis), 0, 1));
        }
        return List.copyOf(points);
    }

    private static double gap(Direction face, double lo, double hi) {
        double result =
                16 * (face.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1 - hi : lo);
        return result == 0 ? 0 : result;
    }

    public static double min(AABB box, int axis) {
        return switch (axis) {
            case 0 -> box.minX;
            case 1 -> box.minY;
            default -> box.minZ;
        };
    }

    public static double max(AABB box, int axis) {
        return switch (axis) {
            case 0 -> box.maxX;
            case 1 -> box.maxY;
            default -> box.maxZ;
        };
    }
}
