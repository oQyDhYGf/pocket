package io.github.oqydhygf.pocket.client.screen;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class WrappedLinesTest {
    /** Every character is 6 pixels wide, as in a monospaced font. */
    private static final WrappedLines.Measure MONO =
            (value, start, end, width) -> Math.min(end - start, width / 6);

    private static List<String> lines(String value, int width) {
        return WrappedLines.split(MONO, value, width).stream()
                .map(line -> value.substring(line[0], line[1]))
                .toList();
    }

    @Test
    void shortTextIsOneLine() {
        assertEquals(List.of("say hi"), lines("say hi", 60));
        assertEquals(List.of(""), lines("", 60));
    }

    @Test
    void longTextBreaksAfterSpacesAndCommas() {
        assertEquals(List.of("say hello ", "world"), lines("say hello world", 60));
        assertEquals(List.of("{a:1,b:2,", "c:3}"), lines("{a:1,b:2,c:3}", 60));
    }

    @Test
    void wordsLongerThanALineAreCut() {
        assertEquals(List.of("abcdefghij", "klmno"), lines("abcdefghijklmno", 60));
    }

    @Test
    void textThatExactlyFillsALineStaysOneLine() {
        assertEquals(List.of("abcdefghij"), lines("abcdefghij", 60));
    }

    @Test
    void tooNarrowStillAdvancesOneCharacterPerLine() {
        // The last cut ends at the end of the text, so the caret starts a new, empty line.
        assertEquals(List.of("a", "b", "c", ""), lines("abc", 1));
    }

    @Test
    void zeroWidthCharactersGrowTheWindow() {
        // Combining marks take no room, so a line can hold far more characters than pixels.
        WrappedLines.Measure marks =
                (value, start, end, width) -> {
                    int used = 0;
                    for (int i = start; i < end; i++) {
                        int w = value.charAt(i) == '́' ? 0 : 6;
                        if (used + w > width) return i - start;
                        used += w;
                    }
                    return end - start;
                };
        String value = "a" + "́".repeat(100) + "b c";
        List<int[]> wrapped = WrappedLines.split(marks, value, 12);
        assertEquals(List.of("a" + "́".repeat(100) + "b", " c"), text(value, wrapped));
    }

    @Test
    void measuresEachCharacterAboutOnce() {
        // A full command block (32,500 characters) must not be measured once per line.
        String value = "summon zombie ~ ~ ~ {Tags:[a,b,c]} ".repeat(930);
        AtomicLong measured = new AtomicLong();
        WrappedLines.Measure counting =
                (text, start, end, width) -> {
                    measured.addAndGet(end - start);
                    return MONO.fit(text, start, end, width);
                };
        List<int[]> wrapped = WrappedLines.split(counting, value, 300);
        assertTrue(wrapped.size() > 500, "lines: " + wrapped.size());
        assertTrue(
                measured.get() < 8L * value.length(),
                "measured " + measured.get() + " characters for " + value.length());
        assertEquals(value, String.join("", text(value, wrapped)));
    }

    @Test
    void lineOfPlacesBreakIndicesOnTheNextLine() {
        List<int[]> wrapped = WrappedLines.split(MONO, "say hello world", 60);
        assertEquals(0, WrappedLines.lineOf(wrapped, 0));
        assertEquals(0, WrappedLines.lineOf(wrapped, 9));
        assertEquals(1, WrappedLines.lineOf(wrapped, 10));
        assertEquals(1, WrappedLines.lineOf(wrapped, 15));
    }

    private static List<String> text(String value, List<int[]> lines) {
        return lines.stream().map(line -> value.substring(line[0], line[1])).toList();
    }
}
