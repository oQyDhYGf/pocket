package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.client.scan.BlockScanner.ScanId;
import io.github.oqydhygf.pocket.client.scan.ScanSelection;
import io.github.oqydhygf.pocket.scan.ScanPersistence;
import io.github.oqydhygf.pocket.scan.ScanStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Set;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;

/** Individual searches, native overview/color controls, deferred chunks and real persistence. */
@SuppressWarnings("UnstableApiUsage")
public final class SavedScansGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        testManagementAndRelog(context);
        new ScanCreationGameTest().runTest(context);
        try (TestSingleplayerContext game = createWorld(context)) {
            game.getServer().runCommand("setblock 0 8 0 diamond_ore");
            game.getServer().runCommand("setblock 1 8 0 emerald_ore");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            client.level.getBlockState(new BlockPos(0, 8, 0)).is(Blocks.DIAMOND_ORE)
                                    && client.level
                                            .getBlockState(new BlockPos(1, 8, 0))
                                            .is(Blocks.EMERALD_ORE));
            testCopyCommand(context);
            testCompactCoordinates(context);
            testFailedSave(context);
            SavedScanLimitGameTest.verify(context);
        }
    }

    private static void testManagementAndRelog(ClientGameTestContext context) {
        TestWorldSave save;
        ScanId[] ids = new ScanId[3];
        try (TestSingleplayerContext game = createWorld(context)) {
            save = game.getWorldSave();
            game.getServer().runCommand("tp @a 0 5 0 0 0");
            game.getServer().runCommand("setblock 0 8 8 diamond_ore");
            game.getServer().runCommand("setblock 1 8 8 diamond_ore");
            game.getServer().runCommand("setblock 3 8 8 emerald_ore");
            game.getServer()
                    .runOnServer(
                            server ->
                                    server.overworld()
                                            .setBlock(
                                                    new BlockPos(1024, 8, 8),
                                                    Blocks.DIAMOND_ORE.defaultBlockState(),
                                                    3));
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            PocketClient.scans().available(client)
                                    && client.level
                                            .getBlockState(new BlockPos(3, 8, 8))
                                            .is(Blocks.EMERALD_ORE),
                    300);
            context.runOnClient(
                    client -> {
                        var scanner = PocketClient.scans();
                        scanner.start(
                                client,
                                Set.of(Blocks.DIAMOND_ORE, Blocks.EMERALD_ORE),
                                new BlockScanner.Bounds(0, 8, 8, 3, 8, 8));
                        ids[0] = scanner.savedScans(client).getFirst().id();
                    });
            done(context);
            context.runOnClient(
                    client -> {
                        var scanner = PocketClient.scans();
                        scanner.start(
                                client,
                                Set.of(Blocks.DIAMOND_ORE),
                                new BlockScanner.Bounds(0, 8, 8, 1, 8, 8));
                        ids[1] =
                                scanner.savedScans(client).stream()
                                        .filter(scan -> !scan.id().equals(ids[0]))
                                        .findFirst()
                                        .orElseThrow()
                                        .id();
                        scanner.start(
                                client,
                                ScanSelection.all(Set.of(Blocks.DIAMOND_ORE)),
                                new BlockScanner.Bounds(0, 8, 8, 1024, 8, 8),
                                "#minecraft:diamond_ores");
                        ids[2] =
                                scanner.savedScans(client).stream()
                                        .filter(
                                                scan ->
                                                        !scan.id().equals(ids[0])
                                                                && !scan.id().equals(ids[1]))
                                        .findFirst()
                                        .orElseThrow()
                                        .id();
                    });
            done(context);
            context.runOnClient(
                    client -> {
                        var scans = PocketClient.scans().savedScans(client);
                        check(
                                scans.size() == 3
                                        && scans.stream().map(scan -> scan.id()).distinct().count()
                                                == 3,
                                "Repeated searches must stay separate, including overlaps");
                        var multi =
                                scans.stream()
                                        .filter(scan -> scan.id().equals(ids[0]))
                                        .findFirst()
                                        .orElseThrow();
                        check(
                                multi.marks() == 3
                                        && multi.blocks().get("minecraft:diamond_ore") == 2
                                        && multi.blocks().get("minecraft:emerald_ore") == 1,
                                "Each scan must own its complete block counts");
                        check(
                                PocketClient.scans().pendingChunks() > 0,
                                "Missing chunks must remain visible in progress");
                    });
            context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
            context.clickScreenButton("Scans");
            context.waitForScreen(SavedScansScreen.class);
            var manager = context.computeOnClient(client -> client.gui.screen());
            context.clickScreenButton("Create scan");
            context.waitForScreen(CreateScanScreen.class);
            context.runOnClient(client -> checkLayout(client.gui.screen()));
            context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
            context.runOnClient(
                    client ->
                            check(
                                    client.gui.screen() == manager,
                                    "Cancel must return to the scan library"));
            context.getInput().resizeWindow(640, 480);
            clickButton(context, "2 block types");
            context.runOnClient(
                    client -> {
                        checkLayout(client.gui.screen());
                        check(
                                ((SavedScansScreen) client.gui.screen())
                                        .selectedScan()
                                        .equals(ids[0]),
                                "Selection must identify a search");
                        String text = detailText(client.gui.screen());
                        check(
                                text.contains("Start: 0, 8, 8")
                                        && text.contains("End: 3, 8, 8")
                                        && text.contains("Size: 4 × 1 × 1 blocks"),
                                "Overview must retain the full inclusive bounds");
                    });
            clickButton(context, "Show area");
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().savedScans(client).stream()
                                            .anyMatch(
                                                    scan ->
                                                            scan.id().equals(ids[0])
                                                                    && scan.areaVisible()),
                                    "Show area must enable the world box"));
            clickButton(context, "Hide on map");
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().savedScans(client).stream()
                                            .anyMatch(
                                                    scan ->
                                                            scan.id().equals(ids[0])
                                                                    && scan.areaVisible()
                                                                    && !scan.mapVisible()),
                                    "Hide on map must leave the world box shown"));
            clickButton(context, "Show on map");
            clickButton(context, "Color: Diamond Ore");
            context.waitForScreen(ColorPickerScreen.class);
            context.runOnClient(
                    client -> {
                        topField(client.gui.screen(), "Hex color").setValue("#55FFFF80");
                        topField(client.gui.screen(), "Hex color").setValue("#INVALID");
                        check(
                                PocketClient.scans().color(ids[0], "minecraft:diamond_ore")
                                        == 0x8055FFFF,
                                "Invalid edits must preserve the last valid color and alpha");
                    });
            context.clickScreenButton("Reset");
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().color(ids[0], "minecraft:diamond_ore")
                                        == PocketClient.settings().scanColor.get(),
                                "Reset follows the default color");
                        topField(client.gui.screen(), "Hex color").setValue("#55FFFF80");
                    });
            context.clickScreenButton("Done");
            clickButton(context, "Color: Emerald Ore");
            context.runOnClient(
                    client -> topField(client.gui.screen(), "Hex color").setValue("#FFAA0080"));
            context.clickScreenButton("Done");
            clickButton(context, "Area color");
            context.waitForScreen(ColorPickerScreen.class);
            context.runOnClient(
                    client -> topField(client.gui.screen(), "Hex color").setValue("#123456"));
            context.clickScreenButton("Cancel");
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().ownAreaColor(ids[0]) == null,
                                    "Cancel leaves the area following the setting"));
            clickButton(context, "Area color");
            context.waitForScreen(ColorPickerScreen.class);
            context.runOnClient(
                    client -> topField(client.gui.screen(), "Hex color").setValue("#FF55AA"));
            context.clickScreenButton("Reset");
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().ownAreaColor(ids[0]) == null,
                                "Reset makes the area follow the setting again");
                        topField(client.gui.screen(), "Hex color").setValue("#FF55AA");
                    });
            context.clickScreenButton("Done");
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().color(ids[0], "minecraft:emerald_ore")
                                        == 0x80FFAA00,
                                "One scan can have different block colors");
                        check(
                                PocketClient.scans().color(ids[1], "minecraft:diamond_ore")
                                        == PocketClient.settings().scanColor.get(),
                                "Colors must not leak to overlapping scans");
                        check(
                                PocketClient.scans().areaColor(ids[0]) == 0xFFFF55AA,
                                "A scan's area takes its own color");
                        check(
                                PocketClient.scans().areaColor(ids[1])
                                        == PocketClient.settings().scanAreaColor.get(),
                                "Other scans' areas keep following the setting");
                        checkLayout(client.gui.screen());
                        detailList(client.gui.screen()).setScrollAmount(0);
                    });
            context.takeScreenshot("pocket-saved-scans-minimum");
            context.getInput().resizeWindow(1280, 800);
            context.runOnClient(
                    client -> {
                        checkLayout(client.gui.screen());
                        detailList(client.gui.screen()).setScrollAmount(0);
                    });
            context.takeScreenshot("pocket-saved-scans-overview");
            fullscreenShots(context, "pocket-saved-scans-overview");
            context.clickScreenButton("Done");
            context.clickScreenButton("Scans");
            context.runOnClient(
                    client ->
                            check(
                                    client.gui.screen() == manager
                                            && ((SavedScansScreen) manager)
                                                    .selectedScan()
                                                    .equals(ids[0]),
                                    "The library must remember its selection"));
            context.clickScreenButton("Done");
            context.clickScreenButton("Done");
            context.runOnClient(
                    client -> {
                        PocketClient.settings().overlays.edit("true");
                        PocketClient.settings().scans.edit("true");
                    });
            game.getConnection().waitForChunksRender();
            context.waitTicks(3);
            context.takeScreenshot("pocket-scan-area-and-pending");
            context.runOnClient(client -> PocketClient.scans().flush());
        }
        try (TestSingleplayerContext game = save.open()) {
            game.getConnection().waitForChunksDownload();
            context.waitFor(
                    client ->
                            PocketClient.scans().available(client) && !PocketClient.scans().busy(),
                    300);
            context.runOnClient(
                    client -> {
                        var scans = PocketClient.scans().savedScans(client);
                        check(
                                scans.size() == 3
                                        && scans.stream()
                                                .anyMatch(
                                                        scan ->
                                                                scan.id().equals(ids[0])
                                                                        && scan.areaVisible()),
                                "Separate scans, identities and area display must survive relogging");
                        check(
                                PocketClient.scans().color(ids[0], "minecraft:diamond_ore")
                                                == 0x8055FFFF
                                        && PocketClient.scans()
                                                        .color(ids[0], "minecraft:emerald_ore")
                                                == 0x80FFAA00,
                                "Per-scan block colors and alpha must survive relogging");
                        try (var disk =
                                new ScanStore(
                                        Pocket.configDir().resolve("scans"),
                                        message -> {
                                            throw new AssertionError(message);
                                        })) {
                            var state = disk.loadState(BlockScanner.worldKey(client));
                            check(
                                    state.scans().size() == 3
                                            && state.scans().get(ids[0].scan()).minX() == 0
                                            && state.scans().get(ids[0].scan()).maxX() == 3,
                                    "Disk must retain each scan's original bounds");
                        }
                        PocketClient.scans().delete(client, ids[1]);
                        check(
                                PocketClient.scans().contains(new BlockPos(0, 8, 8)),
                                "Deleting an overlap must preserve other scans' marks");
                    });
            game.getServer().runCommand("setblock 0 8 8 air");
            game.getServer().runCommand("setblock 1 8 8 air");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            PocketClient.scans().savedScans(client).stream()
                                    .anyMatch(
                                            scan -> scan.id().equals(ids[2]) && scan.marks() == 0),
                    300);
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().pendingChunks() > 0,
                                "Breaking a scan's last mark must keep its unchecked chunks");
                        check(
                                PocketClient.scans().savedScans(client).size() == 2,
                                "The emerald scan and the waiting area scan must remain");
                    });
            game.getServer().runCommand("setblock 3 8 8 air");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            PocketClient.scans().savedScans(client).stream()
                                    .noneMatch(scan -> scan.id().equals(ids[0])),
                    300);
            game.getServer().runCommand("tp @a 1024 5 8");
            context.waitFor(client -> client.player.getX() > 1000, 300);
            context.waitFor(client -> PocketClient.scans().contains(new BlockPos(1024, 8, 8)), 300);
            done(context);
            context.runOnClient(client -> PocketClient.scans().delete(client, ids[2]));
            context.waitTicks(20);
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().savedScans(client).isEmpty()
                                        && PocketClient.scans().pendingChunks() == 0
                                        && !PocketClient.scans().contains(new BlockPos(1024, 8, 8)),
                                "Deleting a scan must remove its marks and pending chunks");
                        PocketClient.scans().flush();
                        try (var disk =
                                new ScanStore(
                                        Pocket.configDir().resolve("scans"),
                                        message -> {
                                            throw new AssertionError(message);
                                        })) {
                            var state = disk.loadState(BlockScanner.worldKey(client));
                            check(
                                    state.scans().isEmpty()
                                            && state.marks().isEmpty()
                                            && state.pending().isEmpty()
                                            && state.colors().isEmpty(),
                                    "Deleting the last scans must remove all scan state from disk");
                        }
                    });
        }
    }

    private static void testCopyCommand(ClientGameTestContext context) {
        context.waitFor(client -> PocketClient.scans().available(client), 300);
        context.runOnClient(
                client ->
                        PocketClient.scans()
                                .start(
                                        client,
                                        Set.of(Blocks.DIAMOND_ORE, Blocks.EMERALD_ORE),
                                        new BlockScanner.Bounds(0, 8, 0, 1, 8, 0)));
        done(context);
        context.setScreen(
                () -> new SavedScansScreen(null, PocketClient.scans(), PocketClient.settings()));
        clickButton(context, "2 block types");
        for (int[] size : new int[][] {{640, 480}, {840, 720}, {1280, 800}}) {
            context.getInput().resizeWindow(size[0], size[1]);
            context.runOnClient(
                    client -> {
                        checkLayout(client.gui.screen());
                        checkDetailActions(client.gui.screen());
                    });
        }
        clickButton(context, "Copy command");
        context.runOnClient(
                client -> {
                    check(
                            client.keyboardHandler
                                    .getClipboard()
                                    .equals("/pocket scan diamond_ore,emerald_ore 0 8 0 1 8 0"),
                            "Copy command must include the scan's positions and filtered blocks");
                    check(
                            controls(client.gui.screen()).stream()
                                    .anyMatch(
                                            widget ->
                                                    widget.getMessage()
                                                            .getString()
                                                            .equals("Copied")),
                            "Copying must confirm on the button");
                });
        // Clear diamond_ore (first alphabetically of two equally sized groups) and copy again.
        clickButton(context, "×");
        clickButton(context, "Clear");
        context.runOnClient(
                client ->
                        check(
                                controls(client.gui.screen()).stream()
                                        .anyMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                .getString()
                                                                .equals("Copy command")),
                                "Clearing a block type must reset the copied confirmation"));
        clickButton(context, "Copy command");
        String filteredCommand =
                context.computeOnClient(client -> client.keyboardHandler.getClipboard());
        check(
                filteredCommand.equals("/pocket scan emerald_ore 0 8 0 1 8 0"),
                "Copy command must reflect remaining blocks after clearing a type: "
                        + filteredCommand);
        clickButton(context, "Delete scan");
        Screen armed = context.computeOnClient(client -> client.gui.screen());
        context.setScreen(() -> null);
        context.setScreen(() -> armed);
        clickButton(context, "Delete scan");
        clickButton(context, "Confirm delete");
        context.clickScreenButton("Done");
        context.runOnClient(
                client -> client.player.connection.sendCommand(filteredCommand.substring(1)));
        done(context);
        context.runOnClient(
                client -> {
                    var scans = PocketClient.scans().savedScans(client);
                    check(scans.size() == 1, "Running the copied command must recreate one scan");
                    var recreated = scans.getFirst();
                    check(
                            recreated.bounds().equals(new BlockScanner.Bounds(0, 8, 0, 1, 8, 0))
                                    && recreated
                                            .blocks()
                                            .keySet()
                                            .equals(Set.of("minecraft:emerald_ore"))
                                    && PocketClient.scans().contains(new BlockPos(1, 8, 0))
                                    && !PocketClient.scans().contains(new BlockPos(0, 8, 0)),
                            "Running the copied command must match the exact bounds and remaining blocks");
                });
        deleteScans(context);

        // Tag and built-in state-filtered scans keep their selectors when unmodified.
        context.runOnClient(
                client ->
                        client.player.connection.sendCommand(
                                "pocket scan #minecraft:diamond_ores 0 8 0 1 8 0"));
        done(context);
        context.setScreen(
                () -> new SavedScansScreen(null, PocketClient.scans(), PocketClient.settings()));
        clickButton(context, "#diamond_ores");
        clickButton(context, "Copy command");
        String tagCommand =
                context.computeOnClient(client -> client.keyboardHandler.getClipboard());
        check(
                tagCommand.equals("/pocket scan #diamond_ores 0 8 0 1 8 0"),
                "Tag scans must preserve their tag selector when copied: " + tagCommand);
        context.clickScreenButton("Done");
        deleteScans(context);
        context.runOnClient(
                client -> client.player.connection.sendCommand(tagCommand.substring(1)));
        done(context);
        context.runOnClient(
                client ->
                        check(
                                PocketClient.scans().contains(new BlockPos(0, 8, 0))
                                        && !PocketClient.scans().contains(new BlockPos(1, 8, 0)),
                                "Running the copied tag command must match the same blocks"));
        deleteScans(context);
        context.getInput().resizeWindow(1280, 720);
    }

    private static void checkDetailActions(Screen screen) {
        var list = detailList(screen);
        var actions =
                list.children().stream()
                        .flatMap(entry -> entry.children().stream())
                        .filter(Button.class::isInstance)
                        .map(Button.class::cast)
                        .filter(
                                b ->
                                        Set.of(
                                                        "Show area",
                                                        "Hide area",
                                                        "Show on map",
                                                        "Hide on map",
                                                        "Copy command",
                                                        "Copied",
                                                        "Delete scan",
                                                        "Confirm delete")
                                                .contains(b.getMessage().getString()))
                        .toList();
        check(actions.size() == 4, "Scan details must show all four action buttons");
        for (int i = 0; i < actions.size(); i++) {
            Button first = actions.get(i);
            check(
                    first.getX() >= list.getRowLeft()
                            && first.getRight() <= list.getRowLeft() + list.getRowWidth(),
                    "Action button must stay inside detail row: " + first.getMessage().getString());
            for (int j = i + 1; j < actions.size(); j++) {
                Button second = actions.get(j);
                check(
                        first.getRight() <= second.getX()
                                || second.getRight() <= first.getX()
                                || first.getBottom() <= second.getY()
                                || second.getBottom() <= first.getY(),
                        "Action buttons must not overlap: "
                                + first.getMessage().getString()
                                + " / "
                                + second.getMessage().getString());
            }
        }
    }

    private static void testCompactCoordinates(ClientGameTestContext context) {
        context.waitFor(client -> PocketClient.scans().available(client), 300);
        context.runOnClient(
                client ->
                        PocketClient.scans()
                                .start(
                                        client,
                                        Set.of(Blocks.ANCIENT_DEBRIS),
                                        new BlockScanner.Bounds(
                                                -29999999, -64, -29999999, -29996000, -63,
                                                -29996000)));
        done(context);
        context.getInput().resizeWindow(640, 480);
        context.setScreen(
                () -> new SavedScansScreen(null, PocketClient.scans(), PocketClient.settings()));
        clickButton(context, "Ancient Debris");
        context.runOnClient(
                client -> {
                    checkLayout(client.gui.screen());
                    String text = detailText(client.gui.screen());
                    check(
                            text.contains("Start: -29999999, -64, -29999999")
                                    && text.contains("End: -29996000, -63, -29996000")
                                    && text.contains("63001 chunks remaining"),
                            "Wrapped text must retain every coordinate and the full pending count");
                });
        context.takeScreenshot("pocket-saved-scans-long-coordinates");
        clickButton(context, "Delete scan");
        clickButton(context, "Confirm delete");
        context.clickScreenButton("Done");
        context.getInput().resizeWindow(1280, 720);
    }

    private static void done(ClientGameTestContext context) {
        context.waitFor(client -> !PocketClient.scans().busy(), 300);
    }

    private static ContainerObjectSelectionList<?> detailList(Screen screen) {
        return (ContainerObjectSelectionList<?>)
                screen.children().stream()
                        .filter(ContainerObjectSelectionList.class::isInstance)
                        .reduce((a, b) -> b)
                        .orElseThrow();
    }

    private static String detailText(Screen screen) {
        StringBuilder text = new StringBuilder();
        detailList(screen)
                .children()
                .forEach(
                        row ->
                                row.visitWidgets(
                                        widget ->
                                                text.append(widget.getMessage().getString())
                                                        .append('\n')));
        return text.toString();
    }

    private static Button button(Screen screen, String label) {
        return screen.children().stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .filter(button -> button.getMessage().getString().equals(label))
                .findFirst()
                .orElseThrow();
    }

    private static void testFailedSave(ClientGameTestContext context) {
        Path directory;
        try {
            directory = Files.createTempDirectory("pocket-scan-ui-failure");
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
        Path blocked = directory.resolve("scans");
        BlockScanner[] local = new BlockScanner[1];
        try {
            Files.writeString(blocked, "blocked directory");
            try (ScanStore store = new ScanStore(blocked, message -> {})) {
                context.runOnClient(
                        client -> local[0] = new BlockScanner(store, PocketClient.settings()));
                context.waitFor(client -> local[0].available(client), 300);
                context.runOnClient(
                        client ->
                                check(
                                        local[0].start(
                                                        client,
                                                        Set.of(Blocks.DIAMOND_ORE),
                                                        new BlockScanner.Bounds(0, 8, 0, 1, 8, 0))
                                                .accepted(),
                                        "The failure fixture must start only after loading completes"));
                context.runOnClient(
                        client ->
                                local[0].start(
                                        client,
                                        Set.of(Blocks.EMERALD_ORE),
                                        new BlockScanner.Bounds(0, 8, 0, 1, 8, 0)));
                context.waitFor(
                        client -> {
                            local[0].tick(client);
                            return !local[0].busy()
                                    && local[0].saveStatus() == ScanPersistence.Status.FAILED;
                        },
                        300);
                context.getInput().resizeWindow(640, 480);
                context.setScreen(
                        () -> new SavedScansScreen(null, local[0], PocketClient.settings()));
                clickButton(context, "Diamond Ore");
                clickButton(context, "Color: Diamond Ore");
                context.runOnClient(
                        client -> topField(client.gui.screen(), "Hex color").setValue("#123ABC"));
                context.clickScreenButton("Done");
                context.waitFor(
                        client -> {
                            local[0].tick(client);
                            return local[0].saveStatus() == ScanPersistence.Status.FAILED;
                        },
                        300);
                // The screen turns its retry button on and off as it ticks, so a save that ends
                // between two ticks shows on the button only after the next one.
                context.waitTick();
                context.runOnClient(
                        client -> {
                            check(
                                    button(client.gui.screen(), "Retry save").active,
                                    "Failed saves must expose an enabled retry button");
                            check(
                                    ((SavedScansScreen) client.gui.screen())
                                            .saveStatusText()
                                            .equals("Save failed — retry"),
                                    "A failed write must never be shown as saved");
                            checkLayout(client.gui.screen());
                        });
                context.takeScreenshot("pocket-saved-scans-save-failure");
                clickButton(context, "Delete scan");
                clickButton(context, "Confirm delete");
                context.waitFor(
                        client -> {
                            local[0].tick(client);
                            return local[0].saveStatus() == ScanPersistence.Status.FAILED;
                        },
                        300);
                context.runOnClient(
                        client -> {
                            check(
                                    local[0].markedCount() == 1,
                                    "A failed clear must retain the latest in-memory state");
                            check(
                                    !local[0].contains(new BlockPos(0, 8, 0)),
                                    "A failed save must not restore the cleared type");
                        });
                Files.delete(blocked);
                context.clickScreenButton("Retry save");
                context.waitFor(
                        client -> {
                            local[0].tick(client);
                            return local[0].saveStatus() == ScanPersistence.Status.SAVED;
                        },
                        300);
                context.waitTick();
                context.runOnClient(
                        client -> {
                            check(
                                    ((SavedScansScreen) client.gui.screen())
                                            .saveStatusText()
                                            .equals("Saved"),
                                    "Successful recovery must update the visible status");
                            check(
                                    !button(client.gui.screen(), "Retry save").active,
                                    "Retry must be disabled after acknowledgment");
                            try (ScanStore disk =
                                    new ScanStore(
                                            blocked,
                                            message -> {
                                                throw new AssertionError(message);
                                            })) {
                                var state = disk.loadState(BlockScanner.worldKey(client));
                                check(
                                        state.queried().values().stream()
                                                .flatMap(Set::stream)
                                                .collect(Collectors.toSet())
                                                .equals(Set.of("minecraft:emerald_ore")),
                                        "Retry must persist the newest clear, not the older scan");
                                check(
                                        state.colors().isEmpty(),
                                        "Clearing must also remove its color override");
                            }
                        });
                context.clickScreenButton("Done");
                context.runOnClient(client -> local[0].close());
            }
        } catch (IOException exception) {
            throw new AssertionError(exception);
        } finally {
            context.setScreen(() -> null);
            try (var paths = Files.walk(directory)) {
                paths.sorted(Comparator.reverseOrder())
                        .forEach(
                                path -> {
                                    try {
                                        Files.deleteIfExists(path);
                                    } catch (IOException exception) {
                                        throw new UncheckedIOException(exception);
                                    }
                                });
            } catch (IOException exception) {
                throw new AssertionError(exception);
            }
        }
    }
}
