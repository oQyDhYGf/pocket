package io.github.oqydhygf.pocket.client.map;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.world.level.ChunkPos;

/**
 * The chunks selected on the map, per dimension, for the world the client is in: kept while the map
 * is closed and reopened, and forgotten when the world is left.
 */
public final class MapChunkSelection {
    private final Map<String, LongOpenHashSet> byDimension = new HashMap<>();

    /** Whether chunk {@code (cx, cz)} of a dimension is selected. */
    public boolean contains(String dimension, int cx, int cz) {
        LongOpenHashSet chunks = byDimension.get(dimension);
        return chunks != null && chunks.contains(ChunkPos.pack(cx, cz));
    }

    /**
     * Selects chunk {@code (cx, cz)} of a dimension, or with {@code selected} false deselects it.
     *
     * @return whether that changed the selection
     */
    public boolean set(String dimension, int cx, int cz, boolean selected) {
        long chunk = ChunkPos.pack(cx, cz);
        if (selected)
            return byDimension.computeIfAbsent(dimension, d -> new LongOpenHashSet()).add(chunk);
        LongOpenHashSet chunks = byDimension.get(dimension);
        if (chunks == null || !chunks.remove(chunk)) return false;
        if (chunks.isEmpty()) byDimension.remove(dimension);
        return true;
    }

    /**
     * Selects (or deselects) every chunk on the straight line from chunk {@code (fromX, fromZ)} to
     * {@code (toX, toZ)}, both included, so a fast drag leaves no gaps.
     */
    public void setLine(
            String dimension, int fromX, int fromZ, int toX, int toZ, boolean selected) {
        int dx = Math.abs(toX - fromX);
        int dz = Math.abs(toZ - fromZ);
        int sx = Integer.signum(toX - fromX);
        int sz = Integer.signum(toZ - fromZ);
        int x = fromX;
        int z = fromZ;
        // Steps one chunk at a time, sideways or along, never corner to corner: each chunk the line
        // crosses is set, like the cells a drawn line passes through.
        int error = dx - dz;
        set(dimension, x, z, selected);
        while (x != toX || z != toZ) {
            if (x != toX && (z == toZ || 2 * error > -dz)) {
                error -= dz;
                x += sx;
            } else {
                error += dx;
                z += sz;
            }
            set(dimension, x, z, selected);
        }
    }

    /** How many chunks of a dimension are selected. */
    public int count(String dimension) {
        LongOpenHashSet chunks = byDimension.get(dimension);
        return chunks == null ? 0 : chunks.size();
    }

    /** The selected chunks of a dimension, packed as {@link ChunkPos#pack}; read only. */
    public LongSet chunks(String dimension) {
        LongOpenHashSet chunks = byDimension.get(dimension);
        return chunks == null ? LongSets.EMPTY_SET : LongSets.unmodifiable(chunks);
    }

    /** Deselects every chunk of a dimension. */
    public void clear(String dimension) {
        byDimension.remove(dimension);
    }

    /** Deselects everything, in every dimension. */
    public void clearAll() {
        byDimension.clear();
    }
}
