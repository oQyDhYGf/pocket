package io.github.oqydhygf.pocket.client.gametest;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.ProjectileTargetingGameTest;
import io.github.oqydhygf.pocket.client.data.EntityDataGameTest;
import io.github.oqydhygf.pocket.client.encyclopedia.BlockEncyclopediaGameTest;
import io.github.oqydhygf.pocket.client.encyclopedia.EntityPropertyAuditGameTest;
import io.github.oqydhygf.pocket.client.encyclopedia.LootDropsGameTest;
import io.github.oqydhygf.pocket.client.map.MapRegionReadGameTest;
import io.github.oqydhygf.pocket.client.map.WorldMapGameTest;
import io.github.oqydhygf.pocket.client.render.BlockHitboxGameTest;
import io.github.oqydhygf.pocket.client.render.BlockRangeGameTest;
import io.github.oqydhygf.pocket.client.render.EntityGeometrySyncGameTest;
import io.github.oqydhygf.pocket.client.render.EntityTrackerGameTest;
import io.github.oqydhygf.pocket.client.render.ExplosionGameTest;
import io.github.oqydhygf.pocket.client.render.ExposureGameTest;
import io.github.oqydhygf.pocket.client.render.MobRangeGameTest;
import io.github.oqydhygf.pocket.client.render.NetherGameTest;
import io.github.oqydhygf.pocket.client.render.RenderingOwnershipGameTest;
import io.github.oqydhygf.pocket.client.render.ServerSyncGameTest;
import io.github.oqydhygf.pocket.client.render.ShulkerBoxSyncGameTest;
import io.github.oqydhygf.pocket.client.render.TntMinecartExplosionGameTest;
import io.github.oqydhygf.pocket.client.scan.BlockScanGameTest;
import io.github.oqydhygf.pocket.client.scan.BlockScanSearchGameTest;
import io.github.oqydhygf.pocket.client.scan.ImmovableStateGameTest;
import io.github.oqydhygf.pocket.client.screen.CommandEditorGameTest;
import io.github.oqydhygf.pocket.client.screen.GiveSummonGameTest;
import io.github.oqydhygf.pocket.client.screen.SettingsGameTest;
import io.github.oqydhygf.pocket.client.waypoint.WaypointSyncGameTest;
import io.github.oqydhygf.pocket.config.Setting;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/** Select suites before creating worlds, so focused runs skip unrelated fixtures and checks. */
@SuppressWarnings("UnstableApiUsage")
public final class PocketGameTests implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        Map<String, FabricClientGameTest> suites = new LinkedHashMap<>();
        suites.put(
                "settings",
                settingsContext -> {
                    new SettingsGameTest().runTest(settingsContext);
                    new RenderingOwnershipGameTest().runTest(settingsContext);
                });
        suites.put(
                "encyclopedia",
                encyclopediaContext -> {
                    new BlockEncyclopediaGameTest().runTest(encyclopediaContext);
                    new EntityPropertyAuditGameTest().runTest(encyclopediaContext);
                    new LootDropsGameTest().runTest(encyclopediaContext);
                });
        suites.put("entities", new EntityDataGameTest());
        suites.put("tracker", new EntityTrackerGameTest());
        suites.put("hitboxes", new BlockHitboxGameTest());
        suites.put("targeting", new ProjectileTargetingGameTest());
        suites.put(
                "ranges",
                rangeContext -> {
                    new BlockRangeGameTest().runTest(rangeContext);
                    new MobRangeGameTest().runTest(rangeContext);
                });
        suites.put(
                "explosions",
                explosionContext -> {
                    new TntMinecartExplosionGameTest().runTest(explosionContext);
                    new ExplosionGameTest().runTest(explosionContext);
                });
        suites.put(
                "scan",
                scanContext -> {
                    new ImmovableStateGameTest().runTest(scanContext);
                    new BlockScanSearchGameTest().runTest(scanContext);
                    new BlockScanGameTest().runTest(scanContext);
                });
        suites.put("exposure", new ExposureGameTest());
        suites.put("nether", new NetherGameTest());
        suites.put(
                "sync",
                syncContext -> {
                    new ServerSyncGameTest().runTest(syncContext);
                    new EntityGeometrySyncGameTest().runTest(syncContext);
                    new ShulkerBoxSyncGameTest().runTest(syncContext);
                    new WaypointSyncGameTest().runTest(syncContext);
                });
        suites.put(
                "commands",
                commandContext -> {
                    new CommandEditorGameTest().runTest(commandContext);
                    new GiveSummonGameTest().runTest(commandContext);
                });
        suites.put(
                "map",
                mapContext -> {
                    new WorldMapGameTest().runTest(mapContext);
                    new MapRegionReadGameTest().runTest(mapContext);
                });

        Set<String> selected =
                new LinkedHashSet<>(
                        Arrays.asList(
                                System.getProperty("pocket.gametest.categories", "all")
                                        .split(",", -1)));
        if (selected.equals(Set.of("all"))) selected = new LinkedHashSet<>(suites.keySet());
        suites.put("site", new SiteScenes());
        if (selected.isEmpty() || !suites.keySet().containsAll(selected)) {
            throw new IllegalArgumentException(
                    "Unknown client game-test categories: "
                            + selected
                            + "; available: "
                            + suites.keySet());
        }

        var originalSettings =
                context.computeOnClient(
                        client ->
                                PocketClient.settings().store.settings().stream()
                                        .collect(
                                                Collectors.toMap(
                                                        Setting::key, Setting::displayValue)));
        boolean originalHideGui = context.computeOnClient(client -> client.gui.hud.isHidden());
        int[] originalWindow =
                context.computeOnClient(
                        client ->
                                new int[] {
                                    client.getWindow().getScreenWidth(),
                                    client.getWindow().getScreenHeight()
                                });
        for (var entry : suites.entrySet()) {
            if (!selected.contains(entry.getKey())) continue;
            context.runOnClient(
                    client -> {
                        PocketClient.settings().store.settings().forEach(Setting::reset);
                        GameTestSupport.check(
                                PocketClient.settings().store.save(),
                                "Could not initialize test settings");
                        if (client.gui.hud.isHidden()) client.gui.hud.toggle();
                    });
            context.getInput().resizeWindow(1280, 720);
            Pocket.LOGGER.info("Running client game-test category: {}", entry.getKey());
            try {
                entry.getValue().runTest(context);
                Pocket.LOGGER.info("Passed client game-test category: {}", entry.getKey());
            } catch (RuntimeException | AssertionError failure) {
                throw new AssertionError(
                        "Client game-test category failed: " + entry.getKey(), failure);
            } finally {
                context.runOnClient(
                        client -> {
                            ExplosionGameTest.suppressExplosionEffects = false;
                            PocketClient.settings()
                                    .store
                                    .settings()
                                    .forEach(
                                            setting ->
                                                    setting.edit(
                                                            originalSettings.get(setting.key())));
                            GameTestSupport.check(
                                    PocketClient.settings().store.save(),
                                    "Could not restore test settings");
                            if (client.gui.hud.isHidden() != originalHideGui)
                                client.gui.hud.toggle();
                        });
                context.getInput().resizeWindow(originalWindow[0], originalWindow[1]);
            }
        }
        Pocket.LOGGER.info("Passed {} client game-test categories: {}", selected.size(), selected);
    }
}
