package io.github.oqydhygf.pocket.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SettingNumberTest {
    @Test
    void numberFieldsAcceptPlainDecimalsWithEitherSeparator() {
        var setting = Setting.number("test.number", "Test", "Number", "", 1, 0, 10, false);
        assertTrue(setting.edit("2.5"));
        assertEquals(2.5, setting.get());
        assertTrue(setting.edit("3,25"));
        assertEquals(3.25, setting.get());
        assertTrue(setting.edit(" .5 "));
        assertEquals(0.5, setting.get());
        for (String text : new String[] {"5d", "1e1", "0x1p3", "", "-", "1,000.5", "NaN"})
            assertFalse(setting.edit(text), text);
        assertEquals(0.5, setting.get(), "Rejected text keeps the last valid value");
    }

    @Test
    void displayedNumbersUsePlainNotationThatEditsBack() {
        var setting = Setting.number("test.number", "Test", "Number", "", 1, 0, 100, false);
        setting.edit("3");
        assertEquals("3", setting.displayValue());
        setting.edit("0.0001");
        assertEquals("0.0001", setting.displayValue());
        assertTrue(setting.edit(setting.displayValue()));
        setting.edit("12.50");
        assertEquals("12.5", setting.displayValue());
    }
}
