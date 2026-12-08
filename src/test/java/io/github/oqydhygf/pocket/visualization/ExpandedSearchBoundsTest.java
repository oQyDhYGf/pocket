package io.github.oqydhygf.pocket.visualization;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.stream.StreamSupport;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

class ExpandedSearchBoundsTest {
    private static List<AABB> sections(AABB bounds) {
        return StreamSupport.stream(ExpandedSearchBounds.sections(bounds).spliterator(), false)
                .toList();
    }

    @Test
    void includesHorizontalGraceAndDownwardPaddingWithoutIncreasingTheTop() {
        AABB input = new AABB(10, 5.6875, -4, 11, 7, -3);
        AABB expanded = ExpandedSearchBounds.of(input);
        assertEquals(new AABB(8, 1.6875, -6, 13, 7, -1), expanded);
        assertEquals(7, input.maxY);
        assertEquals(5.6875, input.minY);
    }

    @Test
    void marksTheWholeSectionForBoundsInsideOneSubchunk() {
        assertEquals(
                List.of(new AABB(0, 0, 0, 16, 16, 16)), sections(new AABB(1, 2, 3, 15, 14, 13)));
    }

    @Test
    void floorsNegativeCoordinatesAndIncludesAllEightCornerSections() {
        assertEquals(
                List.of(
                        new AABB(-32, -16, 0, -16, 0, 16),
                        new AABB(-32, -16, 16, -16, 0, 32),
                        new AABB(-32, 0, 0, -16, 16, 16),
                        new AABB(-32, 0, 16, -16, 16, 32),
                        new AABB(-16, -16, 0, 0, 0, 16),
                        new AABB(-16, -16, 16, 0, 0, 32),
                        new AABB(-16, 0, 0, 0, 16, 16),
                        new AABB(-16, 0, 16, 0, 16, 32)),
                sections(new AABB(-16.25, -0.25, 15.75, -15.75, 0.25, 16.25)));
    }

    @Test
    void includesTheMaximumBoundarySectionExactlyAsVanillaSearchDoes() {
        assertEquals(
                List.of(
                        new AABB(0, 0, 0, 16, 16, 16),
                        new AABB(0, 0, 16, 16, 16, 32),
                        new AABB(16, 0, 0, 32, 16, 16),
                        new AABB(16, 0, 16, 32, 16, 32)),
                sections(ExpandedSearchBounds.of(new AABB(14, 4, 14, 14, 4, 14))));
    }
}
