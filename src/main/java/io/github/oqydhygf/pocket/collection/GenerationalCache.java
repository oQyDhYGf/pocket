package io.github.oqydhygf.pocket.collection;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * A bounded, thread-safe cache that keeps what is still in use. Entries live in two generations: a
 * hit in the current one is a plain lock-free read, an entry found only in the previous one moves
 * to the current one, and when the current one fills up it becomes the previous one, dropping
 * whatever was not used since. So it holds at most twice its generation size, and entries used at
 * least once per generation are never evicted.
 */
public final class GenerationalCache<K, V> {
    private final int generationSize;
    private final UnaryOperator<K> retain;
    private volatile Map<K, V> current = new ConcurrentHashMap<>();
    private volatile Map<K, V> previous = new ConcurrentHashMap<>();

    /**
     * @param retain makes the copy of a key that is stored, for keys the caller may change later
     */
    public GenerationalCache(int generationSize, UnaryOperator<K> retain) {
        if (generationSize < 1) throw new IllegalArgumentException("generationSize");
        this.generationSize = generationSize;
        this.retain = retain;
    }

    public GenerationalCache(int generationSize) {
        this(generationSize, UnaryOperator.identity());
    }

    public @Nullable V get(K key) {
        V value = current.get(key);
        if (value != null) return value;
        value = previous.get(key);
        if (value != null) put(key, value);
        return value;
    }

    public void put(K key, V value) {
        Map<K, V> generation = current;
        generation.put(retain.apply(key), value);
        if (generation.size() < generationSize) return;
        synchronized (this) {
            if (current != generation) return;
            previous = generation;
            current = new ConcurrentHashMap<>();
        }
    }

    public boolean contains(K key) {
        return current.containsKey(key) || previous.containsKey(key);
    }

    public synchronized void clear() {
        current = new ConcurrentHashMap<>();
        previous = new ConcurrentHashMap<>();
    }
}
