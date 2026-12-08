package io.github.oqydhygf.pocket.client.screen;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;

/** Splits text into lines that fit a width, breaking after spaces where it can. */
public final class WrappedLines {
    public static final int LINE = 10;

    /** How many characters of {@code value[start, end)} fit in {@code width} pixels. */
    @FunctionalInterface
    public interface Measure {
        int fit(String value, int start, int end, int width);
    }

    private WrappedLines() {}

    /** Start and end indices of each line; there is always at least one. */
    public static List<int[]> split(Font font, String value, int width) {
        return split(
                (text, start, end, w) ->
                        font.plainSubstrByWidth(text.substring(start, end), w).length(),
                value,
                width);
    }

    /**
     * {@link #split(Font, String, int)} with any measure. Each line is measured on a window that
     * grows only while every character in it fits, so long text is not copied once per line.
     */
    public static List<int[]> split(Measure measure, String value, int width) {
        List<int[]> lines = new ArrayList<>();
        int start = 0;
        int length = value.length();
        int w = Math.max(1, width);
        while (start < length) {
            // Glyphs are at least a pixel wide, so a window as wide as the line usually holds it.
            int window = Math.max(16, w);
            int end;
            int fit;
            while (true) {
                end = (int) Math.min(length, (long) start + window);
                fit = measure.fit(value, start, end, w);
                if (fit < end - start || end == length) break;
                window *= 2;
            }
            if (fit >= length - start) {
                lines.add(new int[] {start, length});
                return lines;
            }
            if (fit == 0) fit = 1;
            int lineEnd = breakAt(value, start, start + fit);
            lines.add(new int[] {start, lineEnd});
            start = lineEnd;
        }
        // Empty text, or text that ends exactly at a break: the caret starts a new line.
        lines.add(new int[] {length, length});
        return lines;
    }

    /**
     * Where to end a line that must stop by {@code limit}: after a space or comma, so words and NBT
     * entries stay whole, unless that would leave the line less than half full.
     */
    public static int breakAt(String value, int start, int limit) {
        for (int end = limit; end > start + (limit - start) / 2; end--) {
            char before = value.charAt(end - 1);
            if (before == ' ' || before == ',' || before == ';') return end;
        }
        return Math.max(start + 1, limit);
    }

    /** The line holding {@code index}; an index at a break belongs to the next line. */
    public static int lineOf(List<int[]> lines, int index) {
        for (int i = 0; i < lines.size(); i++)
            if (index < lines.get(i)[1] || i == lines.size() - 1) return i;
        return lines.size() - 1;
    }
}
