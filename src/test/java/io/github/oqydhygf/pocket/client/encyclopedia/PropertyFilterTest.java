package io.github.oqydhygf.pocket.client.encyclopedia;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class PropertyFilterTest {
    @Test
    void choicesMatchTheValueIndex() {
        var filter = PropertyFilter.choices(Set.of(0, 2));
        assertTrue(filter.matches(MetricValue.number(2)));
        assertFalse(filter.matches(MetricValue.number(1)));
        assertTrue(filter.withNegated(true).matches(MetricValue.number(1)));
        assertFalse(filter.withNegated(true).matches(MetricValue.number(0)));
    }

    @Test
    void negatedRangesRejectOverlappingIntervals() {
        var filter = new PropertyFilter(null, 4.0, 8.0).withNegated(true);
        assertTrue(filter.matches(MetricValue.number(9)));
        assertFalse(filter.matches(new MetricValue(2, 5, "2-5")));
    }

    @Test
    void missingValuesNeverMatchActiveFilters() {
        assertFalse(new PropertyFilter(true, null, null).matches(MetricValue.unavailable()));
        assertFalse(
                new PropertyFilter(null, 1.0, null)
                        .withNegated(true)
                        .matches(MetricValue.unavailable()));
        assertTrue(PropertyFilter.any().matches(MetricValue.unavailable()));
    }
}
