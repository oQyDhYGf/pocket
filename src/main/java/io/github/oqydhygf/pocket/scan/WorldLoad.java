package io.github.oqydhygf.pocket.scan;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Owns only the current world's asynchronous load; abandoned results are never cached. */
public final class WorldLoad<T> {
    private String key;
    private CompletableFuture<T> future;

    public void retain(String current) {
        if (Objects.equals(key, current)) return;
        if (future != null) future.cancel(false);
        key = current;
        future = null;
    }

    public CompletableFuture<T> get(String current, Function<String, CompletableFuture<T>> load) {
        retain(current);
        if (future == null) future = load.apply(current);
        return future;
    }

    public void clear() {
        retain(null);
    }
}
