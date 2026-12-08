package io.github.oqydhygf.pocket.collection;

import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/** Bounded nearest-first selection; ties retain the earlier candidate. */
public final class NearestSelection<T> {
    private record Candidate<T>(T value, long sequence) {}

    private final int limit;
    private final Comparator<Candidate<T>> order;
    private final PriorityQueue<Candidate<T>> items;
    private long sequence;

    public NearestSelection(int limit, Comparator<T> order) {
        this.limit = Math.max(0, limit);
        this.order =
                Comparator.<Candidate<T>, T>comparing(Candidate::value, order)
                        .thenComparingLong(Candidate::sequence);
        items = new PriorityQueue<>(Math.max(1, this.limit), this.order.reversed());
    }

    public void add(T item) {
        if (limit == 0) return;
        Candidate<T> candidate = new Candidate<>(item, sequence++);
        if (items.size() < limit) items.add(candidate);
        else if (order.compare(candidate, items.peek()) < 0) {
            items.remove();
            items.add(candidate);
        }
    }

    public List<T> sorted() {
        return items.stream().sorted(order).map(Candidate::value).toList();
    }
}
