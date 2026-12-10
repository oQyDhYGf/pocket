package io.github.oqydhygf.pocket.client.map;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * The chunks selected on the map, per dimension, for the world the client is in: kept while the map
 * is closed and reopened, and forgotten when the world is left.
 */
public final class MapChunkSelection {
    private final Map<String, LongOpenHashSet> byDimension = new HashMap<>();
    // Worked out once per change of a dimension's selection, as the map shows it every frame.
    private final Map<String, Extent> extents = new HashMap<>();

    /**
     * What a dimension's selection covers: how many chunks, and the blocks they span from one
     * corner to the other (both included).
     */
    public record Extent(int chunks, int minX, int minZ, int maxX, int maxZ) {
        /** How many blocks the selected chunks cover, from above. */
        public long blocks() {
            return chunks * 256L;
        }

        /**
         * The box from corner to corner, from {@code minY} to {@code maxY}, as commands (and
         * WorldEdit) take it: {@code minX minY minZ maxX maxY maxZ}.
         */
        public String box(int minY, int maxY) {
            return minX + " " + minY + " " + minZ + " " + maxX + " " + maxY + " " + maxZ;
        }
    }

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
        if (selected) {
            if (!byDimension.computeIfAbsent(dimension, d -> new LongOpenHashSet()).add(chunk)) {
                return false;
            }
            extents.remove(dimension);
            return true;
        }
        LongOpenHashSet chunks = byDimension.get(dimension);
        if (chunks == null || !chunks.remove(chunk)) return false;
        if (chunks.isEmpty()) byDimension.remove(dimension);
        extents.remove(dimension);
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

    /** What a dimension's selection covers, or {@code null} when nothing is selected there. */
    public @Nullable Extent extent(String dimension) {
        LongOpenHashSet chunks = byDimension.get(dimension);
        if (chunks == null || chunks.isEmpty()) return null;
        Extent extent = extents.get(dimension);
        if (extent != null) return extent;
        int minX = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        LongIterator it = chunks.iterator();
        while (it.hasNext()) {
            long chunk = it.nextLong();
            int cx = ChunkPos.getX(chunk);
            int cz = ChunkPos.getZ(chunk);
            minX = Math.min(minX, cx);
            minZ = Math.min(minZ, cz);
            maxX = Math.max(maxX, cx);
            maxZ = Math.max(maxZ, cz);
        }
        extent =
                new Extent(chunks.size(), minX << 4, minZ << 4, (maxX << 4) + 15, (maxZ << 4) + 15);
        extents.put(dimension, extent);
        return extent;
    }

    /** Deselects every chunk of a dimension. */
    public void clear(String dimension) {
        byDimension.remove(dimension);
        extents.remove(dimension);
    }

    /** Deselects everything, in every dimension. */
    public void clearAll() {
        byDimension.clear();
        extents.clear();
    }
}
