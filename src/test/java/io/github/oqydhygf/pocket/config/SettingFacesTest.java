package io.github.oqydhygf.pocket.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.Comparator;
import org.junit.jupiter.api.Test;

class SettingFacesTest {
    @Test
    void faceOpacityIsHiddenBesideItsColorAndKeepsTheColorsRgb() {
        var settings = new PocketSettings(new ConfigStore(Path.of("unused.json"), ignored -> {}));
        var color = settings.trackerColor;
        var opacity = color.faceOpacity();
        assertSame(color, opacity.parentSetting(), "The opacity must be edited with its color");
        assertEquals(color.section(), opacity.section());
        assertEquals("Entity tracker", opacity.category());
        color.edit("#11223380");
        opacity.edit("64");
        assertSame(color, color.faceFill().parentSetting(), "Each color has its own Faces switch");
        assertEquals(0, color.faceColor(), "Faces stay empty until their switch is on");
        color.faceFill().edit("true");
        assertEquals(0x40112233, color.faceColor(), "Faces use their own alpha, not the outline's");
        opacity.edit("256");
        assertEquals(64, opacity.get(), "Opacity is bounded to a color channel");
        assertNull(settings.blockMarkerColor.faceOpacity(), "Markers have no faces");
        assertEquals(settings.blockMarkerColor.get(), settings.blockMarkerColor.faceColor());
    }

    @Test
    void pageSwitchesGateTheirTabsAndTheGlobalSwitchGatesEveryTab() {
        var settings = new PocketSettings(new ConfigStore(Path.of("unused.json"), ignored -> {}));
        settings.explosions.edit("true");
        settings.explosionExposure.edit("true");
        assertEquals("", settings.exposureRays.prerequisite());
        settings.explosionOverlays.edit("false");
        assertEquals("Explosion overlays", settings.exposureRays.prerequisite());
        assertEquals(false, settings.exposureActive());
        settings.explosionOverlays.edit("true");
        settings.entityTracker.edit("true");
        settings.blockHitboxes.edit("true");
        settings.overlays.edit("false");
        assertEquals("All overlays", settings.exposureRays.prerequisite());
        assertEquals("All overlays", settings.trackerLineThickness.prerequisite());
        assertEquals("All overlays", settings.blockHitboxLineThickness.prerequisite());
        assertEquals(
                false,
                settings.rangesActive()
                        || settings.scansActive()
                        || settings.blockHitboxesActive());
        settings.overlays.edit("true");
        assertEquals(
                true,
                settings.rangesActive()
                        && settings.scansActive()
                        && settings.blockHitboxesActive());
        for (String tab : PocketSettings.CATEGORY_ORDER)
            // Projectiles and Encyclopedias hold choices with nothing to switch off.
            if (!tab.equals("Projectiles") && !tab.equals("Encyclopedias"))
                assertEquals(
                        Boolean.class,
                        settings.store.settings().stream()
                                .filter(setting -> setting.category().equals(tab))
                                .filter(setting -> setting.parentSetting() == null)
                                .min(
                                        Comparator.comparingInt(Setting<?>::sectionOrder)
                                                .thenComparingInt(Setting::subsectionOrder))
                                .orElseThrow()
                                .get()
                                .getClass(),
                        "The first row of " + tab + " must be its on/off switch");
    }

    @Test
    void requirementsAccumulateAndRejectInvalidCompanions() {
        var a = Setting.toggle("a", "Ranges", "A", "", false);
        var b = Setting.toggle("b", "Ranges", "B", "", true);
        var value = Setting.number("value", "Ranges", "Value", "", 1, 0, 2, false);
        value.requires(a).requires(b, a);
        assertEquals("A", value.prerequisite());
        a.edit("true");
        b.edit("false");
        assertEquals(
                "B", value.prerequisite(), "A later requirement must not replace earlier ones");
        var color = Setting.color("color", "Ranges", "Color", "", 0xFFFFFFFF);
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        color.withFaceOpacity(
                                Setting.number("o", "Ranges", "O", "", 1, 0, 100, true)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        color.withFaceOpacity(
                                Setting.number("o", "Other", "O", "", 1, 0, 255, true)));
    }
}
