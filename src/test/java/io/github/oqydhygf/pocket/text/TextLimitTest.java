package io.github.oqydhygf.pocket.text;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class TextLimitTest {
    @Test
    void textCutToALimitKeepsWholeCharacters() {
        assertEquals("ab", TextLimit.cut("ab", 2));
        assertEquals("ab", TextLimit.cut("abc", 2));
        assertEquals("a", TextLimit.cut("a\uD83D\uDE00", 2));
        assertEquals("a\uD83D\uDE00", TextLimit.cut("a\uD83D\uDE00b", 3));
        assertEquals("", TextLimit.cut("\uD83D\uDE00", 1));
    }
}
