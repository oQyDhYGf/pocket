package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.config.Setting;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.NarratorStatus;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.narration.ScreenNarrationCollector;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import org.lwjgl.glfw.GLFW;

/** Verifies visible controls, tooltips, validation feedback, narration, and readable properties. */
final class AccessibilityGameTest {
    static void verify(ClientGameTestContext context) {
        for (int[] size : new int[][] {{1280, 720}, {640, 480}}) {
            context.getInput().resizeWindow(size[0], size[1]);
            context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
            context.waitTick();
            context.runOnClient(
                    client -> {
                        var screen = client.gui.screen();
                        var range = field(screen, "Projectile interaction range");
                        var list =
                                (ContainerObjectSelectionList<?>)
                                        screen.children().stream()
                                                .filter(
                                                        child ->
                                                                child
                                                                                instanceof
                                                                                ContainerObjectSelectionList<
                                                                                                ?>
                                                                                        container
                                                                        && container
                                                                                .children()
                                                                                .stream()
                                                                                .anyMatch(
                                                                                        row ->
                                                                                                row.children()
                                                                                                        .contains(
                                                                                                                range)))
                                                .findFirst()
                                                .orElseThrow();
                        check(
                                range.getY() >= list.getY()
                                        && range.getBottom() <= list.getBottom(),
                                "Both projectile controls must be visible without scrolling");
                        String tooltip = narrationText(range);
                        check(
                                tooltip.contains(
                                                "How far from your eyes your crosshair can target projectiles.")
                                        && tooltip.contains("Cannot exceed your normal reach.")
                                        && tooltip.contains("Allowed: 0 to 64 blocks"),
                                "Settings tooltips must retain the full explanation and bounds");
                        checkLayout(screen);
                        var scope =
                                (AbstractWidget)
                                        screen.children().stream()
                                                .filter(
                                                        child ->
                                                                child
                                                                                instanceof
                                                                                net.minecraft.client
                                                                                                .gui
                                                                                                .components
                                                                                                .Button
                                                                                        button
                                                                        && button.getMessage()
                                                                                .getString()
                                                                                .equals("This tab"))
                                                .findFirst()
                                                .orElseThrow();
                        check(
                                narrationText(scope).contains("Search scope: this category"),
                                "Scope narration must describe the current state");
                    });
            context.takeScreenshot("audit-settings-" + size[0]);
        }
        var color = Setting.color("audit.color", "Audit", "Audit color", "", 0xFF123456);
        context.setScreen(() -> new ColorPickerScreen(null, color));
        context.runOnClient(
                client -> {
                    var red = topField(client.gui.screen(), "Red");
                    red.setValue("999");
                    check(
                            narrationText(red).contains("Red channel: 0–255"),
                            "Invalid color must retain its tooltip");
                    check(color.get() == 0xFF123456, "Invalid color must retain the applied value");
                    checkFeedback(client.gui.screen(), "Red: enter 0–255. Using 18.");
                    checkLayout(client.gui.screen());
                });
        context.takeScreenshot("audit-color-validation");
        for (int[] size : new int[][] {{1280, 720}, {640, 480}}) {
            context.getInput().resizeWindow(size[0], size[1]);
            context.runOnClient(
                    client -> {
                        check(
                                topField(client.gui.screen(), "Red").getValue().equals("999"),
                                "Resizing must preserve invalid channel drafts");
                        check(
                                color.get() == 0xFF123456,
                                "Restoring a draft must not change the color");
                        checkFeedback(client.gui.screen(), "Red: enter 0–255. Using 18.");
                    });
        }
        context.runOnClient(
                client -> {
                    topField(client.gui.screen(), "Hex color").setValue("#GGGGGG");
                    checkFeedback(client.gui.screen(), "Use #RRGGBB or #RRGGBBAA.");
                });
        context.takeScreenshot("audit-hex-validation");
        for (int[] size : new int[][] {{1280, 720}, {640, 480}}) {
            context.getInput().resizeWindow(size[0], size[1]);
            context.runOnClient(
                    client -> {
                        check(
                                topField(client.gui.screen(), "Hex color")
                                        .getValue()
                                        .equals("#GGGGGG"),
                                "Resizing must preserve invalid hex drafts");
                        check(
                                topField(client.gui.screen(), "Red").getValue().equals("999"),
                                "Restoring an invalid hex draft must retain the invalid channel too");
                        check(
                                color.get() == 0xFF123456,
                                "Invalid drafts must keep the last valid color");
                        checkFeedback(client.gui.screen(), "Using");
                        checkLayout(client.gui.screen());
                    });
        }

        context.setScreen(() -> new BlockEncyclopediaScreen(null));
        context.runOnClient(client -> search(client.gui.screen()).setValue("honey_block"));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        checkSortNarration(context, "▴", "Sort ascending");
        context.clickScreenButton("▴");
        checkSortNarration(context, "▾", "Sort descending");
        context.clickScreenButton("▾");
        context.clickScreenButton("Filters (0)");
        context.runOnClient(
                client -> {
                    search(client.gui.screen()).setValue("Hardness");
                    field(client.gui.screen(), "Hardness minimum").setValue("2");
                    var maximum = field(client.gui.screen(), "Hardness maximum");
                    maximum.setValue("1");
                    check(
                            narrationText(maximum).contains("Inclusive maximum; blank means any."),
                            "Invalid bound must retain its tooltip");
                    checkFeedback(client.gui.screen(), "Minimum must be ≤ maximum.");
                    checkLayout(client.gui.screen());
                });
        context.takeScreenshot("audit-filter-validation");
        context.clickScreenButton("All");
        context.waitForScreen(CategoryDropdownScreen.class);
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitForScreen(BlockFilterScreen.class);
        checkFilterDraft(context);
        context.getInput().resizeWindow(1280, 720);
        checkFilterDraft(context);
        context.getInput().resizeWindow(640, 480);
        checkFilterDraft(context);
        context.runOnClient(client -> search(client.gui.screen()).setValue("Light"));
        context.runOnClient(client -> search(client.gui.screen()).setValue("Hardness"));
        checkFilterDraft(context);
        context.runOnClient(
                client -> {
                    field(client.gui.screen(), "Hardness maximum").setValue("4");
                    check(
                            client.gui.screen().children().stream()
                                    .noneMatch(
                                            child ->
                                                    child instanceof ReadableText reading
                                                            && reading.visible),
                            "Correcting the bound must dismiss validation feedback");
                    field(client.gui.screen(), "Hardness maximum").setValue("NaN");
                    checkFeedback(client.gui.screen(), "Enter a finite number.");
                    checkFeedback(client.gui.screen(), "Using min 2, max 4.");
                    field(client.gui.screen(), "Hardness minimum").setValue("3");
                    checkFeedback(client.gui.screen(), "Using min 3, max 4.");
                });
        context.clickScreenButton("Clear all");
        context.clickScreenButton("Done");
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.clickScreenButton("Properties");
        context.runOnClient(
                client -> {
                    var screen = client.gui.screen();
                    checkLayout(screen);
                    var list =
                            (PocketList)
                                    screen.children().stream()
                                            .filter(
                                                    child ->
                                                            child instanceof PocketList candidate
                                                                    && candidate.visible)
                                            .findFirst()
                                            .orElseThrow();
                    var row =
                            list.children().stream()
                                    .filter(
                                            entry ->
                                                    entry.children().stream()
                                                            .anyMatch(
                                                                    child ->
                                                                            child
                                                                                            instanceof
                                                                                            ReadableText
                                                                                                    reading
                                                                                    && reading.getMessage()
                                                                                            .getString()
                                                                                            .contains(
                                                                                                    "Piston reaction")))
                                    .findFirst()
                                    .orElseThrow();
                    screen.setFocused(list);
                    list.setFocused(row);
                    row.setFocused(row.children().getFirst());
                    var reading = (AbstractWidget) row.children().getFirst();
                    var collector = new ScreenNarrationCollector();
                    collector.update(reading::updateNarration);
                    String narration = collector.collectNarrationText(false);
                    check(
                            narration.contains("Piston reaction")
                                    && narration.contains("normal")
                                    && narration.contains("piston rules"),
                            "Property narration must include its name, value and explanation");
                    check(
                            list.getWidth() >= screen.width - 40,
                            "Compact details must use the full pane width");
                });
        context.takeScreenshot("audit-compact-properties");
        context.runOnClient(
                client -> {
                    var list = (PocketList) client.gui.screen().getFocused();
                    var reading = (ReadableText) list.getFocused().getFocused();
                    check(
                            reading.nextFocusPath(
                                            new net.minecraft.client.gui.navigation
                                                    .FocusNavigationEvent.TabNavigation(true))
                                    == null,
                            "Plain text must not be a Tab stop while the narrator is off");
                    check(
                            !reading.mouseClicked(
                                    new MouseButtonEvent(
                                            reading.getX() + 2,
                                            reading.getY() + 2,
                                            new MouseButtonInfo(GLFW.GLFW_MOUSE_BUTTON_LEFT, 0)),
                                    false),
                            "Clicking plain text must not select it");
                    client.options.narrator().set(NarratorStatus.SYSTEM);
                });
        context.getInput().pressKey(GLFW.GLFW_KEY_TAB);
        context.runOnClient(
                client -> {
                    var list = (PocketList) client.gui.screen().getFocused();
                    check(
                            ((AbstractWidget) list.getFocused().getFocused())
                                    .getMessage()
                                    .getString()
                                    .contains("Spawnable"),
                            "With the narrator on, Tab must advance between readable properties");
                    client.options.narrator().set(NarratorStatus.OFF);
                });
        context.clickScreenButton("Shape");
        context.runOnClient(
                client -> {
                    checkLayout(client.gui.screen());
                    var list =
                            (PocketList)
                                    client.gui.screen().children().stream()
                                            .filter(
                                                    child ->
                                                            child instanceof PocketList candidate
                                                                    && candidate.visible)
                                            .findFirst()
                                            .orElseThrow();
                    check(
                            list.getHeight() >= 110,
                            "Compact shape preview must have enough vertical space");
                });
        context.takeScreenshot("audit-compact-shape");
        context.clickScreenButton("List");
        context.runOnClient(
                client -> {
                    check(
                            search(client.gui.screen()).visible
                                    && search(client.gui.screen()).getWidth() >= 250,
                            "Returning to the catalog must restore the full-width search");
                    check(
                            search(client.gui.screen()).getValue().equals("honey_block"),
                            "View switching must preserve the search");
                    checkLayout(client.gui.screen());
                });
        context.takeScreenshot("audit-compact-catalog");
        clickButton(context, "Honey Block");
        context.runOnClient(
                client -> {
                    check(
                            !search(client.gui.screen()).visible,
                            "Selecting a compact catalog entry must open its details");
                    check(
                            client.gui.screen().getFocused() instanceof AbstractWidget widget
                                    && widget.visible,
                            "Keyboard focus must move out of the hidden catalog after selection");
                });
        for (int windowWidth : new int[] {840, 838, 1280, 640}) {
            context.getInput().resizeWindow(windowWidth, windowWidth == 640 ? 480 : 720);
            context.runOnClient(
                    client -> {
                        var screen = (BlockEncyclopediaScreen) client.gui.screen();
                        checkLayout(screen);
                        check(
                                search(screen).getValue().equals("honey_block")
                                        && screen.selectedBlock()
                                                .entry()
                                                .id()
                                                .equals("minecraft:honey_block"),
                                "Resizing between compact and wide views must preserve search and selection");
                        long panes =
                                screen.children().stream()
                                        .filter(
                                                child ->
                                                        child instanceof PocketList list
                                                                && list.visible)
                                        .count();
                        check(
                                panes == (screen.width >= 420 ? 2 : 1),
                                "Resizing must show both wide panes or the selected compact pane");
                    });
        }
        context.setScreen(() -> null);
        context.getInput().resizeWindow(1280, 720);
    }

