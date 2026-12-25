package io.github.oqydhygf.pocket.config;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Code compares choice settings with shared constants, which must stay the saved values. */
class ChoiceSettingsTest {
    @TempDir Path directory;

    @Test
    void savedConfigsKeepTheirChoices() throws Exception {
        Path path = directory.resolve("pocket.json");
        Files.writeString(
                path,
                """
                {"explosions.radius": "Explosion power", "blocks.hitboxes.mode": "Nearby blocks",
                 "blocks.hitboxes.context": "Player", "map.style2d": "Classic colors"}
                """);
        var settings = new PocketSettings(new ConfigStore(path, message -> fail(message)));
        settings.store.load();
        assertEquals(PocketSettings.RADIUS_EXPLOSION_POWER, settings.explosionRadius.get());
        assertEquals(PocketSettings.HITBOXES_NEARBY, settings.blockHitboxMode.get());
        assertEquals(PocketSettings.CONTEXT_PLAYER, settings.blockHitboxContext.get());
        assertEquals(PocketSettings.MAP_CLASSIC_COLORS, settings.map2dStyle.get());
    }
}
