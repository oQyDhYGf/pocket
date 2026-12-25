package io.github.oqydhygf.pocket.client.gametest;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.text.UiText;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.ScreenNarrationCollector;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.FormattedBidiReorder;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

/** Fixtures and UI interactions shared by independently runnable client suites. */
@SuppressWarnings("UnstableApiUsage")
public final class GameTestSupport {
    private GameTestSupport() {}

    /**
     * Waits until the integrated server runs unpaused, as it must before its world is closed.
     * Closing blocks the client until the server runs a task, and under the test framework a server
     * reaches its tasks mid-tick only when it pauses and saves as the player leaves. One already
     * paused never does, and the run hangs.
     */
    public static void waitUntilUnpaused(ClientGameTestContext context) {
        context.waitFor(
                client ->
                        client.getSingleplayerServer() == null
                                || !client.getSingleplayerServer().isPaused());
    }

    public static void withTranslations(Map<String, String> englishOverrides, Runnable action) {
        withTranslations(englishOverrides, false, action);
    }

    public static void withTranslations(
            Map<String, String> englishOverrides, boolean rightToLeft, Runnable action) {
        var original = Language.getInstance();
        var translated = new HashMap<String, String>();
        englishOverrides.forEach((english, value) -> translated.put(UiText.key(english), value));
        Language.inject(
                new Language() {
                    @Override
                    public String getOrDefault(String key, String fallback) {
                        return translated.getOrDefault(key, original.getOrDefault(key, fallback));
                    }

                    @Override
                    public boolean has(String key) {
                        return translated.containsKey(key) || original.has(key);
                    }

                    @Override
                    public boolean isDefaultRightToLeft() {
                        return rightToLeft || original.isDefaultRightToLeft();
                    }

                    @Override
                    public FormattedCharSequence getVisualOrder(FormattedText text) {
                        return rightToLeft
                                ? FormattedBidiReorder.reorder(text, true)
                                : original.getVisualOrder(text);
                    }
                });
        try {
            action.run();
        } finally {
            Language.inject(original);
        }
    }

    public static TestSingleplayerContext createWorld(ClientGameTestContext context) {
        TestSingleplayerContext game = context.worldBuilder().create();
        game.getConnection().waitForChunksDownload();
        game.getServer().runCommand("gamemode creative @a");
        return game;
    }

    public static void deleteScans(Minecraft client) {
        PocketClient.scans()
                .savedScans(client)
                .forEach(scan -> PocketClient.scans().delete(client, scan.id()));
    }

    public static void deleteScans(ClientGameTestContext context) {
        context.waitFor(client -> PocketClient.scans().available(client), 300);
        context.runOnClient(GameTestSupport::deleteScans);
    }

    public static void prepareGround(TestSingleplayerContext game) {
        game.getServer().runCommand("fill -8 4 -4 12 4 16 minecraft:stone");
        game.getServer().runCommand("tp @a 0 5 0 0 0");
        game.getConnection().waitForClientboundPackets();
    }

    public static Setting<?> setting(String key) {
        return PocketClient.settings().store.settings().stream()
                .filter(setting -> setting.key().equals(key))
                .findFirst()
                .orElseThrow();
    }

    public static void setToggle(ClientGameTestContext context, String key, boolean enabled) {
        context.runOnClient(client -> setting(key).edit(Boolean.toString(enabled)));
    }

    /** Sends a command as the player, without its slash. */
    public static void command(ClientGameTestContext context, String command) {
        context.runOnClient(client -> client.player.connection.sendCommand(command));
    }

    /** Waits for the running scans to finish. */
    public static void done(ClientGameTestContext context) {
        context.waitFor(client -> !PocketClient.scans().busy(), 300);
    }

