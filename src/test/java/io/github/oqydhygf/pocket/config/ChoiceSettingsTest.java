package io.github.oqydhygf.pocket.config;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Code compares choice settings with shared constants, which must stay the saved values. */
class ChoiceSettingsTest {
    @TempDir Path directory;

    @Test
    void constantsAreTheRegisteredChoices() {
        var settings =
                new PocketSettings(new ConfigStore(directory.resolve("pocket.json"), m -> {}));
        assertEquals(
                List.of(PocketSettings.RADIUS_ENTITY_EFFECT, PocketSettings.RADIUS_EXPLOSION_POWER),
                settings.explosionRadius.choices());
        assertEquals(
                List.of(PocketSettings.HITBOXES_TARGETED, PocketSettings.HITBOXES_NEARBY),
                settings.blockHitboxMode.choices());
        assertEquals(
                List.of(PocketSettings.CONTEXT_INSPECTION, PocketSettings.CONTEXT_PLAYER),
                settings.blockHitboxContext.choices());
        assertEquals(
                List.of(
                        PocketSettings.MAP_DETAILED_TEXTURES,
                        PocketSettings.MAP_TEXTURE_COLORS,
                        PocketSettings.MAP_CLASSIC_COLORS),
                settings.map2dStyle.choices());
    }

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
