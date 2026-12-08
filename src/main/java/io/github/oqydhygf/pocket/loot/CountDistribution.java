package io.github.oqydhygf.pocket.loot;

import java.util.Arrays;

/**
 * Probabilities of each item count, from {@link #offset()} upward. Loot functions may briefly make
 * counts negative; an item stack reads any count at or below zero as empty, so {@link
 * #nonNegative()} folds them into zero after each step, as the game does.
 */
public final class CountDistribution {
    /**
     * Counts beyond this either way are not modeled: building one throws {@link TooLarge}, and the
     * caller falls back to sampling instead.
     */
    public static final int MAX_COUNT = 4096;

    private static final double NEGLIGIBLE = 1e-12;
    private static final CountDistribution NONE = point(0);

    private final int offset;
    private final double[] probabilities;

    private CountDistribution(int offset, double[] probabilities) {
        checkRange(offset, (long) offset + probabilities.length - 1);
        this.offset = offset;
        this.probabilities = probabilities;
    }

    /** Thrown, before anything is allocated, for counts beyond {@link #MAX_COUNT}. */
    public static final class TooLarge extends RuntimeException {
        TooLarge(String message) {
            super(message, null, false, false);
        }
    }

    /** Checks that every count from low to high is modeled, before an array that size is made. */
    private static void checkRange(double low, double high) {
        if (!(low >= -MAX_COUNT && high <= MAX_COUNT))
            throw new TooLarge("Counts " + low + " to " + high);
    }

    public static CountDistribution none() {
        return NONE;
    }

    public static CountDistribution point(int count) {
        return new CountDistribution(count, new double[] {1});
    }

    /** {@code Mth.nextInt}: every integer from min to max equally likely, or min when max ≤ min. */
    public static CountDistribution uniform(int min, int max) {
        if (max <= min) return point(min);
        checkRange(min, max);
        double[] p = new double[max - min + 1];
        Arrays.fill(p, 1.0 / p.length);
        return new CountDistribution(min, p);
    }

    /** Successes in {@code trials} independent tries that each succeed with {@code chance}. */
    public static CountDistribution binomial(int trials, double chance) {
        if (trials <= 0) return point(0);
        checkRange(0, trials);
        double q = Math.clamp(chance, 0, 1);
        double[] p = new double[trials + 1];
        p[0] = 1;
        for (int i = 0; i < trials; i++)
            for (int k = i + 1; k >= 0; k--) p[k] = p[k] * (1 - q) + (k > 0 ? p[k - 1] * q : 0);
        return new CountDistribution(0, p);
    }

    /**
     * {@code Math.round(scale * u)} for {@code u} uniform on [min, max), the bonus a looting count
     * increase adds. A point when max ≤ min, as {@code Mth.nextFloat} returns min then.
     */
    public static CountDistribution roundedScaledUniform(int scale, double min, double max) {
        if (max <= min) {
            checkRange(scale * min, scale * min);
            return point((int) Math.round(scale * min));
        }
        double low = scale * min, high = scale * max, width = high - low;
        checkRange(Math.floor(low + 0.5), Math.floor(high + 0.5));
        int first = (int) Math.floor(low + 0.5), last = (int) Math.floor(high + 0.5);
        double[] p = new double[last - first + 1];
        for (int k = first; k <= last; k++) {
            double overlap = Math.min(high, k + 0.5) - Math.max(low, k - 0.5);
            if (overlap > 0) p[k - first] = overlap / width;
        }
        return new CountDistribution(first, p).trimmed();
    }

    /** Each count multiplied by {@code factor}, such as a level times a whole-number provider. */
    public CountDistribution scaled(int factor) {
        if (factor == 1) return this;
        if (factor == 0) return point(0);
        long low = (long) offset * factor, high = (long) max() * factor;
        checkRange(Math.min(low, high), Math.max(low, high));
        int min = (int) Math.min(low, high);
        int max = (int) Math.max(low, high);
        double[] p = new double[max - min + 1];
        for (int i = 0; i < probabilities.length; i++)
            p[(offset + i) * factor - min] += probabilities[i];
        return new CountDistribution(min, p).trimmed();
    }

    /** The count of two independent amounts added together. */
    public CountDistribution plus(CountDistribution other) {
        checkRange(offset + other.offset, max() + other.max());
        double[] p = new double[probabilities.length + other.probabilities.length - 1];
        for (int i = 0; i < probabilities.length; i++) {
            if (probabilities[i] == 0) continue;
            for (int j = 0; j < other.probabilities.length; j++)
                p[i + j] += probabilities[i] * other.probabilities[j];
        }
        return new CountDistribution(offset + other.offset, p).trimmed();
    }

