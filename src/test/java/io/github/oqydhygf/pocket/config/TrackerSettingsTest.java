package io.github.oqydhygf.pocket.config;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TrackerSettingsTest {
    @TempDir Path directory;

    @Test
    void currentTickStartsOffAndRespectsTrackerAndMasterSwitches() {
        var settings =
                new PocketSettings(
                        new ConfigStore(
                                directory.resolve("pocket.json"), message -> fail(message)));
        assertFalse(settings.trackerCurrentTick.get());
        assertEquals("Entity tracker", settings.trackerCurrentTick.prerequisite());
        settings.entityTracker.edit("true");
        assertEquals("", settings.trackerCurrentTick.prerequisite());
        settings.overlays.edit("false");
        assertEquals("All overlays", settings.trackerCurrentTick.prerequisite());
        assertEquals("History", settings.trackerCurrentTick.section());
    }

    @Test
    void intersectionControlsAndCurrentTickPersist() throws Exception {
        Path path = directory.resolve("pocket.json");
        Files.writeString(
                path,
                """
                {"tracker.intersections":true,"tracker.intersectionColor":"#12345680",
                 "tracker.intersectionColor.faces":true,"tracker.intersectionColor.faceOpacity":72,
                 "tracker.intersectionLineThickness":4,"tracker.intersectionThroughWalls":false}
                """);
        var settings = new PocketSettings(new ConfigStore(path, message -> fail(message)));
        settings.store.load();
        assertTrue(settings.trackerBlockIntersections.get());
        assertEquals(0x80123456, settings.trackerIntersectionColor.get());
        assertEquals(72, settings.trackerIntersectionColor.faceOpacity().get());
        assertTrue(settings.trackerIntersectionColor.faceFill().get());
        assertEquals(4, settings.trackerIntersectionLineThickness.get());
        assertFalse(settings.trackerIntersectionThroughWalls.get());
        assertEquals("Intersected block cells", settings.trackerBlockIntersections.label());
        assertEquals("Block intersections", settings.trackerBlockIntersections.section());
        settings.store.settings().stream()
                .filter(setting -> setting.category().equals("Entity tracker"))
                .forEach(
                        setting ->
                                assertFalse(
                                        (setting.label()
                                                        + " "
                                                        + setting.section()
                                                        + " "
                                                        + setting.description())
                                                .toLowerCase(Locale.ROOT)
                                                .contains("debug")));
        settings.trackerCurrentTick.edit("true");
        settings.trackerHistoryTicks.edit("0");
        assertEquals(0, settings.trackerHistoryTicks.get());
        settings.trackerHistoryTicks.edit("-1");
        assertEquals(0, settings.trackerHistoryTicks.get());
        assertTrue(settings.store.save());
        settings.store.load();
        assertTrue(settings.trackerCurrentTick.get());
        assertEquals(0, settings.trackerHistoryTicks.get());
        assertTrue(settings.trackerBlockIntersections.get());
        assertFalse(settings.trackerIntersectionThroughWalls.get());
    }
}
