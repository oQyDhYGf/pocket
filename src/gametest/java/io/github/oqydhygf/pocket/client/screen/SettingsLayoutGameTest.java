package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.client.PocketClient;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;

/** Regression coverage for expanding in place and keeping hover/control bounds within each row. */
@SuppressWarnings("UnstableApiUsage")
final class SettingsLayoutGameTest {
    static void verify(ClientGameTestContext context) {
        try {
            context.getInput().resizeWindow(1920, 1080);
            context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
            clickButton(context, "Ranges");
            clickButton(context, "▾ Blocks");
            context.runOnClient(
                    client -> {
                        var list = settingsList(client.gui.screen());
                        Button heading = heading(client.gui.screen(), "▸ Breeze");
                        list.setScrollAmount(
                                list.scrollAmount() + heading.getY() - list.getY() - 60);
                    });
            context.waitTick();
            int before =
                    context.computeOnClient(
                            client -> heading(client.gui.screen(), "▸ Breeze").getY());
            clickButton(context, "▸ Breeze");
            context.runOnClient(
                    client -> {
                        check(
                                heading(client.gui.screen(), "▾ Breeze").getY() == before,
                                "Expanding must keep the clicked heading in place");
                        var row = settingRow(client.gui.screen(), "ranges.entities.breeze.nearby");
                        check(
                                row.getY() >= heading(client.gui.screen(), "▾ Breeze").getBottom(),
                                "Expanded controls must appear below their heading");
                        checkRows(client.gui.screen());
                        checkLayout(client.gui.screen());
                    });
            hover(context, "ranges.entities.breeze.nearby");
            context.takeScreenshot("pocket-settings-row-hover-wide");
            clickButton(context, "▾ Breeze");
            context.runOnClient(
                    client ->
                            check(
                                    heading(client.gui.screen(), "▸ Breeze").getY() == before,
                                    "Collapsing without reaching the end of the list must preserve the heading position"));
            clickButton(context, "▸ Breeze");
            context.getInput().resizeWindow(640, 480);
            context.runOnClient(
                    client -> {
                        search(client.gui.screen()).setValue("Breeze");
                        checkRows(client.gui.screen());
                        checkLayout(client.gui.screen());
                    });
            hover(context, "ranges.entities.breeze.nearby");
            context.takeScreenshot("pocket-settings-row-hover-minimum");
        } finally {
            context.setScreen(() -> null);
            context.getInput().resizeWindow(1280, 720);
        }
    }

    private static ContainerObjectSelectionList<?> settingsList(Screen screen) {
        return (ContainerObjectSelectionList<?>)
                screen.children().stream()
                        .filter(ContainerObjectSelectionList.class::isInstance)
                        .filter(
                                child ->
                                        ((ContainerObjectSelectionList<?>) child)
                                                .children().stream()
                                                        .anyMatch(
                                                                SettingsRows.Row.class::isInstance))
                        .findFirst()
                        .orElseThrow();
    }

    private static SettingsRows.Row settingRow(Screen screen, String key) {
        return settingsList(screen).children().stream()
                .map(SettingsRows.Row.class::cast)
                .filter(row -> key.equals(row.focusKey()))
                .findFirst()
                .orElseThrow();
    }

    private static Button heading(Screen screen, String label) {
        return (Button)
                controls(screen).stream()
                        .filter(Button.class::isInstance)
                        .filter(widget -> widget.getMessage().getString().equals(label))
                        .findFirst()
                        .orElseThrow();
    }

    private static void checkRows(Screen screen) {
        var rows = settingsList(screen).children();
        for (var row : rows)
            row.visitWidgets(
                    widget ->
                            check(
                                    widget.getX() >= row.getX()
                                            && widget.getRight() <= row.getX() + row.getWidth()
                                            && widget.getY() >= row.getY()
                                            && widget.getBottom() <= row.getY() + row.getHeight(),
                                    "Nested controls must fit inside their own hover row: "
                                            + widget.getMessage().getString()));
        for (int i = 1; i < rows.size(); i++)
            check(
                    rows.get(i - 1).getY() + rows.get(i - 1).getHeight() <= rows.get(i).getY(),
                    "Settings and headings must have separate hit areas");
    }

    private static void hover(ClientGameTestContext context, String key) {
        double[] point =
                context.computeOnClient(
                        client -> {
                            var row = settingRow(client.gui.screen(), key);
                            var window = client.getWindow();
                            return new double[] {
                                (row.getX() + 10.0)
                                        * window.getScreenWidth()
                                        / window.getGuiScaledWidth(),
                                (row.getY() + row.getHeight() - 2.0)
                                        * window.getScreenHeight()
                                        / window.getGuiScaledHeight()
                            };
                        });
        context.getInput().setCursorPos(point[0], point[1]);
        context.waitTick();
    }
}