    /** Folds every count at or below zero into zero, as an empty stack reads. */
    public CountDistribution nonNegative() {
        return clamped(0, Integer.MAX_VALUE);
    }

    /** Each count limited to min and max as {@code Mth.clamp} does: max wins when min > max. */
    public CountDistribution clamped(int min, int max) {
        if (offset >= min && max() <= max) return this;
        int low = clamp(offset, min, max), high = clamp(max(), min, max);
        double[] p = new double[high - low + 1];
        for (int i = 0; i < probabilities.length; i++)
            p[clamp(offset + i, min, max) - low] += probabilities[i];
        return new CountDistribution(low, p).trimmed();
    }

    private static int clamp(int value, int min, int max) {
        return Math.min(Math.max(value, min), max);
    }

    /** This with probability {@code weight}, otherwise {@code other}. */
    public CountDistribution mixedWith(double weight, CountDistribution other) {
        if (weight >= 1) return this;
        if (weight <= 0) return other;
        return Mixture.of(this, weight).add(other, 1 - weight).result();
    }

    /** The total after a random number of independent repeats, chosen by {@code times}. */
    public CountDistribution repeated(CountDistribution times) {
        if (times.offset < 0) throw new IllegalArgumentException("Negative repeat count");
        Mixture total = new Mixture();
        CountDistribution sum = point(0);
        for (int n = 0; n <= times.max(); n++) {
            if (n >= times.offset) total.add(sum, times.probability(n));
            if (n < times.max()) sum = sum.plus(this);
        }
        return total.result();
    }

    public double probability(int count) {
        int i = count - offset;
        return i < 0 || i >= probabilities.length ? 0 : probabilities[i];
    }

    /** The chance of at least one item. */
    public double chance() {
        double none = 0;
        for (int i = 0; i < probabilities.length && offset + i <= 0; i++) none += probabilities[i];
        return Math.clamp(1 - none, 0, 1);
    }

    public double average() {
        double sum = 0;
        for (int i = 0; i < probabilities.length; i++) sum += (offset + i) * probabilities[i];
        return sum;
    }

    public int min() {
        return offset;
    }

    public int max() {
        return offset + probabilities.length - 1;
    }

    /** Drops impossible counts at both ends, so ranges show only what can happen. */
    private CountDistribution trimmed() {
        int first = 0, last = probabilities.length - 1;
        while (first < last && probabilities[first] <= NEGLIGIBLE) first++;
        while (last > first && probabilities[last] <= NEGLIGIBLE) last--;
        if (first == 0 && last == probabilities.length - 1) return this;
        return new CountDistribution(
                offset + first, Arrays.copyOfRange(probabilities, first, last + 1));
    }

    @Override
    public String toString() {
        return "CountDistribution[" + offset + ": " + Arrays.toString(probabilities) + "]";
    }

    /** A weighted sum of distributions; weight not added is the chance of no items. */
    public static final class Mixture {
        private int offset = Integer.MAX_VALUE;
        private double[] sum = new double[0];
        private double weight;

        static Mixture of(CountDistribution distribution, double weight) {
            return new Mixture().add(distribution, weight);
        }

        public Mixture add(CountDistribution distribution, double weight) {
            if (weight <= 0) return this;
            int low = Math.min(offset, distribution.offset);
            int high =
                    Math.max(
                            sum.length == 0 ? Integer.MIN_VALUE : offset + sum.length - 1,
                            distribution.max());
            if (low != offset || high - low + 1 != sum.length) {
                double[] grown = new double[high - low + 1];
                if (sum.length > 0) System.arraycopy(sum, 0, grown, offset - low, sum.length);
                sum = grown;
                offset = low;
            }
            for (int i = 0; i < distribution.probabilities.length; i++)
                sum[distribution.offset + i - offset] += distribution.probabilities[i] * weight;
            this.weight += weight;
            return this;
        }

        /** The mixture, with any weight not added going to zero items. */
        public CountDistribution result() {
            Mixture complete = new Mixture();
            complete.offset = offset;
            complete.sum = sum.clone();
            complete.weight = weight;
            if (weight < 1 - NEGLIGIBLE) complete.add(point(0), 1 - weight);
            if (complete.sum.length == 0) return point(0);
            return new CountDistribution(complete.offset, complete.sum).trimmed();
        }
    }
}
