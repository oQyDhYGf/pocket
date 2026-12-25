package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class MapServerConfigTest {
    @TempDir Path tempDir;

    @Test
    void configRoundTripsAndClampsBounds() {
        Path file = tempDir.resolve("pocket-server.json");
        MapServerConfig cfg = MapServerConfig.load(file, msg -> fail(msg));
        // Every feature defaults to operators only; the singleplayer host counts as one.
        assertTrue(cfg.allowMapFill);
        assertTrue(cfg.allowMapSync);
        assertTrue(cfg.allow3DView);
        assertTrue(cfg.mapFillOperatorsOnly);
        assertTrue(cfg.mapSyncOperatorsOnly);
        assertTrue(cfg.view3DOperatorsOnly);
        assertEquals(256, cfg.max3DAreaChunks);

        cfg.allow3DView = false;
        cfg.mapFillOperatorsOnly = false;
        cfg.allowMapSync = false;
        cfg.mapSyncOperatorsOnly = false;
        cfg.max3DAreaChunks = 999_999; // clamped to 1024
        cfg.mapFillChunksPerSecond = 0; // clamped to 1
        cfg.save(file, msg -> fail(msg));

        MapServerConfig reloaded = MapServerConfig.load(file, msg -> fail(msg));
        assertFalse(reloaded.allow3DView);
        assertFalse(reloaded.mapFillOperatorsOnly);
        assertFalse(reloaded.allowMapSync);
        assertFalse(reloaded.mapSyncOperatorsOnly);
        assertEquals(1024, reloaded.max3DAreaChunks);
        assertEquals(1, reloaded.mapFillChunksPerSecond);
    }

    @Test
    void brokenFileFailsClosedAtStartupAndIsLeftAlone() throws Exception {
        Path file = tempDir.resolve("pocket-server.json");
        // Half-written: the permissive defaults must not fill in the unread fields.
        String broken = "{\n  \"allowMapFill\": false,\n  \"allow3D";
        Files.writeString(file, broken);
        List<String> warnings = new ArrayList<>();

        assertNull(MapServerConfig.load(file, warnings::add));
        assertEquals(1, warnings.size());

        MapServerConfig cfg = new MapServerConfig.Watcher(file, warnings::add).loadInitial();
        assertFalse(cfg.allowMapFill);
        assertFalse(cfg.allowMapSync);
        assertFalse(cfg.allow3DView);
        assertFalse(cfg.entitySync(true));
        assertFalse(cfg.explosionSync(true));
        assertFalse(cfg.lootSync(true));
        assertFalse(cfg.waypointSync(true));
        assertEquals(2, warnings.size());
        assertTrue(warnings.get(1).contains("disabled"), warnings.get(1));
        assertEquals(broken, Files.readString(file));
    }

    @Test
    void entityExplosionAndLootSyncGoToEveryoneUntilLimited() {
        MapServerConfig cfg = new MapServerConfig();
        assertTrue(cfg.entitySync(false));
        assertTrue(cfg.explosionSync(false));
        assertTrue(cfg.lootSync(false));

        cfg.lootSyncOperatorsOnly = true;
        assertFalse(cfg.lootSync(false));
        assertTrue(cfg.lootSync(true));

        cfg.allowExplosionSync = false;
        assertFalse(cfg.explosionSync(true));
        assertTrue(cfg.entitySync(false));

        assertTrue(cfg.waypointSync(false));
        assertEquals(256, cfg.maxSharedWaypoints);
        cfg.waypointSyncOperatorsOnly = true;
        assertFalse(cfg.waypointSync(false));
        assertTrue(cfg.waypointSync(true));
        cfg.allowWaypointSync = false;
        assertFalse(cfg.waypointSync(true));
        cfg.maxSharedWaypoints = 9999;
        cfg.clamp();
        assertEquals(MapServerConfig.MAX_SHARED_WAYPOINTS, cfg.maxSharedWaypoints);
        cfg.maxSharedWaypoints = 0;
        cfg.clamp();
        assertEquals(1, cfg.maxSharedWaypoints);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "[]",
                "{\"allow3DView\": \"false\"}",
                "{\"allow3DView\": null}",
                "{\"allow3DView\": 0}",
                "{\"allow3DView\": flase}",
                "{\"max3DAreaChunks\": \"two\"}",
                "{\"max3DAreaChunks\": 1.5}",
                "{\"max3DAreaChunks\": true}",
                "{\"max3DAreaChunks\": NaN}",
                "{\"allow3DView\": false} trailing"
            })
    void wrongValueTypesAreRejected(String json) throws Exception {
        Path file = tempDir.resolve("pocket-server.json");
        Files.writeString(file, json);
        List<String> warnings = new ArrayList<>();
        assertNull(MapServerConfig.load(file, warnings::add));
        assertEquals(1, warnings.size());
    }

    @Test
    void outOfRangeValuesAreClamped() throws Exception {
        Path file = tempDir.resolve("pocket-server.json");
        Files.writeString(
                file,
                """
                {
                  "max3DAreaChunks": 99999999999,
                  "mapFillChunksPerSecond": -5,
                  "view3DChunksPerSecond": 2.0
                }
                """);
        MapServerConfig cfg = MapServerConfig.load(file, msg -> fail(msg));
        assertNotNull(cfg);
        assertEquals(1024, cfg.max3DAreaChunks);
        assertEquals(1, cfg.mapFillChunksPerSecond);
        assertEquals(2, cfg.view3DChunksPerSecond);
        // Keys left out keep their defaults.
        assertTrue(cfg.allow3DView);
    }

    @Test
    void unknownKeysWarnButStillLoad() throws Exception {
        Path file = tempDir.resolve("pocket-server.json");
        Files.writeString(file, "{\"alow3DView\": false, \"allowMapFill\": false}");
        List<String> warnings = new ArrayList<>();
        MapServerConfig cfg = MapServerConfig.load(file, warnings::add);
        assertNotNull(cfg);
        assertFalse(cfg.allowMapFill);
        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst().contains("alow3DView"), warnings.getFirst());
    }

    @Test
    void reloadKeepsCurrentSettingsUntilTheFileIsFixed() throws Exception {
        Path file = tempDir.resolve("pocket-server.json");
        Files.writeString(file, "{\"allow3DView\": false}");
        FileTime mtime = FileTime.fromMillis(1_000_000L);
        Files.setLastModifiedTime(file, mtime);
        List<String> warnings = new ArrayList<>();
        MapServerConfig.Watcher watcher = new MapServerConfig.Watcher(file, warnings::add);
        assertFalse(watcher.loadInitial().allow3DView);
        assertNull(watcher.poll(), "unchanged file");

        FileTime brokenMtime = FileTime.fromMillis(2_000_000L);
        Files.writeString(file, "{\"allow3DView\": true,");
        Files.setLastModifiedTime(file, brokenMtime);
        assertNull(watcher.poll());
        assertNull(watcher.poll());
        assertEquals(1, warnings.size(), "the same failure is reported once: " + warnings);
        assertTrue(warnings.getFirst().contains("keeping"), warnings.getFirst());

        // Fixed within the same mtime tick: still picked up, since broken files are retried.
        Files.writeString(file, "{\"allow3DView\": true, \"max3DAreaChunks\": 0}");
        Files.setLastModifiedTime(file, brokenMtime);
        MapServerConfig fixed = watcher.poll();
        assertNotNull(fixed);
        assertTrue(fixed.allow3DView);
        assertEquals(1, fixed.max3DAreaChunks);
        assertNull(watcher.poll(), "applied file is not re-read");
        assertEquals(1, warnings.size());
    }

    @Test
    void everySettingIsListedOnceAndSaved() throws Exception {
        Path file = tempDir.resolve("pocket-server.json");
        new MapServerConfig().save(file, msg -> fail(msg));
        Set<String> saved =
                com.google.gson.JsonParser.parseString(Files.readString(file))
                        .getAsJsonObject()
                        .keySet();
        List<String> keys = MapServerConfig.OPTIONS.stream().map(o -> o.key()).toList();
        assertEquals(Set.copyOf(keys).size(), keys.size(), "no key is listed twice");
        assertEquals(saved, Set.copyOf(keys), "the file holds exactly the listed settings");
        for (String key : keys) assertNotNull(MapServerConfig.option(key), key);
        assertNull(MapServerConfig.option("alow3DView"));
    }

    @Test
    void settingsChangedInGameAreSavedAndNotReadBack() throws Exception {
        Path file = tempDir.resolve("pocket-server.json");
        MapServerConfig.Watcher watcher = new MapServerConfig.Watcher(file, msg -> fail(msg));
        MapServerConfig cfg = watcher.loadInitial();
        MapServerConfig.Edited edited =
                watcher.edit(
                        next -> {
                            ((MapServerConfig.Amount) MapServerConfig.option("max3DAreaChunks"))
                                    .set()
                                    .accept(next, 64);
                            ((MapServerConfig.Toggle) MapServerConfig.option("allow3DView"))
                                    .set()
                                    .accept(next, false);
                        });
        assertNull(edited.problem());
        assertEquals(64, edited.config().max3DAreaChunks);
        assertTrue(cfg.allow3DView, "the settings in use are not changed in place");
        assertNull(watcher.poll(), "its own save is no edit to apply again");
        MapServerConfig reloaded = MapServerConfig.load(file, msg -> fail(msg));
        assertEquals(64, reloaded.max3DAreaChunks);
        assertFalse(reloaded.allow3DView);
    }

    @Test
    void settingsChangedInGameKeepEditsMadeByHandSinceTheLastRead() throws Exception {
        Path file = tempDir.resolve("pocket-server.json");
        MapServerConfig.Watcher watcher = new MapServerConfig.Watcher(file, msg -> fail(msg));
        watcher.loadInitial();
        handEdit(file, cfg -> cfg.allowMapSync = false);
        MapServerConfig.Edited edited = watcher.edit(next -> next.max3DAreaChunks = 64);
        assertNull(edited.problem());
        assertFalse(edited.config().allowMapSync, "the edit by hand applies too");
        assertEquals(64, edited.config().max3DAreaChunks);
        MapServerConfig saved = MapServerConfig.load(file, msg -> fail(msg));
        assertFalse(saved.allowMapSync, "the edit by hand is kept in the file");
        assertEquals(64, saved.max3DAreaChunks);
        assertNull(watcher.poll());
    }

    @Test
    void settingsChangedInGameKeepEditsTheFileTimeDoesNotShow() throws Exception {
        Path file = tempDir.resolve("pocket-server.json");
        MapServerConfig.Watcher watcher = new MapServerConfig.Watcher(file, msg -> fail(msg));
        watcher.loadInitial();
        FileTime time = Files.getLastModifiedTime(file);
        handEdit(file, cfg -> cfg.allowMapSync = false);
        Files.setLastModifiedTime(file, time);
        MapServerConfig.Edited edited = watcher.edit(next -> next.max3DAreaChunks = 64);
        assertFalse(edited.config().allowMapSync, "the edit by hand applies too");
        assertFalse(MapServerConfig.load(file, msg -> fail(msg)).allowMapSync);
    }

    @Test
    void aReloadReadBeforeAChangeInGameIsNotAppliedOverIt() throws Exception {
        Path file = tempDir.resolve("pocket-server.json");
        MapServerConfig.Watcher watcher = new MapServerConfig.Watcher(file, msg -> fail(msg));
        watcher.loadInitial();
        handEdit(file, cfg -> cfg.allowMapSync = false);
        // Read off the server thread, and not applied yet when the change is made in game.
        MapServerConfig polled = watcher.poll();
        assertNotNull(polled);
        assertTrue(watcher.isLatest(polled));
        MapServerConfig.Edited edited = watcher.edit(next -> next.max3DAreaChunks = 64);
        assertFalse(edited.config().allowMapSync, "made over the edit by hand");
        assertEquals(64, edited.config().max3DAreaChunks);
        assertFalse(watcher.isLatest(polled), "the older reload would undo the change");
        assertTrue(watcher.isLatest(edited.config()));
    }

    /** Edits a config file as an admin would, a little later than it was last written. */
    private static void handEdit(Path file, Consumer<MapServerConfig> edit) throws Exception {
        FileTime before = Files.getLastModifiedTime(file);
        MapServerConfig cfg = MapServerConfig.load(file, msg -> fail(msg));
        edit.accept(cfg);
        cfg.save(file, msg -> fail(msg));
        Files.setLastModifiedTime(file, FileTime.fromMillis(before.toMillis() + 5_000));
    }

    @Test
    void brokenFileIsNotOverwrittenInGame() throws Exception {
        Path file = tempDir.resolve("pocket-server.json");
        String broken = "{\"allowMapFill\": tru";
        Files.writeString(file, broken);
        List<String> warnings = new ArrayList<>();
        MapServerConfig.Watcher watcher = new MapServerConfig.Watcher(file, warnings::add);
        watcher.loadInitial();
        MapServerConfig.Edited edited = watcher.edit(cfg -> cfg.allowMapFill = true);
        assertNotNull(edited.problem(), "the edits in the broken file are kept");
        assertNull(edited.config());
        assertEquals(broken, Files.readString(file));
    }

    @Test
    void aFixedFileCanBeChangedInGameBeforeTheNextPoll() throws Exception {
        Path file = tempDir.resolve("pocket-server.json");
        Files.writeString(file, "{\"allowMapFill\": tru");
        List<String> warnings = new ArrayList<>();
        MapServerConfig.Watcher watcher = new MapServerConfig.Watcher(file, warnings::add);
        assertFalse(watcher.loadInitial().allowMapFill, "a broken file disables the map");
        // The admin fixes it, and changes a setting in game before the next poll reads the fix.
        MapServerConfig fixed = new MapServerConfig();
        fixed.allowMapSync = false;
        fixed.save(file, msg -> fail(msg));
        Files.setLastModifiedTime(
                file, FileTime.fromMillis(Files.getLastModifiedTime(file).toMillis() + 5_000));
        MapServerConfig.Edited edited = watcher.edit(next -> next.max3DAreaChunks = 64);
        assertNull(edited.problem());
        assertTrue(edited.config().allowMapFill);
        assertFalse(edited.config().allowMapSync, "the fix is kept");
        assertEquals(64, edited.config().max3DAreaChunks);
        assertEquals(64, MapServerConfig.load(file, msg -> fail(msg)).max3DAreaChunks);
        assertNull(watcher.poll(), "its own save is no edit to apply again");
        assertEquals(1, warnings.size(), "the broken file was reported once: " + warnings);
    }

    @Test
    void missingFileIsCreatedWithDefaults() {
        Path file = tempDir.resolve("config").resolve("pocket-server.json");
        MapServerConfig cfg = new MapServerConfig.Watcher(file, msg -> fail(msg)).loadInitial();
        assertTrue(cfg.allowMapFill);
        assertTrue(Files.exists(file));
    }
}
