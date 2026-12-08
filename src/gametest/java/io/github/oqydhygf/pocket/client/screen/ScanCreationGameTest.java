package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.client.scan.BlockScanner.ScanId;
import io.github.oqydhygf.pocket.scan.ScanStore;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.narration.ScreenNarrationCollector;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;

/** Real form/picker input, queued type removal, persistence and deferred chunk results. */
@SuppressWarnings("UnstableApiUsage")
final class ScanCreationGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        String preset = "ui_scan_fixture";
        String previous =
                context.computeOnClient(client -> PocketClient.scanPresets().presets().get(preset));
        TestWorldSave save;
        ScanId[] id = new ScanId[1];
        try {
            try (TestSingleplayerContext game = createWorld(context)) {
                save = game.getWorldSave();
                game.getServer().runCommand("fill -4 4 -8 4 4 4 stone");
                game.getServer().runCommand("tp @a 0 5 -4 0 0");
                game.getServer().runCommand("setblock 0 8 0 diamond_ore");
                game.getServer().runCommand("setblock 1 8 0 emerald_ore");
                game.getServer()
                        .runOnServer(
                                server -> {
                                    server.overworld()
                                            .setBlock(
                                                    new BlockPos(1024, 8, 0),
                                                    Blocks.DIAMOND_ORE.defaultBlockState(),
                                                    3);
                                    server.overworld()
                                            .setBlock(
                                                    new BlockPos(1024, 8, 1),
                                                    Blocks.EMERALD_ORE.defaultBlockState(),
                                                    3);
                                });
                game.getConnection().waitForClientboundPackets();
                context.waitFor(
                        client ->
                                PocketClient.scans().available(client)
                                        && client.level
                                                .getBlockState(new BlockPos(1, 8, 0))
                                                .is(Blocks.EMERALD_ORE),
                        300);
                // Removal before captures run must discard that type from the queued work too.
                context.runOnClient(
                        client -> {
                            var scanner = PocketClient.scans();
                            id[0] =
                                    scanner.start(
                                                    client,
                                                    Set.of(Blocks.DIAMOND_ORE, Blocks.EMERALD_ORE),
                                                    new BlockScanner.Bounds(0, 8, 0, 1, 8, 0))
                                            .id();
                            scanner.removeType(client, id[0], "minecraft:diamond_ore");
                        });
                done(context);
                context.runOnClient(
                        client -> {
                            check(
                                    !PocketClient.scans().contains(new BlockPos(0, 8, 0))
                                            && PocketClient.scans().contains(new BlockPos(1, 8, 0)),
                                    "Queued captures must not restore a removed block type");
                            PocketClient.scans().delete(client, id[0]);
                            check(
                                    PocketClient.scanPresets()
                                            .save(
                                                    preset,
                                                    "minecraft:diamond_ore,minecraft:emerald_ore"),
                                    "Prepare the picker preset");
                        });
                context.setScreen(
                        () ->
                                new SavedScansScreen(
                                        null, PocketClient.scans(), PocketClient.settings()));
                context.clickScreenButton("Create scan");
                context.waitForScreen(CreateScanScreen.class);
                context.runOnClient(
                        client -> {
                            checkLayout(client.gui.screen());
                            check(
                                    !createButton(client.gui.screen()).active,
                                    "An empty target selection must disable creation");
                            check(
                                    narrationText(createButton(client.gui.screen()))
                                            .contains("Choose at least one block or tag."),
                                    "An empty selection must explain why creation is disabled");
                        });
                // Blocks are picked right on the form; a preset fills the selection.
                context.clickScreenButton("Use a preset");
                context.waitForScreen(CategoryDropdownScreen.class);
                clickButton(context, preset);
                context.waitForScreen(CreateScanScreen.class);
                context.runOnClient(
                        client ->
                                check(
                                        ((CreateScanScreen) client.gui.screen())
                                                        .selectedSelectors()
                                                        .size()
                                                == 2,
                                        "A preset must fill the selection without running a command"));
                context.runOnClient(
                        client -> search(client.gui.screen()).setValue("minecraft:diamond_ore"));
                clickButton(context, "minecraft:diamond_ore");
                context.runOnClient(
                        client ->
                                check(
                                        ((CreateScanScreen) client.gui.screen())
                                                        .selectedSelectors()
                                                        .size()
                                                == 1,
                                        "Clicking a checked block unchecks it"));
                clickButton(context, "minecraft:diamond_ore");
                context.getInput().resizeWindow(640, 480);
                context.runOnClient(
                        client -> {
                            checkLayout(client.gui.screen());
                            check(
                                    ((CreateScanScreen) client.gui.screen())
                                                    .selectedSelectors()
                                                    .size()
                                            == 2,
                                    "Target selection must persist through search and resize");
                        });
                context.takeScreenshot("pocket-create-scan-picker-minimum");
                var draft = context.computeOnClient(client -> client.gui.screen());
                context.runOnClient(
                        client ->
                                draft.setFocused(
                                        draft.children().stream()
                                                .filter(Button.class::isInstance)
                                                .map(Button.class::cast)
                                                .filter(
                                                        button ->
                                                                button.getMessage()
                                                                        .getString()
                                                                        .equals("Cancel"))
                                                .findFirst()
                                                .orElseThrow()));
                context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
                context.waitForScreen(SavedScansScreen.class);
                context.runOnClient(
                        client ->
                                check(
                                        PocketClient.scans().savedScans(client).isEmpty(),
                                        "Enter on Cancel must cancel even when the form is valid"));
                context.setScreen(() -> draft);
                clickButton(context, "Area");
                context.runOnClient(
                        client -> {
                            field(client.gui.screen(), "Start X").setValue("invalid");
                            check(
                                    !createButton(client.gui.screen()).active,
                                    "Invalid bounds must disable creation");
                            position(context, client.gui.screen(), "Start", "1024", "8", "1");
                            position(context, client.gui.screen(), "End", "0", "8", "0");
                            check(
                                    createButton(client.gui.screen()).active,
                                    "A valid reversed area must enable creation");
                            check(
                                    !narrationText(createButton(client.gui.screen()))
                                            .contains("Choose at least one block or tag."),
                                    "A valid form must dismiss the disabled creation hint");
                            checkLayout(client.gui.screen());
                        });
                context.takeScreenshot("pocket-create-scan-area-minimum");
                context.getInput().resizeWindow(1280, 800);
                context.runOnClient(client -> checkLayout(client.gui.screen()));
                context.takeScreenshot("pocket-create-scan-area");
                fullscreenShots(context, "pocket-create-scan-area");
                context.clickScreenButton("Create scan");
                context.waitForScreen(SavedScansScreen.class);
                id[0] =
                        context.computeOnClient(
                                client -> ((SavedScansScreen) client.gui.screen()).selectedScan());
                done(context);
                context.runOnClient(
                        client -> {
                            var scan =
                                    PocketClient.scans().savedScans(client).stream()
                                            .filter(value -> value.id().equals(id[0]))
                                            .findFirst()
                                            .orElseThrow();
                            check(
                                    scan.marks() == 2
                                            && scan.blocks().size() == 2
                                            && scan.pendingChunks() > 0
                                            && scan.bounds()
                                                    .equals(
                                                            new BlockScanner.Bounds(
                                                                    0, 8, 0, 1024, 8, 1)),
                                    "The form must create and select one independent scan with inclusive normalized bounds");
                            PocketClient.scans()
                                    .setColor(client, id[0], "minecraft:diamond_ore", 0xFF123456);
                            PocketClient.scans()
                                    .setColor(client, id[0], "minecraft:emerald_ore", 0xFF654321);
                        });
                clickButton(context, "Show area");
                // Diamond is the first of the two equally sized groups; × arms, Clear confirms.
                clickButton(context, "×");
                clickButton(context, "Clear");
                context.runOnClient(
                        client -> {
                            var scan =
                                    PocketClient.scans().savedScans(client).stream()
                                            .filter(value -> value.id().equals(id[0]))
                                            .findFirst()
                                            .orElseThrow();
                            check(
                                    scan.marks() == 1
                                            && !scan.blocks().containsKey("minecraft:diamond_ore")
                                            && scan.blocks().get("minecraft:emerald_ore") == 1
                                            && scan.pendingChunks() > 0,
                                    "GUI type removal must retain the other type and its deferred chunks");
                            check(
                                    PocketClient.scans().color(id[0], "minecraft:diamond_ore")
                                                    == PocketClient.settings().scanColor.get()
                                            && PocketClient.scans()
                                                            .color(id[0], "minecraft:emerald_ore")
                                                    == 0xFF654321,
                                    "Removing a type must remove only its color override");
                            var preview = PocketClient.scans().pendingChunkCoordinates(3);
                            check(
                                    preview.size() == 3 && preview.stream().distinct().count() == 3,
                                    "The HUD must preview at most three unique missing chunks by default");
                            check(
                                    preview == PocketClient.scans().pendingChunkCoordinates(3),
                                    "Unchanged chunk previews must be cached");
                            check(
                                    PocketClient.scans().pendingChunkCoordinates(0).isEmpty()
                                            && PocketClient.scans()
                                                            .pendingChunkCoordinates(1)
                                                            .size()
                                                    == 1,
                                    "The coordinate limit must support hiding the preview and showing fewer coordinates");
                            PocketClient.settings().scanAreaColor.edit("#FFAA0080");
                            PocketClient.settings().scanAreaThroughWalls.edit("false");
                            PocketClient.settings().scans.edit("false");
                            PocketClient.settings().overlays.edit("true");
                            PocketClient.settings().scanPendingChunkLimit.edit("3");
                            PocketClient.scans().flush();
                        });
                context.takeScreenshot("pocket-scan-remove-type");
                context.clickScreenButton("Done");
                game.getConnection().waitForChunksRender();
                context.waitTicks(3);
                context.takeScreenshot("pocket-scan-pending-coordinates");
            }
            try (TestSingleplayerContext game = save.open()) {
                game.getConnection().waitForChunksDownload();
                context.waitFor(
                        client ->
                                PocketClient.scans().available(client)
                                        && !PocketClient.scans().busy(),
                        300);
                var missing =
                        context.computeOnClient(
                                client ->
                                        PocketClient.scans().pendingChunkCoordinates(3).getFirst());
                context.runOnClient(
                        client -> {
                            var scan =
                                    PocketClient.scans().savedScans(client).stream()
                                            .filter(value -> value.id().equals(id[0]))
                                            .findFirst()
                                            .orElseThrow();
                            check(
                                    scan.blocks().keySet().equals(Set.of("minecraft:emerald_ore")),
                                    "Removed types must stay removed after relogging");
                            try (var disk =
                                    new ScanStore(
                                            Pocket.configDir().resolve("scans"),
                                            message -> {
                                                throw new AssertionError(message);
                                            })) {
                                var state = disk.loadState(BlockScanner.worldKey(client));
                                check(
                                        state.pending().stream()
                                                .filter(area -> area.scanId().equals(id[0].scan()))
                                                .allMatch(
                                                        area ->
                                                                area.blocks()
                                                                        .equals(
                                                                                List.of(
                                                                                        "minecraft:emerald_ore"))),
                                        "Deferred searches on disk must exclude removed types");
                            }
                        });
                game.getServer()
                        .runCommand(
                                "tp @a "
                                        + ((missing.x() << 4) + 8)
                                        + " 5 "
                                        + ((missing.z() << 4) + 8));
                context.waitFor(
                        client ->
                                client.level
                                                .getChunkSource()
                                                .getChunk(
                                                        missing.x(),
                                                        missing.z(),
                                                        net.minecraft.world.level.chunk.status
                                                                .ChunkStatus.FULL,
                                                        false)
                                        != null,
                        300);
                context.waitFor(
                        client ->
                                !PocketClient.scans().busy()
                                        && !PocketClient.scans()
                                                .pendingChunkCoordinates(3)
                                                .contains(missing),
                        300);
                game.getServer().runCommand("tp @a 1024 5 0");
                context.waitFor(
                        client -> PocketClient.scans().contains(new BlockPos(1024, 8, 1)), 300);
                done(context);
                context.runOnClient(
                        client ->
                                check(
                                        !PocketClient.scans().contains(new BlockPos(1024, 8, 0)),
                                        "Newly loaded chunks must never restore a removed type"));
                context.setScreen(
                        () ->
                                new SavedScansScreen(
                                        null, PocketClient.scans(), PocketClient.settings()));
                clickButton(context, "Emerald Ore");
                clickButton(context, "×");
                clickButton(context, "Clear");
                context.runOnClient(
                        client ->
                                check(
                                        PocketClient.scans().savedScans(client).isEmpty()
                                                && PocketClient.scans().pendingChunks() == 0,
                                        "Clearing the final type must remove the scan and all pending work"));
                context.clickScreenButton("Done");
            }
        } finally {
            context.setScreen(() -> null);
            context.runOnClient(
                    client -> {
                        if (previous == null) PocketClient.scanPresets().delete(preset);
                        else PocketClient.scanPresets().save(preset, previous);
                        PocketClient.settings().scans.edit("true");
                    });
            context.getInput().resizeWindow(1280, 720);
        }
    }

    private static void position(
            ClientGameTestContext context,
            Screen screen,
            String name,
            String x,
            String y,
            String z) {
        field(screen, name + " X").setValue(x);
        field(screen, name + " Y").setValue(y);
        field(screen, name + " Z").setValue(z);
    }

    private static Button createButton(Screen screen) {
        return screen.children().stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .filter(button -> button.getMessage().getString().equals("Create scan"))
                .findFirst()
                .orElseThrow();
    }

    private static void done(ClientGameTestContext context) {
        context.waitFor(client -> !PocketClient.scans().busy(), 300);
    }

    private static String narrationText(Button button) {
        var collector = new ScreenNarrationCollector();
        collector.update(button::updateNarration);
        return collector.collectNarrationText(false);
    }
}
