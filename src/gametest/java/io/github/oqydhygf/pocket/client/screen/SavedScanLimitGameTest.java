package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.client.scan.BlockScanner.ScanId;
import io.github.oqydhygf.pocket.scan.ScanPersistence;
import io.github.oqydhygf.pocket.scan.ScanStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.Comparator;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.narration.ScreenNarrationCollector;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.level.block.Blocks;

/** Library capacity includes queued scans and becomes available immediately after deletion. */
@SuppressWarnings("UnstableApiUsage")
final class SavedScanLimitGameTest {
    static void verify(ClientGameTestContext context) {
        Path directory;
        try {
            directory = Files.createTempDirectory("pocket-scan-capacity");
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
        String world = context.computeOnClient(BlockScanner::worldKey);
        String dimension =
                context.computeOnClient(client -> client.level.dimension().identifier().toString());
        try (var store =
                new ScanStore(
                        directory,
                        message -> {
                            throw new AssertionError(message);
                        })) {
            var state = ScanStore.State.empty();
            for (int i = 0; i < ScanStore.MAX_SAVED_SCANS - 1; i++) {
                String id = "scan-" + i;
                var marks = new BitSet();
                marks.set(8 << 8); // Diamond ore at (0, 8, 0), section (0, 0, 0).
                state.scans()
                        .put(
                                id,
                                new ScanStore.ScanInfo(
                                        i % 2 == 0 ? dimension : "minecraft:the_nether",
                                        "minecraft:diamond_ore",
                                        i,
                                        0,
                                        8,
                                        0,
                                        0,
                                        8,
                                        0,
                                        false));
                state.marks().put(id, Map.of(0L, marks));
                state.types().put(id, Map.of(0L, Map.of("minecraft:diamond_ore", marks)));
                state.queried().put(id, Set.of("minecraft:diamond_ore"));
            }
            store.save(world, state);
            check(store.flush(), "The capacity fixture must be saved before loading");
            var scanner =
                    context.computeOnClient(
                            client -> new BlockScanner(store, PocketClient.settings()));
            try {
                context.waitFor(
                        client -> {
                            scanner.tick(client);
                            return scanner.available(client) && !scanner.busy();
                        },
                        300);
                context.runOnClient(
                        client -> {
                            var bounds = new BlockScanner.Bounds(0, 8, 0, 0, 8, 0);
                            var last = scanner.start(client, Set.of(Blocks.DIAMOND_ORE), bounds);
                            check(
                                    last.accepted(),
                                    "The final available library slot must accept a scan");
                            var rejected =
                                    scanner.start(client, Set.of(Blocks.EMERALD_ORE), bounds);
                            check(
                                    !rejected.accepted()
                                            && rejected.status()
                                                    == BlockScanner.StartStatus.LIBRARY_FULL
                                            && rejected.id() == null
                                            && rejected.chunks() == 0,
                                    "Queued scans must reserve library capacity before they finish");
                            check(
                                    scanner.savedScans(client).size() == ScanStore.MAX_SAVED_SCANS,
                                    "Rejecting an excess scan must leave the saved library unchanged");
                            scanner.setColor(
                                    client,
                                    new ScanId(world, "scan-1"),
                                    "minecraft:diamond_ore",
                                    0xFF123456);
                        });
                context.waitFor(
                        client -> {
                            scanner.tick(client);
                            return !scanner.busy()
                                    && scanner.saveStatus() == ScanPersistence.Status.SAVED;
                        },
                        300);
                var manager =
                        context.computeOnClient(
                                client ->
                                        new SavedScansScreen(
                                                null, scanner, PocketClient.settings()));
                context.setScreen(() -> manager);
                context.runOnClient(
                        client -> checkFull(button(client.gui.screen(), "Create scan")));
                // An existing form must enforce the same limit.
                context.setScreen(
                        () -> new CreateScanScreen(manager, scanner, PocketClient.scanPresets()));
                context.runOnClient(
                        client -> search(client.gui.screen()).setValue("minecraft:diamond_ore"));
                clickButton(context, "minecraft:diamond_ore");
                context.runOnClient(
                        client -> {
                            checkFull(button(client.gui.screen(), "Create scan"));
                            scanner.delete(client, new ScanId(world, "scan-0"));
                        });
                context.waitFor(client -> button(client.gui.screen(), "Create scan").active);
                context.clickScreenButton("Create scan");
                context.waitForScreen(SavedScansScreen.class);
                var replacement = context.computeOnClient(client -> manager.selectedScan());
                context.waitFor(
                        client -> {
                            scanner.tick(client);
                            return !scanner.busy()
                                    && scanner.saveStatus() == ScanPersistence.Status.SAVED;
                        },
                        300);
                try (var disk =
                        new ScanStore(
                                directory,
                                message -> {
                                    throw new AssertionError(message);
                                })) {
                    var saved = disk.loadState(world);
                    check(
                            saved.scans().size() == ScanStore.MAX_SAVED_SCANS
                                    && !saved.scans().containsKey("scan-0")
                                    && saved.scans().containsKey(replacement.scan())
                                    && saved.marks().get(replacement.scan()).get(0L).get(8 << 8)
                                    && saved.colors().get("scan-1").get("minecraft:diamond_ore")
                                            == 0xFF123456,
                            "After deleting and replacing a scan, the full library must survive reload");
                }
            } finally {
                context.setScreen(() -> null);
                context.runOnClient(client -> scanner.close());
            }
        } finally {
            try (var paths = Files.walk(directory)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                    Files.delete(path);
            } catch (IOException exception) {
                throw new AssertionError(exception);
            }
        }
    }

    private static void checkFull(Button button) {
        check(!button.active, "Creation must be disabled when the saved library is full");
        var narration = new ScreenNarrationCollector();
        narration.update(button::updateNarration);
        String text = narration.collectNarrationText(false);
        check(
                text.contains("Saved scan limit reached (" + ScanStore.MAX_SAVED_SCANS + ")")
                        && text.contains("Delete a saved scan"),
                "Disabled creation must explain the limit and how to make room");
    }

    private static Button button(Screen screen, String label) {
        return screen.children().stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .filter(button -> button.getMessage().getString().equals(label))
                .findFirst()
                .orElseThrow();
    }
}
