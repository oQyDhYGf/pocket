package io.github.oqydhygf.pocket.scan;

import java.util.AbstractSet;
import java.util.Iterator;

/** Mutable checked chunks with cheap, immutable generations for an in-progress save. */
public final class SnapshotChunks extends AbstractSet<Long> {
    private SnapshotMap<Long, Boolean> values = new SnapshotMap<>();
    private boolean frozen;

    /** The current generation, which never changes. */
    public SnapshotChunks snapshot() {
        SnapshotChunks copy = new SnapshotChunks();
        copy.values = values;
        copy.frozen = true;
        return copy;
    }

    public boolean frozen() {
        return frozen;
    }

    /** Independent mutable owner sharing an immutable generation until either copy changes. */
    public SnapshotChunks copy() {
        SnapshotChunks copy = new SnapshotChunks();
        copy.values = values;
        return copy;
    }

    @Override
    public int size() {
        return values.size();
    }

    @Override
    public boolean contains(Object value) {
        return value instanceof Long key && values.containsKey(key);
    }

    @Override
    public boolean add(Long value) {
        if (frozen) throw new UnsupportedOperationException();
        if (contains(value)) return false;
        values = values.put(value, true);
        return true;
    }

    @Override
    public boolean remove(Object value) {
        if (frozen) throw new UnsupportedOperationException();
        if (!contains(value)) return false;
        values = values.remove((Long) value);
        return true;
    }

    @Override
    public void clear() {
        if (frozen) throw new UnsupportedOperationException();
        values = new SnapshotMap<>();
    }

    @Override
    public Iterator<Long> iterator() {
        var entries = values.iterator();
        return new Iterator<>() {
            public boolean hasNext() {
                return entries.hasNext();
            }

            public Long next() {
                return entries.next().getKey();
            }
        };
    }
}
