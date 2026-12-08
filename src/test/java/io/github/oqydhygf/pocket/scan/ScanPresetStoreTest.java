package io.github.oqydhygf.pocket.scan;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScanPresetStoreTest {
    @TempDir Path directory;

    @Test
    void reservedNamesCannotCreateOrRenamePresetsAndTrackRegistryChanges() throws Exception {
        Path file = directory.resolve("presets.json");
        Set<String> reserved = new HashSet<>(Set.of("stone", "logs", "immovable"));
        var store = new ScanPresetStore(file, message -> fail(message), reserved::contains);
        store.load();
        assertTrue(store.save("valuables", "minecraft:diamond_ore"));
        String original = Files.readString(file);
        for (String name : new String[] {"stone", "logs", "immovable", "list"}) {
            assertFalse(store.canUseName(name));
            assertThrows(IllegalArgumentException.class, () -> store.save(name, "minecraft:stone"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.rename("valuables", name, "minecraft:stone"));
        }
        assertEquals(Map.of("valuables", "minecraft:diamond_ore"), store.presets());
        assertEquals(original, Files.readString(file));
        reserved.add("valuables");
        assertFalse(store.canUseName("valuables"));
        assertThrows(
                IllegalArgumentException.class, () -> store.save("valuables", "minecraft:stone"));
        assertTrue(store.rename("valuables", "treasure", "minecraft:diamond_ore"));
    }

    @Test
    void removedClearCommandNameCanBeUsedAsAPreset() {
        var store = load(directory.resolve("presets.json"));
        assertTrue(store.canUseName("clear"));
        assertTrue(store.save("clear", "minecraft:diamond_ore"));
        assertEquals(store.presets(), load(directory.resolve("presets.json")).presets());
    }

    @Test
    void oldConflictingNamesRemainAvailableForRenamingWithoutBeingWritable() throws Exception {
        Path file = directory.resolve("presets.json");
        Files.writeString(file, "{\"stone\":\"minecraft:diamond_ore\"}");
        var store =
                new ScanPresetStore(file, message -> fail(message), name -> name.equals("stone"));
        store.load();
        assertEquals(Map.of("stone", "minecraft:diamond_ore"), store.presets());
        assertFalse(store.canUseName("stone"));
        assertThrows(
                IllegalArgumentException.class, () -> store.save("stone", "minecraft:emerald_ore"));
        assertTrue(store.rename("stone", "treasure", "minecraft:diamond_ore"));
        assertEquals(Map.of("treasure", "minecraft:diamond_ore"), load(file).presets());
    }

    private ScanPresetStore load(Path file) {
        var store = new ScanPresetStore(file, message -> fail(message));
        store.load();
        return store;
    }

    @Test
    void createsUpdatesAndDeletesPresetsAcrossRestartsWithoutExpandingTags() {
        Path file = directory.resolve("nested/presets.json");
        var store = load(file);
        assertTrue(store.presets().isEmpty());
        assertTrue(store.save("ores", "#minecraft:diamond_ores,minecraft:ancient_debris"));
        assertTrue(store.save("wood", "#minecraft:logs"));
        var restored = load(file);
        assertEquals(store.presets(), restored.presets());
        assertTrue(restored.save("ores", "#minecraft:emerald_ores"));
        assertTrue(restored.delete("wood"));
        assertFalse(restored.delete("missing"));
        assertEquals(Map.of("ores", "#minecraft:emerald_ores"), load(file).presets());
        assertThrows(UnsupportedOperationException.class, () -> restored.presets().clear());
    }

    @Test
    void preservesSelectorsUnavailableInTheCurrentWorld() {
        Path file = directory.resolve("presets.json");
        var store = load(file);
        assertTrue(store.save("server", "#custom:rare_blocks,custom:ore"));
        assertEquals(store.presets(), load(file).presets());
    }

    @Test
    void renamingUpdatesNameAndSearchTogetherWithoutOverwritingAnotherPreset() {
        Path file = directory.resolve("presets.json");
        var store = load(file);
        assertTrue(store.save("ores", "#minecraft:diamond_ores"));
        assertTrue(store.save("wood", "#minecraft:logs"));
        assertThrows(
                IllegalArgumentException.class,
                () -> store.rename("ores", "wood", "minecraft:stone"));
        assertThrows(
                IllegalArgumentException.class,
                () -> store.rename("missing", "new", "minecraft:stone"));
        assertEquals("#minecraft:logs", store.presets().get("wood"));
        assertTrue(store.rename("ores", "valuables", "#minecraft:emerald_ores"));
        assertFalse(store.presets().containsKey("ores"));
        assertEquals(
                Map.of("valuables", "#minecraft:emerald_ores", "wood", "#minecraft:logs"),
                load(file).presets());
    }

    @Test
    void failedWritesKeepThePreviousFileAndMemoryAndCanBeRetried() throws Exception {
        Path folder = Files.createDirectory(directory.resolve("presets"));
        Path file = folder.resolve("searches.json");
        var warnings = new ArrayList<String>();
        var store = new ScanPresetStore(file, warnings::add);
        store.load();
        assertTrue(store.save("ores", "#minecraft:diamond_ores"));
        String original = Files.readString(file);
        Path savedFolder = directory.resolve("saved");
        Files.move(folder, savedFolder);
        Files.writeString(folder, "blocked");
        assertFalse(store.save("ores", "#minecraft:emerald_ores"));
        assertFalse(store.delete("ores"));
        assertFalse(store.rename("ores", "renamed", "#minecraft:emerald_ores"));
        assertEquals(Map.of("ores", "#minecraft:diamond_ores"), store.presets());
        assertEquals(original, Files.readString(savedFolder.resolve("searches.json")));
        assertEquals(3, warnings.size());
        Files.delete(folder);
        Files.move(savedFolder, folder);
        assertTrue(store.save("ores", "#minecraft:emerald_ores"));
        assertEquals(Map.of("ores", "#minecraft:emerald_ores"), load(file).presets());
    }

    @Test
    void malformedEntriesDoNotHideValidPresetsAndAreBackedUpBeforeReplacement() throws Exception {
        Path file = directory.resolve("presets.json");
        String original =
                """
                {"good":"#minecraft:diamond_ores","bad name":"stone","empty":"","number":4}
                """;
        Files.writeString(file, original);
        var warnings = new ArrayList<String>();
        var store = new ScanPresetStore(file, warnings::add);
        store.load();
        assertEquals(Map.of("good", "#minecraft:diamond_ores"), store.presets());
        assertEquals(3, warnings.size());
        assertTrue(store.save("new", "minecraft:stone"));
        try (var files = Files.list(directory)) {
            Path backup =
                    files.filter(path -> path.getFileName().toString().contains(".broken-"))
                            .findFirst()
                            .orElseThrow();
            assertEquals(original, Files.readString(backup));
        }
        assertEquals(store.presets(), load(file).presets());
    }

    @Test
    void malformedFileIsPreservedBeforeSavingNewPresets() throws Exception {
        Path file = directory.resolve("presets.json");
        Files.writeString(file, "not json");
        var store = new ScanPresetStore(file, ignored -> {});
        store.load();
        assertTrue(store.presets().isEmpty());
        assertEquals("not json", Files.readString(file));
        assertTrue(store.save("ores", "#minecraft:diamond_ores"));
        try (var files = Files.list(directory)) {
            Path backup =
                    files.filter(path -> path.getFileName().toString().contains(".broken-"))
                            .findFirst()
                            .orElseThrow();
            assertEquals("not json", Files.readString(backup));
        }
    }

    @Test
    void invalidNamesAndExpressionsCannotChangeExistingPresets() {
        var store = load(directory.resolve("presets.json"));
        for (String name : new String[] {"", "has space", "UPPER", "a".repeat(65), "x/y", "list"})
            assertThrows(IllegalArgumentException.class, () -> store.save(name, "minecraft:stone"));
        for (String query : new String[] {"", " ", "stone\nother", "x".repeat(8193)})
            assertThrows(IllegalArgumentException.class, () -> store.save("ores", query));
        assertTrue(store.presets().isEmpty());
    }
}
