package io.github.oqydhygf.pocket.collection;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

class NearestSelectionTest {
    @Test
    void retainsEarlierTiesWhenCloserCandidatesDisplaceIncumbents() {
        record Candidate(String name, int distance) {}
        var nearest =
                new NearestSelection<Candidate>(2, Comparator.comparingInt(Candidate::distance));
        var earlier = new Candidate("earlier", 2);
        var later = new Candidate("later", 2);
        var closest = new Candidate("closest", 1);
        nearest.add(earlier);
        nearest.add(later);
        nearest.add(closest);
        nearest.add(new Candidate("new tie", 2));
        assertEquals(List.of(closest, earlier), nearest.sorted());
    }

    @Test
    void retainsNearestCandidatesAcrossIncrementalBatches() {
        var nearest = new NearestSelection<Integer>(3, Comparator.naturalOrder());
        List.of(9, 7, 5, 8, 1, 4, 0).forEach(nearest::add);
        assertEquals(List.of(0, 1, 4), nearest.sorted());
        nearest.add(2);
        assertEquals(List.of(0, 1, 2), nearest.sorted());
        var disabled = new NearestSelection<Integer>(0, Comparator.naturalOrder());
        disabled.add(1);
        assertEquals(List.of(), disabled.sorted());
    }
}
