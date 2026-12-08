package io.github.oqydhygf.pocket.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigStoreTest {
    @TempDir Path directory;

    @Test
    void subsectionSwitchesRemainStandaloneControls() {
        var master =
                Setting.toggle("master", "Ranges", "Render Breeze ranges", "", true)
                        .inSection("Entities", 20)
                        .inSubsection("Breeze", 10)
                        .asSubsectionToggle();
        assertTrue(master.isSubsectionToggle());
        var color = Setting.color("color", "Ranges", "Color", "", 0xFFFFFFFF);
        assertFalse(color.isSubsectionToggle());
        assertThrows(IllegalArgumentException.class, () -> master.withOption(color));
        assertThrows(
                IllegalArgumentException.class,
                () -> color.inSubsection("Breeze", 10).asSubsectionToggle());
        assertThrows(
                IllegalArgumentException.class,
                () -> Setting.toggle("flat", "Ranges", "Flat", "", true).asSubsectionToggle());
    }

    @Test
    void adjacentControlsInheritTheirParentsMobSubsection() {
        var toggle =
                Setting.toggle("breeze", "Ranges", "Attack", "", false)
                        .inSection("Entities", 20)
                        .inSubsection("Breeze", 10);
        var color = Setting.color("breeze.color", "Ranges", "Color", "", 0x8044AAFF);
        toggle.withOption(color);
        assertEquals("Entities", color.section());
        assertEquals(20, color.sectionOrder());
        assertEquals("Breeze", color.subsection());
        assertEquals(10, color.subsectionOrder());
        assertEquals("", Setting.toggle("flat", "Ranges", "Flat", "", false).subsection());
    }

    @Test
    void failedBackupPreservesTheOriginalAndCanBeRetriedAfterRecovery() throws Exception {
        var parent = Files.createDirectory(directory.resolve("protected"));
        var original = parent.resolve("config.json");
        Files.writeString(original, "broken JSON");
        var permissions = Files.getPosixFilePermissions(parent);
        var warnings = new ArrayList<String>();
        var store = new ConfigStore(original, warnings::add);
        store.register(Setting.toggle("enabled", "Test", "Enabled", "", false));
        try {
            Files.setPosixFilePermissions(
                    parent,
                    Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE));
            org.junit.jupiter.api.Assumptions.assumeFalse(
                    Files.isWritable(parent),
                    "Requires directory permissions enforced for the test user");
            store.load();
            assertFalse(store.save());
            assertEquals("broken JSON", Files.readString(original));
        } finally {
            Files.setPosixFilePermissions(parent, permissions);
        }
        assertTrue(store.save());
        try (var files = Files.list(parent)) {
            var backup =
                    files.filter(path -> path.getFileName().toString().contains(".broken-"))
                            .findFirst()
                            .orElseThrow();
            assertEquals("broken JSON", Files.readString(backup));
        }
    }

    @Test
    void registeredDefaultsMustRoundTripThroughValidation() {
        String tooLong = "x".repeat(Setting.MAX_TEXT_LENGTH + 1);
        assertThrows(
                IllegalArgumentException.class,
                () -> Setting.text("bad", "Test", "Text", "Description", tooLong));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        Setting.choice(
                                "bad", "Test", "Choice", "Description", tooLong, List.of(tooLong)));
        var boundary =
                Setting.text(
                        "ok", "Test", "Text", "Description", "x".repeat(Setting.MAX_TEXT_LENGTH));
        assertTrue(boundary.edit(boundary.displayValue()));
    }

    @Test
    void failedSaveCanRecoverAndUnchangedSavesDoNotReplaceTheFile() throws Exception {
        Path parent = directory.resolve("blocked");
        Files.writeString(parent, "not a directory");
        ConfigStore store = new ConfigStore(parent.resolve("pocket.json"), message -> {});
        store.register(Setting.toggle("enabled", "Test", "Enabled", "Description", false));
        assertFalse(store.save());
        Files.delete(parent);
        assertTrue(store.save());
        var timestamp = Files.getLastModifiedTime(parent.resolve("pocket.json"));
        assertTrue(store.save());
        assertEquals(timestamp, Files.getLastModifiedTime(parent.resolve("pocket.json")));
    }

    @Test
    void savesZeroRangeAndNewRegisteredSettingsAndDropsUnknownKeys() throws Exception {
        Path file = directory.resolve("pocket.json");
        Files.writeString(file, "{\"future.setting\":{\"keep\":true}}");
        ConfigStore store = new ConfigStore(file, message -> fail(message));
        PocketSettings settings = new PocketSettings(store);
        Setting<Boolean> extension =
                settings.toggle("custom.setting", "Extra", "Extra", "Extra feature", true);
        store.load();
        assertTrue(settings.projectileLimitEnabled.edit("true"));
        assertTrue(settings.projectileRange.edit("0"));
        assertTrue(extension.edit("false"));
        assertTrue(store.save());
        ConfigStore restoredStore = new ConfigStore(file, message -> fail(message));
        PocketSettings restored = new PocketSettings(restoredStore);
        Setting<Boolean> restoredExtension =
                restored.toggle("custom.setting", "Extra", "Extra", "Extra feature", true);
        restoredStore.load();
        assertTrue(restored.projectileLimitEnabled.get());
        assertEquals(0, restored.projectileRange.get());
        assertFalse(restoredExtension.get());
        assertFalse(
                JsonParser.parseString(Files.readString(file))
                        .getAsJsonObject()
                        .has("future.setting"));
    }

    @Test
    void invalidFieldsDoNotDiscardValidFieldsAndOutOfRangeNumbersAreClamped() throws Exception {
        Path file = directory.resolve("pocket.json");
        Files.writeString(
                file,
                """
                {"projectiles.range":-9,"explosions.enabled":true,"explosions.holdSeconds":"bad",
                 "entities.limit":1.5,"explosions.radius":"Not an option","render.sphereSegments":1000}
                """);
        List<String> warnings = new ArrayList<>();
        PocketSettings settings = new PocketSettings(new ConfigStore(file, warnings::add));
        settings.store.load();
        assertEquals(0, settings.projectileRange.get());
        assertTrue(settings.explosions.get());
        assertEquals(2, settings.explosionHold.get());
        assertEquals(64, settings.entityLimit.get());
        assertEquals("Entity effect", settings.explosionRadius.get());
        assertEquals(64, settings.sphereSegments.get());
        assertEquals(3, warnings.size());
    }

    @Test
    void malformedConfigIsBackedUpBeforeReplacement() throws Exception {
        Path file = directory.resolve("pocket.json");
        String malformed = "{ broken json";
        Files.writeString(file, malformed);
        PocketSettings settings = new PocketSettings(new ConfigStore(file, message -> {}));
        settings.store.load();
        try (var files = Files.list(directory)) {
            Path backup =
                    files.filter(
                                    path ->
                                            path.getFileName()
                                                    .toString()
                                                    .startsWith("pocket.json.broken-"))
                            .findFirst()
                            .orElseThrow();
            assertEquals(malformed, Files.readString(backup));
        }
        assertTrue(settings.store.save());
        assertTrue(JsonParser.parseString(Files.readString(file)).isJsonObject());
    }

    @Test
    void menuEditsRejectInvalidNumbersAndKeepLastValidValue() {
        PocketSettings settings =
                new PocketSettings(
                        new ConfigStore(
                                directory.resolve("pocket.json"), message -> fail(message)));
        assertTrue(settings.projectileRange.edit("0"));
        for (String invalid : List.of("", "-1", "65", "NaN", "Infinity", "text")) {
            assertFalse(settings.projectileRange.edit(invalid), invalid);
            assertEquals(0, settings.projectileRange.get());
        }
        assertFalse(settings.sphereSegments.edit("12.5"));
        assertTrue(settings.explosionFade.edit("0"));
        assertFalse(settings.explosionRadius.edit("Unknown"));
    }

    @Test
    void colorsValidateRgbaAndPersistAlongsideRangeThicknessAndUuidPreference() throws Exception {
        Path file = directory.resolve("pocket.json");
        PocketSettings settings =
                new PocketSettings(new ConfigStore(file, message -> fail(message)));
        assertTrue(settings.explosionColor.edit("#12aB34"));
        assertEquals(0xFF12AB34, settings.explosionColor.get());
        assertEquals("#12AB34", settings.explosionColor.displayValue());
        for (String invalid :
                List.of("", "#123", "#1234567", "#123456789", "#GG1234", "-1", "true")) {
            assertFalse(settings.explosionColor.edit(invalid), invalid);
            assertEquals(0xFF12AB34, settings.explosionColor.get());
        }
        assertTrue(settings.explosionColor.edit("#12AB3480"));
        assertEquals(0x8012AB34, settings.explosionColor.get());
        assertEquals("#12AB3480", settings.explosionColor.displayValue());
        assertTrue(settings.rangeLineThickness.edit("3"));
        // Widths are drawn in whole pixels, so decimals are rejected rather than rounded.
        for (String invalid :
                List.of("0", "0.5", "2.75", "3.0001", "10.01", "11", "NaN", "Infinity", "")) {
            assertFalse(settings.rangeLineThickness.edit(invalid), invalid);
            assertEquals(3, settings.rangeLineThickness.get());
        }
        settings.shortUuid.edit("true");
        assertTrue(settings.store.save());
        PocketSettings restored =
                new PocketSettings(new ConfigStore(file, message -> fail(message)));
        restored.store.load();
        assertEquals(0x8012AB34, restored.explosionColor.get());
        assertEquals(3, restored.rangeLineThickness.get());
        assertTrue(restored.shortUuid.get());
        restored.explosionColor.reset();
        assertEquals(0xFFFFAA52, restored.explosionColor.get());
        restored.rangeLineThickness.reset();
        assertEquals(2, restored.rangeLineThickness.get());
    }

    @Test
    void colorAlphaRoundTripsIncludingTransparentDefaultsAndChannelBoundaries() {
        var color = Setting.color("color", "Test", "Color", "", 0x40123456);
        assertEquals(0x40123456, color.get());
        for (int alpha : new int[] {0, 1, 128, 254, 255}) {
            int expected = alpha << 24 | 0x12AB34;
            assertTrue(color.edit(Setting.colorHex(expected)));
            assertEquals(expected, color.get());
            assertTrue(color.edit(color.write().getAsString()));
            assertEquals(expected, color.get());
        }
        assertTrue(color.edit("fF123400"));
        assertEquals(0x00FF1234, color.get());
        assertEquals("#FF123400", color.displayValue());
        assertTrue(color.edit("#FF1234"));
        assertEquals(0xFFFF1234, color.get());
        color.reset();
        assertEquals(0x40123456, color.get());
    }

    @Test
    void duplicateSettingsCannotSilentlyReplaceAnotherFeature() {
        ConfigStore store =
                new ConfigStore(directory.resolve("pocket.json"), message -> fail(message));
        store.register(Setting.toggle("same", "Test", "One", "First", true));
        assertThrows(
                IllegalArgumentException.class,
                () -> store.register(Setting.toggle("same", "Test", "Two", "Second", false)));
    }
}