    public static Path tempDirectory(String prefix) {
        try {
            return Files.createTempDirectory(prefix);
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
    }

    public static void deleteTree(Path directory) {
        try (var paths = Files.walk(directory)) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                Files.deleteIfExists(path);
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
    }

    /** A GUI position in window pixels, as the mouse takes it. */
    public static double[] windowPoint(Minecraft client, double x, double y) {
        var window = client.getWindow();
        return new double[] {
            x * window.getScreenWidth() / window.getGuiScaledWidth(),
            y * window.getScreenHeight() / window.getGuiScaledHeight()
        };
    }

    /** Clicks a position from {@link #windowPoint}, then moves the mouse out of the way. */
    public static void click(ClientGameTestContext context, double[] point) {
        context.getInput().setCursorPos(point[0], point[1]);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTick();
        context.getInput().setCursorPos(0, 0);
    }

    public static String narrationText(AbstractWidget widget) {
        var collector = new ScreenNarrationCollector();
        collector.update(widget::updateNarration);
        return collector.collectNarrationText(false);
    }

    /** Turns faces on or off for every range color, each of which has its own switch. */
    public static void setRangeFaces(boolean enabled) {
        PocketClient.settings().store.settings().stream()
                .filter(
                        setting ->
                                setting.category().equals("Ranges")
                                        && setting.key().endsWith(".faces"))
                .forEach(setting -> setting.edit(Boolean.toString(enabled)));
    }

    public static List<AbstractWidget> controls(Screen screen) {
        List<AbstractWidget> widgets = new ArrayList<>();
        for (var child : screen.children()) {
            if (child instanceof ContainerObjectSelectionList<?> list) {
                list.children().forEach(entry -> entry.visitWidgets(widgets::add));
            }
        }
        return widgets;
    }

    public static boolean hasControl(Screen screen, String label) {
        return controls(screen).stream()
                .anyMatch(widget -> widget.getMessage().getString().equals(label));
    }

    /** One of the screen's own buttons, not one inside a list. */
    public static Button button(Screen screen, String label) {
        return screen.children().stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .filter(button -> button.getMessage().getString().equals(label))
                .findFirst()
                .orElseThrow();
    }

    /**
     * Shows a section of the encyclopedia details: its tab, or the section menu that stands in for
     * tabs too wide to fit.
     */
    public static void jumpToSection(ClientGameTestContext context, String title) {
        double[] menu =
                context.computeOnClient(
                        client -> {
                            if (!(client.gui.screen()
                                            instanceof
                                            io.github.oqydhygf.pocket.client.screen
                                                                    .EncyclopediaScreen<
                                                            ?>
                                                    screen)
                                    || screen.sectionMenu() == null) return null;
                            var button = screen.sectionMenu();
                            return windowPoint(client, button.getX() + 10.0, button.getY() + 9.0);
                        });
        if (menu == null) {
            context.clickScreenButton(title);
            return;
        }
        var encyclopedia = context.computeOnClient(client -> client.gui.screen().getClass());
        context.getInput().setCursorPos(menu[0], menu[1]);
        context.getInput().pressMouse(org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitForScreen(io.github.oqydhygf.pocket.client.screen.CategoryDropdownScreen.class);
        clickButton(context, title);
        context.waitForScreen(encyclopedia);
    }

    public static void clickButton(ClientGameTestContext context, String label) {
        clickButton(context, label, 0);
    }

    /** Clicks the {@code index}-th list button with this label, counting from zero. */
    public static void clickButton(ClientGameTestContext context, String label, int index) {
        // Exercise nested list controls through the real mouse event path.
        context.runOnClient(
                client -> {
                    int seen = 0;
                    for (var child : client.gui.screen().children()) {
                        if (!(child instanceof ContainerObjectSelectionList<?> list)) continue;
                        for (var entry : list.children()) {
                            for (var widget : entry.children()) {
                                if (!(widget instanceof Button button)
                                        || !button.getMessage().getString().equals(label)) continue;
                                if (seen++ < index) continue;
                                if (button.getBottom() > list.getBottom()) {
                                    list.setScrollAmount(
                                            list.scrollAmount()
                                                    + button.getBottom()
                                                    - list.getBottom()
                                                    + 2);
                                } else if (button.getY() < list.getY()) {
                                    list.setScrollAmount(
                                            list.scrollAmount() + button.getY() - list.getY() - 2);
                                }
                                // The click below chooses the first matching button too.
                                return;
                            }
                        }
                    }
                });
        context.waitTick();
        double[] point =
                context.computeOnClient(
                        client -> {
                            Button button =
                                    controls(client.gui.screen()).stream()
                                            .filter(Button.class::isInstance)
                                            .map(Button.class::cast)
                                            .filter(
                                                    widget ->
                                                            widget.getMessage()
                                                                    .getString()
                                                                    .equals(label))
                                            .skip(index)
                                            .findFirst()
                                            .orElseThrow(
                                                    () ->
                                                            new AssertionError(
                                                                    "No button labeled " + label));
                            return windowPoint(
                                    client,
                                    button.getX() + button.getWidth() / 2.0,
                                    button.getY() + button.getHeight() / 2.0);
                        });
        click(context, point);
    }

    /**
     * Clicks a screen's own button by label, skipping the tab bar shared by every tool (its
     * Entities tab and the give & summon Entities switch share a label).
     */
    public static void clickBelowTabs(ClientGameTestContext context, String label) {
        double[] point =
                context.computeOnClient(
                        client -> {
                            Button button =
                                    client.gui.screen().children().stream()
                                            .filter(Button.class::isInstance)
                                            .map(Button.class::cast)
                                            .filter(
                                                    widget ->
                                                            widget.visible
                                                                    && widget.getY() >= 26
                                                                    && widget.getMessage()
                                                                            .getString()
                                                                            .equals(label))
                                            .findFirst()
                                            .orElseThrow(
                                                    () ->
                                                            new AssertionError(
                                                                    "No button labeled " + label));
                            return windowPoint(
                                    client,
                                    button.getX() + button.getWidth() / 2.0,
                                    button.getY() + button.getHeight() / 2.0);
                        });
        click(context, point);
    }

    public static void checkLayout(Screen screen) {
        List<AbstractWidget> widgets =
                screen.children().stream()
                        .filter(AbstractWidget.class::isInstance)
                        .map(AbstractWidget.class::cast)
                        .filter(widget -> widget.visible)
                        .toList();
        for (int i = 0; i < widgets.size(); i++) {
            AbstractWidget first = widgets.get(i);
            check(
                    first.getX() >= 0
                            && first.getY() >= 0
                            && first.getRight() <= screen.width
                            && first.getBottom() <= screen.height,
                    "Visible controls must fit the screen: " + first.getMessage().getString());
            for (int j = i + 1; j < widgets.size(); j++) {
                AbstractWidget second = widgets.get(j);
                // Segments of one control share a 1-pixel edge; anything more is an overlap.
                int across =
                        Math.min(first.getRight(), second.getRight())
                                - Math.max(first.getX(), second.getX());
                int down =
                        Math.min(first.getBottom(), second.getBottom())
                                - Math.max(first.getY(), second.getY());
                check(
                        across <= 1 || down <= 1,
                        "Controls must not overlap: "
                                + first.getMessage().getString()
                                + " / "
                                + second.getMessage().getString());
            }
        }
    }

    public static EditBox search(Screen screen) {
        return (EditBox)
                screen.children().stream()
                        .filter(EditBox.class::isInstance)
                        .findFirst()
                        .orElseThrow();
    }

    public static EditBox field(Screen screen, String label) {
        return controls(screen).stream()
                .filter(EditBox.class::isInstance)
                .map(EditBox.class::cast)
                .filter(edit -> edit.getMessage().getString().equals(label))
                .findFirst()
                .orElseThrow();
    }

    public static EditBox topField(Screen screen, String label) {
        return screen.children().stream()
                .filter(EditBox.class::isInstance)
                .map(EditBox.class::cast)
                .filter(edit -> edit.getMessage().getString().equals(label))
                .findFirst()
                .orElseThrow();
    }

    /**
     * Shows the current screen as on a 1920×1080 fullscreen window at GUI scale 3 and 4, checks its
     * layout and takes a screenshot of each, then restores the default test window.
     */
    public static void fullscreenShots(ClientGameTestContext context, String name) {
        context.getInput().resizeWindow(1920, 1080);
        for (int scale : new int[] {3, 4}) {
            context.runOnClient(
                    client -> {
                        client.options.guiScale().set(scale);
                        client.resizeGui();
                    });
            context.waitTick();
            context.runOnClient(client -> checkLayout(client.gui.screen()));
            context.takeScreenshot(name + "-1080p-gui" + scale);
        }
        context.runOnClient(
                client -> {
                    client.options.guiScale().set(0);
                    client.resizeGui();
                });
        context.getInput().resizeWindow(1280, 720);
        context.waitTick();
    }

    public static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
