package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import org.lwjgl.glfw.GLFW;

/**
 * Reopening through the keybind and command must restore navigation without stale return screens.
 */
@SuppressWarnings("UnstableApiUsage")
final class SettingsMemoryGameTest {
    static void verify(ClientGameTestContext context) {
        context.getInput().pressKey(GLFW.GLFW_KEY_U);
        context.waitForScreen(PocketSettingsScreen.class);
        Screen settings = context.computeOnClient(client -> client.gui.screen());
        clickButton(context, "Ranges");
        clickButton(context, "▸ Breeze");
        context.runOnClient(client -> settingsList(client.gui.screen()).setScrollAmount(180));
        double scroll =
                context.computeOnClient(client -> settingsList(client.gui.screen()).scrollAmount());
        check(scroll > 0, "The settings memory fixture must be scrolled");
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.getInput().pressKey(GLFW.GLFW_KEY_U);
        context.waitForScreen(PocketSettingsScreen.class);
        context.runOnClient(
                client -> {
                    check(
                            client.gui.screen() == settings,
                            "The keybind must reopen the same menu session");
                    check(
                            settingsList(settings).scrollAmount() == scroll,
                            "Reopening must restore the settings scroll position");
                    check(
                            controls(settings).stream()
                                    .anyMatch(
                                            widget ->
                                                    widget instanceof Button
                                                            && widget.getMessage()
                                                                    .getString()
                                                                    .equals("▾ Breeze")),
                            "Reopening must restore the category and expanded sections");
                });
        context.clickScreenButton("Done");
        context.runOnClient(client -> client.player.connection.sendCommand("pocket"));
        context.waitForScreen(PocketSettingsScreen.class);
        context.runOnClient(
                client -> {
                    check(
                            settingsList(settings).scrollAmount() == scroll,
                            "The command must share the keybind's remembered position");
                    search(settings).setValue("Breeze");
                });
        context.clickScreenButton("Done");
        Screen parent = context.computeOnClient(client -> new PauseScreen(true));
        context.setScreen(() -> parent);
        context.runOnClient(client -> client.player.connection.sendCommand("pocket"));
        context.waitForScreen(PocketSettingsScreen.class);
        context.runOnClient(
                client ->
                        check(
                                search(client.gui.screen()).getValue().equals("Breeze"),
                                "Reopening must retain the search"));
        context.clickScreenButton("Done");
        context.runOnClient(
                client ->
                        check(
                                client.gui.screen() == parent,
                                "Closing must return to the screen that opened the menu this time"));
        context.setScreen(() -> null);
        context.getInput().pressKey(GLFW.GLFW_KEY_U);
        context.waitForScreen(PocketSettingsScreen.class);
        verifyBlocks(context);
        context.clickScreenButton("Done");
    }

    private static void verifyBlocks(ClientGameTestContext context) {
        context.clickScreenButton("Blocks");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.runOnClient(client -> search(client.gui.screen()).setValue("stone"));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(
                client -> {
                    var screen = (BlockEncyclopediaScreen) client.gui.screen();
                    screen.openRow(screen.shownRows().getFirst());
                });
        Screen blocks = context.computeOnClient(client -> client.gui.screen());
        context.runOnClient(
                client -> {
                    lists(blocks).get(0).setScrollAmount(180);
                    lists(blocks).get(1).setScrollAmount(90);
                });
        double[] scroll =
                context.computeOnClient(
                        client ->
                                new double[] {
                                    lists(blocks).get(0).scrollAmount(),
                                    lists(blocks).get(1).scrollAmount()
                                });
        check(
                scroll[0] > 0 && scroll[1] > 0,
                "The encyclopedia memory fixture must scroll both panes");
        String selected =
                context.computeOnClient(
                        client -> ((BlockEncyclopediaScreen) blocks).selectedBlock().entry().id());
        context.clickScreenButton("Properties");
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitForScreen(BlockEncyclopediaScreen.class);
        checkBlocks(context, blocks, scroll, selected);
        context.setScreen(() -> null);
        context.getInput().pressKey(GLFW.GLFW_KEY_U);
        context.waitForScreen(BlockEncyclopediaScreen.class);
        checkBlocks(context, blocks, scroll, selected);
        context.runOnClient(client -> client.gui.screen().onClose());
        context.waitForScreen(PocketSettingsScreen.class);
        context.clickScreenButton("Blocks");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        checkBlocks(context, blocks, scroll, selected);
        context.runOnClient(client -> client.gui.screen().onClose());
        context.waitForScreen(PocketSettingsScreen.class);
    }

    private static void checkBlocks(
            ClientGameTestContext context, Screen blocks, double[] scroll, String selected) {
        context.runOnClient(
                client -> {
                    check(
                            client.gui.screen() == blocks,
                            "Reopening must restore the last Pocket screen");
                    check(
                            search(blocks).getValue().equals("stone"),
                            "The block search must survive navigation");
                    check(
                            ((BlockEncyclopediaScreen) blocks)
                                    .selectedBlock()
                                    .entry()
                                    .id()
                                    .equals(selected),
                            "The selected block must survive navigation");
                    check(
                            lists(blocks).get(0).scrollAmount() == scroll[0]
                                    && lists(blocks).get(1).scrollAmount() == scroll[1],
                            "Both encyclopedia panes must retain their scroll position");
                });
    }

    private static List<ContainerObjectSelectionList<?>> lists(Screen screen) {
        return screen.children().stream()
                .filter(ContainerObjectSelectionList.class::isInstance)
                .<ContainerObjectSelectionList<?>>map(
                        child -> (ContainerObjectSelectionList<?>) child)
                .toList();
    }

    private static ContainerObjectSelectionList<?> settingsList(Screen screen) {
        return lists(screen).stream()
                .filter(
                        list ->
                                list.children().stream()
                                        .anyMatch(SettingsRows.Row.class::isInstance))
                .findFirst()
                .orElseThrow();
    }
}
