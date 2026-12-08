package io.github.oqydhygf.pocket.loot;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class CountDistributionTest {
    private static final double EPSILON = 1e-12;

    private static void assertProbabilities(CountDistribution count, double... expected) {
        assertEquals(0, count.min(), "Probabilities start at zero items");
        assertEquals(expected.length - 1, count.max(), count.toString());
        for (int i = 0; i < expected.length; i++)
            assertEquals(expected[i], count.probability(i), EPSILON, "count " + i);
    }

    @Test
    void uniformCoversEveryWholeNumberEqually() {
        var count = CountDistribution.uniform(0, 2);
        assertProbabilities(count, 1 / 3.0, 1 / 3.0, 1 / 3.0);
        assertEquals(2 / 3.0, count.chance(), EPSILON);
        assertEquals(1, count.average(), EPSILON);
    }

    @Test
    void uniformWithMaxNotAboveMinIsTheMin() {
        var same = CountDistribution.uniform(2, 2);
        assertEquals(2, same.min());
        assertEquals(2, same.max());
        assertEquals(1, same.probability(2), EPSILON);
        var reversed = CountDistribution.uniform(3, 1);
        assertEquals(3, reversed.min());
        assertEquals(3, reversed.average(), EPSILON);
    }

    @Test
    void lootingBonusRoundsTheScaledFraction() {
        // Math.round(level * u) for u in [0, 1): halves at the ends, whole steps inside.
        assertProbabilities(CountDistribution.roundedScaledUniform(1, 0, 1), 0.5, 0.5);
        assertProbabilities(
                CountDistribution.roundedScaledUniform(3, 0, 1),
                1 / 6.0,
                1 / 3.0,
                1 / 3.0,
                1 / 6.0);
        assertEquals(1.5, CountDistribution.roundedScaledUniform(3, 0, 1).average(), EPSILON);
    }

    @Test
    void rottenFleshWithLootingThree() {
        var count =
                CountDistribution.uniform(0, 2)
                        .plus(CountDistribution.roundedScaledUniform(3, 0, 1))
                        .nonNegative();
        assertEquals(2.5, count.average(), EPSILON);
        assertEquals(5, count.max());
        assertEquals(1 - 1 / 18.0, count.chance(), EPSILON);
    }

    @Test
    void negativeCountsReadAsEmptyStacks() {
        // A wither skeleton's coal: -1 to 1, then looting adds to whatever an empty stack reads.
        var plain = CountDistribution.uniform(-1, 1).nonNegative();
        assertProbabilities(plain, 2 / 3.0, 1 / 3.0);
        var looting = plain.plus(CountDistribution.roundedScaledUniform(1, 0, 1)).nonNegative();
        assertEquals(2 / 3.0, looting.chance(), EPSILON);
        // Folding happens per step: adding the bonus before folding would differ.
        var unfolded =
                CountDistribution.uniform(-1, 1)
                        .plus(CountDistribution.roundedScaledUniform(1, 0, 1))
                        .nonNegative();
        assertEquals(0.5, unfolded.chance(), EPSILON);
    }

    @Test
    void binomialMatchesPascal() {
        assertProbabilities(CountDistribution.binomial(3, 0.5), 1 / 8.0, 3 / 8.0, 3 / 8.0, 1 / 8.0);
        assertProbabilities(CountDistribution.binomial(0, 0.5), 1);
    }

    @Test
    void scaledMultipliesCounts() {
        var count = CountDistribution.binomial(2, 0.5).scaled(3);
        assertEquals(0.25, count.probability(0), EPSILON);
        assertEquals(0.5, count.probability(3), EPSILON);
        assertEquals(0.25, count.probability(6), EPSILON);
        assertEquals(0, count.probability(1), EPSILON);
    }

    @Test
    void mixtureGivesMissingWeightToNoItems() {
        var count = CountDistribution.point(2).mixedWith(0.25, CountDistribution.none());
        assertEquals(0.25, count.chance(), EPSILON);
        assertEquals(0.5, count.average(), EPSILON);
        var mixture = new CountDistribution.Mixture().add(CountDistribution.point(1), 0.1);
        assertEquals(0.1, mixture.result().chance(), EPSILON);
        assertEquals(0.1, mixture.result().chance(), EPSILON, "Reading a result changes nothing");
    }

    @Test
    void repeatedAddsIndependentRolls() {
        var rolls = CountDistribution.uniform(1, 3);
        assertEquals(rolls.toString(), CountDistribution.point(1).repeated(rolls).toString());
        var twice = CountDistribution.uniform(0, 1).repeated(CountDistribution.point(2));
        assertProbabilities(twice, 0.25, 0.5, 0.25);
        assertProbabilities(CountDistribution.point(4).repeated(CountDistribution.point(0)), 1);
    }

    @Test
    void clampedFoldsBothEnds() {
        var count = CountDistribution.uniform(0, 4).clamped(1, 2);
        assertEquals(1, count.min());
        assertEquals(2, count.max());
        assertEquals(0.4, count.probability(1), EPSILON);
        assertEquals(0.6, count.probability(2), EPSILON);
    }

    @Test
    void clampedLikeMthWhenMinIsAboveMax() {
        var count = CountDistribution.uniform(0, 4).clamped(3, 1);
        assertEquals(1, count.min());
        assertEquals(1, count.max());
        assertEquals(1, count.probability(1), EPSILON);
    }

    @Test
    void countsTooLargeToModelThrowBeforeAllocating() {
        assertThrows(
                CountDistribution.TooLarge.class,
                () -> CountDistribution.uniform(0, Integer.MAX_VALUE));
        assertThrows(
                CountDistribution.TooLarge.class,
                () -> CountDistribution.uniform(Integer.MIN_VALUE, 0));
        assertThrows(
                CountDistribution.TooLarge.class,
                () -> CountDistribution.binomial(Integer.MAX_VALUE, 0.5));
        assertThrows(
                CountDistribution.TooLarge.class,
                () -> CountDistribution.roundedScaledUniform(3, 0, Float.POSITIVE_INFINITY));
        assertThrows(
                CountDistribution.TooLarge.class,
                () -> CountDistribution.roundedScaledUniform(3, Float.NaN, 1));
        var big = CountDistribution.uniform(0, CountDistribution.MAX_COUNT);
        assertThrows(CountDistribution.TooLarge.class, () -> big.plus(big));
        assertThrows(CountDistribution.TooLarge.class, () -> big.scaled(Integer.MAX_VALUE));
    }
}
