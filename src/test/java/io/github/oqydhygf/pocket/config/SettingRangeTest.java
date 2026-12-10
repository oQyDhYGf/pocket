package io.github.oqydhygf.pocket.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class SettingRangeTest {
    @Test
    void theHighEndIsEditedInTheLowEndsRow() {
        var settings = new PocketSettings(new ConfigStore(Path.of("unused.json"), ignored -> {}));
        assertSame(settings.mapMaxZoom, settings.mapMinZoom.rangeEnd());
        assertSame(settings.mapMinZoom, settings.mapMaxZoom.parentSetting());
        assertEquals(settings.mapMinZoom.section(), settings.mapMaxZoom.section());
        assertEquals(1.0 / 32, settings.mapMinZoom.get());
        assertEquals(true, settings.mapMinZoom.edit("0.5"));
        assertEquals(false, settings.mapMinZoom.edit("32"), "The low end stops at the high end's");
    }

    @Test
    void rangesRejectOverlappingOrMismatchedEnds() {
        var low = Setting.number("low", "Map", "Low", "", 1, 0, 10, false);
        assertThrows(
                IllegalArgumentException.class,
                () -> low.withRangeEnd(Setting.number("high", "Map", "High", "", 9, 5, 20, false)),
                "Ends whose allowed values overlap could cross");
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        low.withRangeEnd(
                                Setting.number("high", "Other", "High", "", 20, 10, 20, false)));
        var high = Setting.number("high", "Map", "High", "", 20, 10, 20, false);
        low.withRangeEnd(high);
        assertThrows(IllegalArgumentException.class, () -> low.withRangeEnd(high));
    }
}
