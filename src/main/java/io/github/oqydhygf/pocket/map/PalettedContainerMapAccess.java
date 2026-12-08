package io.github.oqydhygf.pocket.map;

import java.util.function.ToIntFunction;

/**
 * Block state ID extraction for {@code PalettedContainer<BlockState>}, implemented by {@code
 * PalettedContainerMapMixin}. Reads entries by storage index (no per-block x/y/z index math) and
 * maps each run of identical states once.
 */
public interface PalettedContainerMapAccess {
    /**
     * Fills {@code out4096} in {@code (y << 8) | (z << 4) | x} order with {@code idOf} applied to
     * each block state. All 4,096 entries are read, but {@code idOf} only runs when an entry
     * differs from the previous one (once in total for a single-state section).
     *
     * @return {@code true} if at least one entry mapped to a non-zero ID
     */
    boolean pocket$extractBlockStateIds(int[] out4096, ToIntFunction<Object> idOf);
}
