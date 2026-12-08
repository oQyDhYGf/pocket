package io.github.oqydhygf.pocket.client.screen;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Number fields in Give & summon only accept finite numbers, which SNBT can hold. */
class FormNumbersTest {
    @Test
    void finiteNumbersAreAccepted() {
        assertEquals(1.5, FormRows.parseDouble(" 1.5 "));
        assertEquals(-20.0, FormRows.parseDouble("-20"));
        assertEquals(1e3, FormRows.parseDouble("1e3"));
    }

    @Test
    void blankAndNonNumbersAreRejected() {
        for (String text : List.of("", "  ", "abc", "1,5")) {
            assertNull(FormRows.parseDouble(text), text);
        }
    }

    @Test
    void nanAndInfinityAreRejected() {
        for (String text : List.of("NaN", "Infinity", "-Infinity", "1e400")) {
            assertNull(FormRows.parseDouble(text), text);
        }
    }
}
