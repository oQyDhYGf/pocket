package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class MapLightingTest {
    private static final int GRAY = 0xFF808080;

    private static int channel(int argb, int shift) {
        return (argb >>> shift) & 0xFF;
    }

    @Test
    void byDayOnlyLitGroundChangesAndItGlowsWarmer() {
        assertEquals(GRAY, MapLighting.light(GRAY, 0, 0.0f));
        int lit = MapLighting.light(GRAY, 15, 0.0f);
        assertTrue(channel(lit, 16) > 0x80, "Brighter");
        assertTrue(channel(lit, 16) > channel(lit, 0), "Warmer: more red than blue");
        assertEquals(0xFF, lit >>> 24, "Keeps its alpha");
        assertEquals(0xFFFFFFFF, MapLighting.light(0xFFFFFFFF, 15, 0.0f), "Never past white");
    }

    @Test
    void atNightUnlitGroundDimsAndLitGroundStandsOut() {
        int dark = MapLighting.light(GRAY, 0, 1.0f);
        int dim = MapLighting.light(GRAY, 7, 1.0f);
        int lit = MapLighting.light(GRAY, 15, 1.0f);
        assertTrue(channel(dark, 8) < 0x40, "Dark");
        assertTrue(channel(dark, 8) > 0x20, "But not black");
        assertTrue(channel(dark, 0) > channel(dark, 16), "Bluish moonlight");
        assertTrue(channel(dim, 8) > channel(dark, 8));
        assertTrue(channel(lit, 8) > channel(dim, 8));
        assertTrue(channel(lit, 16) >= 0x78, "Lit almost as by day");
    }

    @Test
    void duskLiesBetweenDayAndNight() {
        int day = channel(MapLighting.light(GRAY, 0, 0.0f), 8);
        int dusk = channel(MapLighting.light(GRAY, 0, 0.5f), 8);
        int night = channel(MapLighting.light(GRAY, 0, 1.0f), 8);
        assertTrue(night < dusk && dusk < day);
    }

    @Test
    void darknessGoesInEvenStages() {
        assertEquals(0.0f, MapLighting.stage(-1.0f));
        assertEquals(1.0f, MapLighting.stage(2.0f));
        float step = 1.0f / MapLighting.STAGES;
        assertEquals(step, MapLighting.stage(step * 1.3f), 1e-6f);
        assertEquals(step * 2, MapLighting.stage(step * 1.7f), 1e-6f);
    }

    @Test
    void theVertexColorCarriesTheFadeAndTheDarkness() {
        assertEquals(0xFFFFFFFF, MapLighting.vertexColor(1.0f, 0.0f));
        int night = MapLighting.vertexColor(0.5f, 1.0f);
        assertEquals(128, night >>> 24);
        assertEquals(0, channel(night, 16));
        assertEquals(0xFFFF, night & 0xFFFF);
    }
}
