package io.github.oqydhygf.pocket.client.encyclopedia;

import java.util.Set;

/**
 * A condition on one property: a flag, an inclusive range, or a set of allowed choices. Negated
 * filters keep the entries the condition rejects. Entries without a value never match. Block
 * filters must all match the same state; numeric gaps match a measured value in the range.
 */
public record PropertyFilter(
        Boolean flag, Double min, Double max, Set<Integer> choices, boolean negated) {
    public PropertyFilter {
        choices = Set.copyOf(choices);
    }

    public PropertyFilter(Boolean flag, Double min, Double max) {
        this(flag, min, max, Set.of(), false);
    }

    public static PropertyFilter any() {
        return new PropertyFilter(null, null, null);
    }

    public static PropertyFilter choices(Set<Integer> choices) {
        return new PropertyFilter(null, null, null, choices, false);
    }

    public PropertyFilter withNegated(boolean negated) {
        return new PropertyFilter(flag, min, max, choices, negated);
    }

    public boolean active() {
        return flag != null || min != null || max != null || !choices.isEmpty();
    }

    public boolean matches(MetricValue value) {
        if (!active()) return true;
        if (!value.available()) return false;
        return negated != accepts(value);
    }

    private boolean accepts(MetricValue value) {
        if (flag != null) return value.yes() == flag;
        if (!choices.isEmpty()) return choices.contains((int) value.min());
        if (!value.samples().isEmpty())
            return value.samples().stream()
                    .anyMatch(
                            sample ->
                                    (min == null || sample >= min)
                                            && (max == null || sample <= max));
        return (min == null || value.max() >= min) && (max == null || value.min() <= max);
    }
}
