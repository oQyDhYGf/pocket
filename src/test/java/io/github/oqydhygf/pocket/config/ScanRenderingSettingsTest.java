package io.github.oqydhygf.pocket.config;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScanRenderingSettingsTest {
    @TempDir Path directory;

    @Test
    void separateAreaPreferencesAndTheCoordinateLimitPersistInTheirOwnCategory() {
        Path path = directory.resolve("pocket.json");
        var settings = new PocketSettings(new ConfigStore(path, message -> fail(message)));
        assertTrue(PocketSettings.CATEGORY_ORDER.contains("Scan rendering"));
        assertEquals("Scan rendering", settings.scans.category());
        assertEquals("Scan rendering", settings.scanColor.faceOpacity().category());
        assertEquals(3, settings.scanPendingChunkLimit.get());
        assertEquals(0xAA55FFFF, settings.scanAreaColor.get());
        settings.scanAreaColor.edit("#11223380");
        settings.scanAreaThroughWalls.edit("false");
        settings.scanAreaLineThickness.edit("4");
        settings.scanThroughWalls.edit("true");
        settings.scans.edit("false");
        settings.scanPendingChunkLimit.edit("5");
        assertTrue(settings.scanAreaOutlines.get());
        assertTrue(settings.scanThroughWalls.get());
        assertTrue(settings.store.save());
        var restored = new PocketSettings(new ConfigStore(path, message -> fail(message)));
        restored.store.load();
        assertEquals(0x80112233, restored.scanAreaColor.get());
        assertFalse(restored.scanAreaThroughWalls.get());
        assertTrue(restored.scanThroughWalls.get());
        assertEquals(4, restored.scanAreaLineThickness.get());
        assertEquals(5, restored.scanPendingChunkLimit.get());
        restored.scanPendingChunkLimit.edit("0");
        assertEquals(0, restored.scanPendingChunkLimit.get());
        restored.scanPendingChunkLimit.edit("11");
        assertEquals(0, restored.scanPendingChunkLimit.get());
    }
}
