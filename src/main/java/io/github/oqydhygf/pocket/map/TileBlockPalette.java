package io.github.oqydhygf.pocket.map;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import org.jspecify.annotations.Nullable;

/**
 * A tile's block words as 16-bit references into a palette: a tile names a few hundred distinct
 * ones, so this takes half the memory of the words themselves. References are by column offset
 * ({@link MapTile#chunkDataOffset}); a full palette (65,535 words, far more than any real tile
 * holds) keeps further words by offset beside it, so no word is ever lost.
 */
final class TileBlockPalette {
    static final char OVERFLOW = 0xFFFF;

    private char[] refs = new char[0];
    // Words by reference; reference 0 is always the unknown block, word 0.
    private int[] words = new int[16];
    private int size = 1;
    private final Int2IntOpenHashMap index = new Int2IntOpenHashMap();
    // Words of the columns that reference OVERFLOW, by offset.
    private @Nullable Int2IntOpenHashMap overflow;

    TileBlockPalette() {
        index.defaultReturnValue(-1);
    }

    /** Allocates a fresh reference array for direct tile decoding and returns it. */
    char[] initRefs(int columns) {
        refs = new char[columns];
        return refs;
    }

    /**
     * Returns the palette reference for {@code word} (0 for 0, or {@link #OVERFLOW} once the
     * palette is full, in which case the caller stores the word via {@link #set}).
     */
    char intern(int word) {
        return (char) reference(word);
    }

    /** Makes room for {@code columns} column offsets. */
    void grow(int columns) {
        if (columns > refs.length) refs = java.util.Arrays.copyOf(refs, columns);
    }

    int capacity() {
        return refs.length;
    }

    int get(int off) {
        char ref = refs[off];
        return ref != OVERFLOW ? words[ref] : overflow.get(off);
    }

    void set(int off, int word) {
        int ref = reference(word);
        if (refs[off] == OVERFLOW && ref != OVERFLOW) overflow.remove(off);
        if (ref == OVERFLOW) {
            if (overflow == null) overflow = new Int2IntOpenHashMap();
            overflow.put(off, word);
        }
        refs[off] = (char) ref;
    }

    /** Copies the words of {@code count} columns from {@code off}. */
    void copyTo(int off, int[] out, int outOff, int count) {
        for (int i = 0; i < count; i++) out[outOff + i] = get(off + i);
    }

    /** Sets the words of {@code count} columns from {@code off}; all 0 for {@code null}. */
    void copyFrom(int @Nullable [] src, int srcOff, int off, int count) {
        for (int i = 0; i < count; i++) set(off + i, src == null ? 0 : src[srcOff + i]);
    }

    /** Whether the columns from {@code off} hold {@code src}'s words (all 0 for {@code null}). */
    boolean equals(int off, int @Nullable [] src, int srcOff, int count) {
        for (int i = 0; i < count; i++) {
            if (get(off + i) != (src == null ? 0 : src[srcOff + i])) return false;
        }
        return true;
    }

    long estimatedBytes() {
        // The index takes about a key, a value and some free room per word.
        return ((long) refs.length << 1)
                + ((long) words.length << 2)
                + ((long) size << 4)
                + (overflow == null ? 0 : (long) overflow.size() << 4);
    }

    private int reference(int word) {
        if (word == 0) return 0;
        int ref = index.get(word);
        if (ref >= 0) return ref;
        if (size >= OVERFLOW) return OVERFLOW;
        if (size == words.length) words = java.util.Arrays.copyOf(words, size * 2);
        words[size] = word;
        index.put(word, size);
        return size++;
    }
}
