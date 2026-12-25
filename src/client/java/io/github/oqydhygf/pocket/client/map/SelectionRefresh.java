package io.github.oqydhygf.pocket.client.map;

import io.github.oqydhygf.pocket.map.MapPayloads;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrays;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * Asks the server again for every chunk of a map selection, even ones the map thinks are current:
 * in batches of at most {@link MapPayloads#MAX_SURFACE_CHUNKS} chunks, a few requests at a time,
 * each sent as unseen so the server sends every surface rather than answering "unchanged".
 */
final class SelectionRefresh {
    private String dimension = "";
    private final ArrayDeque<long[]> pending = new ArrayDeque<>();
    // Sent and not answered yet, by request ID, oldest first.
    private final Int2ObjectLinkedOpenHashMap<long[]> inFlight =
            new Int2ObjectLinkedOpenHashMap<>();
    private int total;
    private int answered;
    private int finished;

    /**
     * Splits chunks into requests of at most {@code max} chunks each, row by row so each request
     * asks about chunks close together, with no chunk twice.
     */
    static List<long[]> batches(LongCollection chunks, int max) {
        long[] unique = new LongOpenHashSet(chunks).toLongArray();
        LongArrays.quickSort(
                unique,
                (a, b) -> {
                    int byZ = Integer.compare(ChunkPos.getZ(a), ChunkPos.getZ(b));
                    return byZ != 0 ? byZ : Integer.compare(ChunkPos.getX(a), ChunkPos.getX(b));
                });
        List<long[]> batches = new ArrayList<>();
        for (int from = 0; from < unique.length; from += max) {
            batches.add(Arrays.copyOfRange(unique, from, Math.min(unique.length, from + max)));
        }
        return batches;
    }

    /** Starts over with the chunks of map {@code dimension}, forgetting any refresh running. */
    void start(String dimension, LongCollection chunks) {
        cancel();
        this.dimension = dimension;
        for (long[] batch : batches(chunks, MapPayloads.MAX_SURFACE_CHUNKS)) {
            pending.add(batch);
            total += batch.length;
        }
    }

    /** The map (store key) being refreshed. */
    String dimension() {
        return dimension;
    }

    boolean running() {
        return !pending.isEmpty() || !inFlight.isEmpty();
    }

    /** The next batch to send while fewer than {@code maxInFlight} are awaited, else null. */
    long @Nullable [] next(int maxInFlight) {
        if (inFlight.size() >= maxInFlight) return null;
        return pending.poll();
    }

    /** Records a batch sent as request {@code requestId}. */
    void sent(int requestId, long[] chunks) {
        inFlight.put(requestId, chunks);
    }

    /** The chunks request {@code requestId} asked about, once it is answered; null if not ours. */
    long @Nullable [] answered(int requestId) {
        long[] chunks = inFlight.remove(requestId);
        if (chunks == null) return null;
        answered += chunks.length;
        if (!running()) finished++;
        return chunks;
    }

    /**
     * The ID of the oldest request still awaited, or {@link Integer#MAX_VALUE} if none: the map
     * view cancels only its own requests sent before it.
     */
    int oldestAwaited() {
        return inFlight.isEmpty() ? Integer.MAX_VALUE : inFlight.firstIntKey();
    }

    /** How many chunks the requests still awaited ask about. */
    int awaitedChunks() {
        int chunks = 0;
        for (long[] batch : inFlight.values()) chunks += batch.length;
        return chunks;
    }

    void cancel() {
        pending.clear();
        inFlight.clear();
        total = 0;
        answered = 0;
    }

    /** How many refreshes got every answer, counting since the game started. */
    int finished() {
        return finished;
    }

    /** How many chunks it asks about in all. */
    int total() {
        return total;
    }

    /** How far it is, from 0 to 1. */
    double progress() {
        return total == 0 ? 1.0 : (double) answered / total;
    }

    /** The batches still to send, first first (tests). */
    List<long[]> pendingForTest() {
        return new ArrayList<>(pending);
    }
}
