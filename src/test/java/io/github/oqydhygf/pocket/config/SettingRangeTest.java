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
        assertEquals(1.0 / 128, settings.mapMinZoom.get());
        assertEquals("1/128", settings.mapMinZoom.displayValue());
        assertEquals(true, settings.mapMinZoom.edit("0.5"));
        assertEquals("1/2", settings.mapMinZoom.displayValue());
        assertEquals(
                false,
                settings.mapMinZoom.edit("2"),
                "The low end stops at 1, where the high end starts");
        assertEquals(true, settings.mapMaxZoom.edit("1"), "Both ends may meet at 1");
    }

    @Test
    void fractionsAreShownAndAcceptedWhereAllowed() {
        var zoom = Setting.number("zoom", "Map", "Zoom", "", 1, 0, 2, false).withFractions();
        assertEquals(true, zoom.edit("1/64"));
        assertEquals(1.0 / 64, zoom.get());
        assertEquals("1/64", zoom.displayValue());
        assertEquals(true, zoom.edit(" 3 / 4 "));
        assertEquals(
                "0.75", zoom.displayValue(), "Only one over a whole number reads as a fraction");
        assertEquals(false, zoom.edit("1/0"));
        assertEquals(false, zoom.edit("1/2/3"));
        assertEquals(false, zoom.edit("1e-2"));
        var plain = Setting.number("plain", "Map", "Plain", "", 0.5, 0, 1, false);
        assertEquals("0.5", plain.displayValue());
        assertEquals(false, plain.edit("1/4"), "Settings without fractions keep plain numbers");
    }

    @Test
    void slidersNeedARangeWithPowerOfTwoLimits() {
        var settings = new PocketSettings(new ConfigStore(Path.of("unused.json"), ignored -> {}));
        assertEquals(true, settings.mapMinZoom.slider());
        var alone = Setting.number("alone", "Map", "Alone", "", 1, 0.5, 1, false);
        assertThrows(IllegalArgumentException.class, alone::withPowerOfTwoSlider);
        var low = Setting.number("low", "Map", "Low", "", 1, 0.5, 1, false);
        low.withRangeEnd(Setting.number("high", "Map", "High", "", 3, 1, 3, false));
        assertThrows(IllegalArgumentException.class, low::withPowerOfTwoSlider);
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
