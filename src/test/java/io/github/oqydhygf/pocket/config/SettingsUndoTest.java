package io.github.oqydhygf.pocket.config;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class SettingsUndoTest {
    @Test
    void resetRestoresValuesAndColorsWithoutOverwritingLaterEditsOrOtherCategories() {
        var reach = Setting.number("reach", "Projectiles", "Reach", "", 3, 0, 64, false);
        var color = Setting.color("color", "Projectiles", "Color", "", 0xFFFFFFFF);
        var later = Setting.number("later", "Projectiles", "Later", "", 1, 0, 64, false);
        var other = Setting.toggle("other", "Rendering", "Other", "", false);
        reach.edit("7");
        color.edit("#55FFFF80");
        later.edit("9");
        other.edit("true");
        var undo = new SettingsUndo();
        undo.reset(List.of(reach, color, later));
        assertTrue(undo.available());
        assertEquals(3, reach.get());
        later.edit("12");
        undo.restore();
        assertEquals(7, reach.get());
        assertEquals(0x8055FFFF, color.get());
        assertEquals(12, later.get());
        assertTrue(other.get());
        assertFalse(undo.available());
    }

    @Test
    void prerequisitesLeavePreconfiguredValuesIntact() {
        var enabled = Setting.toggle("enabled", "Test", "Enabled", "", false);
        var range =
                Setting.number("range", "Test", "Range", "", 3, 0, 64, false)
                        .withUnit("blocks")
                        .requires(enabled);
        assertEquals("Enabled", range.prerequisite());
        assertTrue(range.edit("7"));
        enabled.edit("true");
        assertEquals("", range.prerequisite());
        assertEquals(7, range.get());
        assertEquals("blocks", range.unit());
    }
}