    private static String narrationText(AbstractWidget widget) {
        var collector = new ScreenNarrationCollector();
        collector.update(widget::updateNarration);
        return collector.collectNarrationText(false);
    }

    private static void checkFilterDraft(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    check(
                            field(client.gui.screen(), "Hardness maximum").getValue().equals("1"),
                            "Dropdown cancellation, resize and search must preserve invalid filter drafts");
                    checkFeedback(client.gui.screen(), "Minimum must be ≤ maximum.");
                    checkFeedback(client.gui.screen(), "Using min 2, max Any.");
                    checkLayout(client.gui.screen());
                });
    }

    private static void checkSortNarration(
            ClientGameTestContext context, String symbol, String text) {
        context.runOnClient(
                client -> {
                    var sort =
                            (AbstractWidget)
                                    client.gui.screen().children().stream()
                                            .filter(
                                                    child ->
                                                            child
                                                                            instanceof
                                                                            net.minecraft.client.gui
                                                                                            .components
                                                                                            .Button
                                                                                    button
                                                                    && button.getMessage()
                                                                            .getString()
                                                                            .equals(symbol))
                                            .findFirst()
                                            .orElseThrow();
                    check(
                            narrationText(sort).contains(text),
                            "Sort narration must announce its direction");
                });
    }

    private static void checkFeedback(Screen screen, String text) {
        check(
                screen.children().stream()
                        .anyMatch(
                                child ->
                                        child instanceof ReadableText reading
                                                && reading.visible
                                                && reading.getMessage().getString().contains(text)),
                "Validation must explain the error and the retained value: " + text);
    }
}
