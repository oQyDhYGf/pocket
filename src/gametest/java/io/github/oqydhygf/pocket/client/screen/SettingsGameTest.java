package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.checkLayout;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.clickButton;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.controls;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.createWorld;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.field;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.fullscreenShots;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.search;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.topField;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.waitUntilUnpaused;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.ScreenNarrationCollector;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

@SuppressWarnings("UnstableApiUsage")
public final class SettingsGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        TranslationGameTest.run(context);
        AccessibilityGameTest.verify(context);
        SettingsInteractionGameTest.verify(context);
        DropdownGameTest.verify(context);
        SettingsLayoutGameTest.verify(context);
        NavigationAndLocaleGameTest.verify(context);
        SettingsOwnershipGameTest.verify(context);
        testMenu(context);
        testFailedSave(context);
        try (TestSingleplayerContext game = createWorld(context)) {
            context.setScreen(() -> new PauseScreen(true));
            context.runOnClient(
                    client ->
                            check(
                                    client.gui.screen().children().stream()
                                            .filter(Button.class::isInstance)
                                            .map(Button.class::cast)
                                            .noneMatch(
                                                    button ->
                                                            button.getMessage()
                                                                    .getString()
                                                                    .equals("Pocket")),
                                    "The pause menu must not contain a Pocket button"));
            context.setScreen(
                    () -> new OptionsScreen(null, Minecraft.getInstance().options, false));
            context.runOnClient(
                    client ->
                            check(
                                    client.gui.screen().children().stream()
                                            .filter(Button.class::isInstance)
                                            .map(Button.class::cast)
                                            .noneMatch(
                                                    button ->
                                                            button.getMessage()
                                                                    .getString()
                                                                    .equals("Pocket")),
                                    "The vanilla settings menu must not contain a Pocket button"));
            context.setScreen(() -> null);
            SettingsMemoryGameTest.verify(context);
            waitUntilUnpaused(context);
        }
    }

    private static void testFailedSave(ClientGameTestContext context) {
        Path directory;
        try {
            directory = Files.createTempDirectory("pocket-settings-failure");
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
        var blocked = directory.resolve("blocked");
        try {
            Files.writeString(blocked, "blocked parent");
            var settings =
                    new PocketSettings(
                            new ConfigStore(blocked.resolve("settings.json"), message -> {}));
            context.setScreen(() -> new PocketSettingsScreen(null, settings));
            context.clickScreenButton("Done");
            context.waitForScreen(PocketSettingsScreen.class);
            checkSaveFeedback(context);
            context.takeScreenshot("pocket-settings-save-failure");
            context.getInput().resizeWindow(640, 480);
            checkSaveFeedback(context);
            context.takeScreenshot("pocket-settings-save-failure-minimum");
            context.clickScreenButton("Close anyway");
            context.runOnClient(
                    client ->
                            check(
                                    !(client.gui.screen() instanceof PocketSettingsScreen),
                                    "Failed saves must allow returning to the game"));
            // Leaving from another tab (as closing the map does) reports the failure the same way.
            PocketSettingsScreen hub =
                    context.computeOnClient(client -> new PocketSettingsScreen(null, settings));
            context.setScreen(() -> hub);
            context.setScreen(
                    () -> new InfoPopupScreen(hub, Component.literal("Tab"), Component.empty()));
            context.runOnClient(client -> hub.exit());
            context.waitTicks(2);
            context.runOnClient(
                    client -> {
                        check(
                                client.gui.screen() == hub,
                                "A failed save from a tab must return to the settings tab");
                        check(
                                client.gui.screen().children().stream()
                                        .filter(Button.class::isInstance)
                                        .map(Button.class::cast)
                                        .anyMatch(
                                                button ->
                                                        button.visible
                                                                && button.getMessage()
                                                                        .getString()
                                                                        .equals("Close anyway")),
                                "A failed save from a tab must offer Close anyway");
                    });
            checkSaveFeedback(context);
            context.clickScreenButton("Close anyway");
            context.setScreen(() -> new PocketSettingsScreen(null, settings));
            context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
            context.waitTicks(2);
            context.runOnClient(
                    client ->
                            check(
                                    client.gui.screen().children().stream()
                                            .filter(Button.class::isInstance)
                                            .map(Button.class::cast)
                                            .anyMatch(
                                                    button ->
                                                            button.getMessage()
                                                                    .getString()
                                                                    .equals("Retry")),
                                    "Escape must expose retry after a failed save"));
            Files.delete(blocked);
            context.clickScreenButton("Retry");
            context.runOnClient(
                    client ->
                            check(
                                    !(client.gui.screen() instanceof PocketSettingsScreen),
                                    "Retry must close after saving succeeds"));
            check(
                    Files.isRegularFile(blocked.resolve("settings.json")),
                    "Retry must persist the settings");
        } catch (IOException exception) {
            throw new AssertionError(exception);
        } finally {
            context.setScreen(() -> null);
            context.getInput().resizeWindow(1280, 720);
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

    private static void checkSaveFeedback(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var screen = client.gui.screen();
                    checkLayout(screen);
                    var feedback =
                            (ReadableText)
                                    screen.children().stream()
                                            .filter(
                                                    child ->
                                                            child instanceof ReadableText text
                                                                    && !(child
                                                                            instanceof
                                                                            ServerModStatus)
                                                                    && text.visible)
                                            .findFirst()
                                            .orElseThrow();
                    var narration = new ScreenNarrationCollector();
                    narration.update(feedback::updateNarration);
                    check(
                            narration
                                    .collectNarrationText(false)
                                    .contains("Settings could not be saved: "),
                            "Save failures must provide a focusable explanation for narration");
                    check(
                            screen.getFocused() == feedback,
                            "Save failure focus must survive resizing");
                });
    }

    private static void testMenu(ClientGameTestContext context) {
        context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
        context.waitTicks(3);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-settings");
        fullscreenShots(context, "pocket-settings");
        clickButton(context, "Off");
        context.runOnClient(
                client -> {
                    Button on =
                            controls(client.gui.screen()).stream()
                                    .filter(Button.class::isInstance)
                                    .map(Button.class::cast)
                                    .filter(button -> button.getMessage().getString().equals("On"))
                                    .findFirst()
                                    .orElseThrow();
                    check(
                            on.getMessage().getStyle().getColor().getValue()
                                    == (PocketStyle.GREEN & 0xFFFFFF),
                            "ON must be green");
                });
        context.takeScreenshot("pocket-settings-on");
        clickButton(context, "On");
        context.runOnClient(
                client -> {
                    Button off =
                            controls(client.gui.screen()).stream()
                                    .filter(Button.class::isInstance)
                                    .map(Button.class::cast)
                                    .filter(button -> button.getMessage().getString().equals("Off"))
                                    .findFirst()
                                    .orElseThrow();
                    check(
                            off.getMessage().getStyle().getColor().getValue()
                                    == (PocketStyle.MUTED & 0xFFFFFF),
                            "OFF must use the readable light red");
                });
        testRangeSections(context);
        testMobRangeSections(context);
        testAdditionalRangeControls(context);
        testRangeThickness(context);
        clickButton(context, "Ranges");
        context.takeScreenshot("pocket-settings-item");
        context.runOnClient(
                client ->
                        check(
                                PocketClient.settings().itemMerging.category().equals("Ranges")
                                        && PocketClient.settings()
                                                .itemMerging
                                                .section()
                                                .equals("Entities"),
                                "Item merging must be in the entity section of the merged ranges category"));
        clickButton(context, "Item merging color");
        context.waitForScreen(ColorPickerScreen.class);
        context.runOnClient(
                client -> {
                    topField(client.gui.screen(), "Hex color").setValue("#123ABC");
                    check(
                            PocketClient.settings().itemMergeColor.get() == 0xFF123ABC,
                            "Hex colors must apply immediately");
                    topField(client.gui.screen(), "Hex color").setValue("#GGGGGG");
                    check(
                            PocketClient.settings().itemMergeColor.get() == 0xFF123ABC,
                            "Invalid hex must preserve the last valid color");
                    topField(client.gui.screen(), "Red").setValue("999");
                    check(
                            PocketClient.settings().itemMergeColor.get() == 0xFF123ABC,
                            "RGB channels must remain bounded");
                    topField(client.gui.screen(), "Red").setValue("34");
                    topField(client.gui.screen(), "Blue").setValue("255");
                    check(
                            PocketClient.settings().itemMergeColor.get() == 0xFF223AFF,
                            "RGB editing must preserve the other channels");
                    topField(client.gui.screen(), "Alpha").setValue("128");
                    check(
                            PocketClient.settings().itemMergeColor.get() == 0x80223AFF
                                    && topField(client.gui.screen(), "Hex color")
                                            .getValue()
                                            .equals("#223AFF80"),
                            "Alpha edits must apply immediately and synchronize RGBA hex");
                    for (String invalid : List.of("", "-1", "256", "NaN")) {
                        topField(client.gui.screen(), "Alpha").setValue(invalid);
                        check(
                                PocketClient.settings().itemMergeColor.get() == 0x80223AFF,
                                "Invalid alpha must preserve the last valid color");
                    }
                    topField(client.gui.screen(), "Alpha").setValue("0");
                    topField(client.gui.screen(), "Red").setValue("34");
                    check(
                            PocketClient.settings().itemMergeColor.get() == 0x00223AFF,
                            "RGB edits must preserve fully transparent alpha");
                    topField(client.gui.screen(), "Alpha").setValue("128");
                });
        context.clickScreenButton("Green");
        context.runOnClient(
                client ->
                        check(
                                PocketClient.settings().itemMergeColor.get() == 0x8055FF55,
                                "Palette colors must apply without resetting alpha"));
        context.clickScreenButton("Reset");
        context.runOnClient(
                client -> {
                    check(
                            PocketClient.settings().itemMergeColor.get() == 0xFFFFDB64,
                            "Color reset must restore the visualization default");
                    topField(client.gui.screen(), "Hex color").setValue("#81D4FA80");
                    check(
                            topField(client.gui.screen(), "Alpha").getValue().equals("128"),
                            "RGBA hex must synchronize the alpha input");
                });
        context.getInput().resizeWindow(640, 480);
        context.waitTicks(2);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-color-picker-minimum");
        context.getInput().resizeWindow(1280, 720);
        context.takeScreenshot("pocket-color-picker");
        fullscreenShots(context, "pocket-color-picker");
        context.clickScreenButton("Done");
        context.waitForScreen(PocketSettingsScreen.class);
        context.takeScreenshot("pocket-settings-colors");
        testExplosionControls(context);
        clickButton(context, "Entity data");
        context.runOnClient(client -> search(client.gui.screen()).setValue("  uuid   SHORT  "));
        clickButton(context, "Short: Off");
        context.runOnClient(
                client ->
                        check(
                                PocketClient.settings().shortUuid.get(),
                                "The UUID row must include a working Short toggle"));
        context.takeScreenshot("pocket-settings-uuid");
        context.getInput().resizeWindow(640, 480);
        context.runOnClient(client -> search(client.gui.screen()).setValue("Entity data labels"));
        context.waitTicks(2);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-settings-entity-colors-minimum");
        context.runOnClient(
                client -> {
                    for (var child : client.gui.screen().children())
                        if (child instanceof ContainerObjectSelectionList<?> list) {
                            for (var row : list.children())
                                row.visitWidgets(
                                        widget ->
                                                check(
                                                        widget.getX() >= list.getX()
                                                                && widget.getRight()
                                                                        <= list.getRight(),
                                                        "Inline options must fit within the settings list at minimum size"));
                        }
                });
        context.getInput().resizeWindow(1280, 720);
        clickButton(context, "Rendering");
        context.runOnClient(
                client -> {
                    search(client.gui.screen()).setValue("Sphere");
                    field(client.gui.screen(), "Sphere line density").setValue("10");
                    check(
                            PocketClient.settings().sphereLineDensity.get() == 10,
                            "The density control must update the sphere grid");
                    field(client.gui.screen(), "Sphere line density").setValue("17");
                    check(
                            PocketClient.settings().sphereLineDensity.get() == 10,
                            "Density must remain bounded");
                    field(client.gui.screen(), "Sphere line density").setValue("10");
                });
        context.takeScreenshot("pocket-settings-rendering");
        clickButton(context, "Ranges");
        context.runOnClient(
                client -> search(client.gui.screen()).setValue("Expanded search 4 below"));
        clickButton(context, "Off");
        context.runOnClient(
                client ->
                        check(
                                PocketClient.settings().expandedSearch.get(),
                                "Expanded search must toggle on"));
        context.takeScreenshot("pocket-settings-expanded-search");
        context.runOnClient(client -> search(client.gui.screen()).setValue("Sculk sensor ranges"));
        context.takeScreenshot("pocket-settings-sensor-ranges");
        clickButton(context, "Map");
        context.runOnClient(client -> search(client.gui.screen()).setValue(""));
        fullscreenShots(context, "pocket-settings-map-sync");
        context.runOnClient(client -> search(client.gui.screen()).setValue("2D map zoom"));
        context.takeScreenshot("pocket-settings-map-zoom");
        testZoomSlider(context);
        clickButton(context, "Ranges");
        context.runOnClient(
                client -> search(client.gui.screen()).setValue("Pressure plate search ranges"));
        clickButton(context, "Off");
        context.takeScreenshot("pocket-settings-pressure-plates");
        context.runOnClient(
                client -> search(client.gui.screen()).setValue("Detector rail search ranges"));
        clickButton(context, "Off");
        context.takeScreenshot("pocket-settings-detector-rails");
        clickButton(context, "Rendering");
        context.clickScreenButton("Reset tab");
        context.runOnClient(
                client -> {
                    check(
                            PocketClient.settings().sphereLineDensity.get() == 4,
                            "Reset tab must restore sphere density");
                    check(
                            PocketClient.settings().expandedSearch.get(),
                            "Reset tab must preserve other categories");
                });
        clickButton(context, "Projectiles");
        context.runOnClient(
                client -> {
                    PocketSettingsScreen screen = (PocketSettingsScreen) client.gui.screen();
                    EditBox search =
                            (EditBox)
                                    screen.children().stream()
                                            .filter(EditBox.class::isInstance)
                                            .findFirst()
                                            .orElseThrow();
                    search.setValue("Projectile interaction range");
                    EditBox range = field(screen, "Projectile interaction range");
                    range.setValue("0");
                    check(
                            PocketClient.settings().projectileRange.get() == 0,
                            "The menu must accept zero range");
                    range.setValue("NaN");
                    check(
                            PocketClient.settings().projectileRange.get() == 0,
                            "Invalid menu text must preserve the last valid value");
                });
        context.takeScreenshot("pocket-settings-validation");
        context.clickScreenButton("Done");
        context.runOnClient(
                client -> {
                    check(
                            !(client.gui.screen() instanceof PocketSettingsScreen),
                            "Done must close the menu");
                    PocketClient.settings().store.load();
                    check(
                            PocketClient.settings().projectileRange.get() == 0,
                            "The zero range must survive saving and reloading");
                    check(
                            PocketClient.settings().itemMergeColor.get() == 0x8081D4FA
                                    && PocketClient.settings().rangeLineThickness.get() == 3
                                    && PocketClient.settings().shortUuid.get(),
                            "Color alpha, range thickness, and the shortened UUID preference must survive saving and reloading");
                    check(
                            PocketClient.settings().explosionSourceHitboxColor.get() == 0xFFD46CFF
                                    && PocketClient.settings().explosionLineThickness.get() == 2
                                    && PocketClient.settings()
                                                    .explosionSourceHitboxLineThickness
                                                    .get()
                                            == 3,
                            "Source hitbox color and both line thicknesses must survive saving and reloading");
                });
    }

    private static void testExplosionControls(ClientGameTestContext context) {
        clickButton(context, "Explosions");
        context.runOnClient(
                client -> {
                    field(client.gui.screen(), "Sphere line thickness").setValue("2");
                    field(client.gui.screen(), "Source hitbox line thickness").setValue("3");
                    check(
                            PocketClient.settings().explosionLineThickness.get() == 2
                                    && PocketClient.settings()
                                                    .explosionSourceHitboxLineThickness
                                                    .get()
                                            == 3,
                            "Explosion sphere and source hitbox thickness inputs must edit independent values");
                    field(client.gui.screen(), "Sphere line thickness").setValue("2.5");
                    field(client.gui.screen(), "Source hitbox line thickness").setValue("NaN");
                    check(
                            PocketClient.settings().explosionLineThickness.get() == 2
                                    && PocketClient.settings()
                                                    .explosionSourceHitboxLineThickness
                                                    .get()
                                            == 3,
                            "Invalid thickness inputs must preserve the last valid values");
                    field(client.gui.screen(), "Sphere line thickness").setValue("2");
                    field(client.gui.screen(), "Source hitbox line thickness").setValue("3");
                });
        clickButton(context, "Source hitbox color");
        context.waitForScreen(ColorPickerScreen.class);
        context.runOnClient(
                client -> {
                    topField(client.gui.screen(), "Hex color").setValue("#D46CFF");
                    check(
                            PocketClient.settings().explosionSourceHitboxColor.get() == 0xFFD46CFF
                                    && PocketClient.settings().explosionColor.get() == 0xFFFFAA52,
                            "The source color picker must leave the sphere color unchanged");
                });
        context.takeScreenshot("pocket-source-hitbox-color");
        context.clickScreenButton("Done");
        context.waitForScreen(PocketSettingsScreen.class);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-settings-explosion-controls");
        context.clickScreenButton("Reset tab");
        context.runOnClient(
                client ->
                        check(
                                PocketClient.settings().explosionSourceHitboxColor.get()
                                                == 0xFFFFAA52
                                        && PocketClient.settings().explosionLineThickness.get() == 2
                                        && PocketClient.settings()
                                                        .explosionSourceHitboxLineThickness
                                                        .get()
                                                == 2,
                                "Reset tab must restore source color and both line widths"));
        context.runOnClient(
                client -> {
                    search(client.gui.screen()).setValue("line thickness");
                    field(client.gui.screen(), "Sphere line thickness").setValue("2");
                    field(client.gui.screen(), "Source hitbox line thickness").setValue("3");
                    PocketClient.settings().explosionSourceHitboxColor.edit("#D46CFF");
                });
        context.getInput().resizeWindow(640, 480);
        context.waitTicks(2);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-explosion-thickness-minimum");
        context.getInput().resizeWindow(1280, 720);
        context.runOnClient(client -> search(client.gui.screen()).setValue(""));
    }

    private static void testRangeSections(ClientGameTestContext context) {
        clickButton(context, "Ranges");
        context.runOnClient(
                client -> {
                    var settings = PocketClient.settings();
                    for (String key :
                            List.of(
                                    "blocks.hoppers",
                                    "blocks.pressurePlates",
                                    "blocks.detectorRails",
                                    "blocks.tripwire",
                                    "blocks.woodenButtons",
                                    "blocks.hopperMinecarts",
                                    "ranges.itemMerging")) {
                        var setting =
                                settings.store.settings().stream()
                                        .filter(value -> value.key().equals(key))
                                        .findFirst()
                                        .orElseThrow();
                        check(
                                setting.category().equals("Ranges")
                                        && setting.label().endsWith(" *"),
                                "Every search affected by expanded search must be marked in Ranges: "
                                        + key);
                        check(
                                setting.section()
                                        .equals(
                                                key.equals("blocks.hopperMinecarts")
                                                                || key.equals("ranges.itemMerging")
                                                        ? "Entities"
                                                        : "Blocks"),
                                "Block and entity ranges must have separate sections");
                    }
                    check(
                            settings.store.settings().stream()
                                    .filter(
                                            value ->
                                                    List.of(
                                                                    "blocks.sculkSensors",
                                                                    "blocks.sculkShriekers",
                                                                    "blocks.sculkCatalysts")
                                                            .contains(value.key()))
                                    .noneMatch(value -> value.label().endsWith(" *")),
                            "Sculk event listeners must not be marked as expanded searches");
                });
        clickButton(context, "▾ Entities");
        context.runOnClient(
                client ->
                        check(
                                controls(client.gui.screen()).stream()
                                        .noneMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                .getString()
                                                                .equals("Item merging color")),
                                "Collapsed sections must hide their controls"));
        clickButton(context, "Rendering");
        clickButton(context, "Ranges");
        context.runOnClient(
                client ->
                        check(
                                controls(client.gui.screen()).stream()
                                        .anyMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                .getString()
                                                                .equals("▸ Entities")),
                                "Section collapse must survive page navigation"));
        context.runOnClient(client -> search(client.gui.screen()).setValue("Item merging bounds"));
        context.runOnClient(
                client ->
                        check(
                                controls(client.gui.screen()).stream()
                                        .anyMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                .getString()
                                                                .equals("Item merging color")),
                                "Search must reveal matching controls inside collapsed sections"));
        context.runOnClient(client -> search(client.gui.screen()).setValue(""));
        clickButton(context, "▸ Entities");
        clickButton(context, "▾ Blocks");
        context.takeScreenshot("pocket-settings-collapsed-block-ranges");
        context.getInput().resizeWindow(640, 480);
        context.waitTicks(2);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-settings-sections-minimum");
        context.getInput().resizeWindow(1280, 720);
        clickButton(context, "▸ Blocks");
    }

    private static void testMobRangeSections(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    for (String mob :
                            List.of(
                                    "Breeze",
                                    "Piglin",
                                    "Skeleton",
                                    "Villager",
                                    "Shulker",
                                    "Zombie"))
                        check(
                                controls(client.gui.screen()).stream()
                                        .anyMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                .getString()
                                                                .equals("▸ " + mob)),
                                "Mob subsections should start collapsed: " + mob);
                });
        testMobRenderingSwitch(context);
        clickButton(context, "▸ Piglin");
        context.runOnClient(
                client -> {
                    check(
                            controls(client.gui.screen()).stream()
                                            .filter(
                                                    widget ->
                                                            widget instanceof ColorSwatchButton
                                                                    && widget.getMessage()
                                                                            .getString()
                                                                            .startsWith("Piglin "))
                                            .count()
                                    == 7,
                            "Expanding Piglin must reveal seven independent ranges and their colors");
                    checkLayout(client.gui.screen());
                });
        context.takeScreenshot("pocket-settings-piglin-ranges");
        context.getInput().resizeWindow(640, 480);
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    search(client.gui.screen()).setValue("Piglin");
                    checkLayout(client.gui.screen());
                });
        context.takeScreenshot("pocket-settings-mob-ranges-minimum");
        context.getInput().resizeWindow(1280, 720);
        context.runOnClient(client -> search(client.gui.screen()).setValue(""));
        clickButton(context, "▾ Piglin");
        context.runOnClient(client -> search(client.gui.screen()).setValue("Breeze"));
        context.runOnClient(
                client -> {
                    check(
                            controls(client.gui.screen()).stream()
                                    .anyMatch(
                                            widget ->
                                                    widget.getMessage()
                                                            .getString()
                                                            .equals("▾ Breeze")),
                            "Search must reveal a collapsed mob subsection");
                    check(
                            controls(client.gui.screen()).stream()
                                            .filter(
                                                    widget ->
                                                            widget instanceof ColorSwatchButton
                                                                    && widget.getMessage()
                                                                            .getString()
                                                                            .startsWith("Breeze "))
                                            .count()
                                    == 3,
                            "Searching by mob must find its nearby, attack, and follow controls");
                    search(client.gui.screen()).setValue("");
                    check(
                            controls(client.gui.screen()).stream()
                                    .anyMatch(
                                            widget ->
                                                    widget.getMessage()
                                                            .getString()
                                                            .equals("▸ Breeze")),
                            "Search must preserve mob collapse state");
                });
    }

    private static void testMobRenderingSwitch(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var switches = new ArrayList<AbstractWidget>();
                    for (var child : client.gui.screen().children()) {
                        if (!(child instanceof ContainerObjectSelectionList<?> list)) continue;
                        for (var entry : list.children()) {
                            if (!(entry instanceof SettingsRows.Row row)) continue;
                            Object key = row.focusKey();
                            if ("ranges.enabled".equals(key)
                                    || key instanceof PocketSettingsScreen.SectionKey section
                                            && section.category().equals("Ranges")
                                            && !section.subsection().isEmpty())
                                row.visitWidgets(switches::add);
                        }
                    }
                    check(
                            switches.stream()
                                            .filter(
                                                    widget ->
                                                            widget.getMessage()
                                                                    .getString()
                                                                    .equals("On"))
                                            .count()
                                    == 7,
                            "Every collapsed mob heading and the Ranges page switch must be visible");
                    search(client.gui.screen()).setValue("Render Breeze ranges");
                    PocketClient.settings().store.settings().stream()
                            .filter(
                                    setting ->
                                            setting.key().equals("ranges.entities.breeze.attack"))
                            .findFirst()
                            .orElseThrow()
                            .edit("true");
                });
        clickButton(context, "On");
        context.runOnClient(
                client -> {
                    var store = PocketClient.settings().store;
                    check(
                            store.settings().stream()
                                    .filter(
                                            setting ->
                                                    setting.key()
                                                            .equals(
                                                                    "ranges.entities.breeze.enabled"))
                                    .noneMatch(setting -> (Boolean) setting.get()),
                            "The heading rendering switch must toggle this mob off");
                    check(
                            store.settings().stream()
                                    .filter(
                                            setting ->
                                                    setting.key()
                                                            .equals(
                                                                    "ranges.entities.breeze.attack"))
                                    .allMatch(setting -> (Boolean) setting.get()),
                            "The heading switch must preserve its individual range choices");
                });
        clickButton(context, "Off");
        context.runOnClient(
                client -> {
                    PocketClient.settings().store.settings().stream()
                            .filter(
                                    setting ->
                                            setting.key().equals("ranges.entities.breeze.attack"))
                            .findFirst()
                            .orElseThrow()
                            .edit("false");
                    search(client.gui.screen()).setValue("Actual item pickup");
                    check(
                            controls(client.gui.screen()).stream()
                                    .anyMatch(
                                            widget -> widget.getMessage().getString().equals("On")),
                            "Range-specific search must retain the owning mob's rendering switch");
                    checkLayout(client.gui.screen());
                    search(client.gui.screen()).setValue("");
                });
    }

    private static void testAdditionalRangeControls(ClientGameTestContext context) {
        String[][] ranges = {
            {"blocks.tripwire", "Tripwire detection", "Tripwire color"},
            {"blocks.woodenButtons", "Wooden button arrow", "Wooden button color"},
            {"blocks.sculkShriekers", "Sculk shrieker vibration", "Sculk shrieker color"},
            {"blocks.sculkCatalysts", "Sculk catalyst death", "Sculk catalyst color"}
        };
        for (String[] range : ranges) {
            context.runOnClient(
                    client -> {
                        search(client.gui.screen()).setValue(range[1]);
                        check(
                                PocketClient.settings().store.settings().stream()
                                        .filter(setting -> setting.key().equals(range[0]))
                                        .noneMatch(setting -> (Boolean) setting.get()),
                                "New range toggles must default to OFF: " + range[0]);
                    });
            clickButton(context, "Off");
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.settings().store.settings().stream()
                                            .filter(setting -> setting.key().equals(range[0]))
                                            .allMatch(setting -> (Boolean) setting.get()),
                                    "The new range control must toggle independently: "
                                            + range[0]));
            clickButton(context, range[2]);
            context.waitForScreen(ColorPickerScreen.class);
            context.runOnClient(
                    client -> {
                        topField(client.gui.screen(), "Hex color").setValue("#55AA7780");
                        var color =
                                PocketClient.settings().store.settings().stream()
                                        .filter(
                                                setting ->
                                                        setting.key().equals(range[0] + ".color"))
                                        .findFirst()
                                        .orElseThrow();
                        check(
                                (Integer) color.get() == 0x8055AA77
                                        && topField(client.gui.screen(), "Alpha")
                                                .getValue()
                                                .equals("128"),
                                "Each new range must have its own RGBA color picker");
                        checkLayout(client.gui.screen());
                    });
            context.clickScreenButton("Reset");
            context.clickScreenButton("Done");
            context.waitForScreen(PocketSettingsScreen.class);
            clickButton(context, "On");
        }
        context.runOnClient(client -> search(client.gui.screen()).setValue("Wooden button arrow"));
        context.takeScreenshot("pocket-wooden-button-settings");
        context.getInput().resizeWindow(640, 480);
        context.waitTicks(2);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-wooden-button-settings-minimum");
        context.getInput().resizeWindow(1280, 720);
        context.runOnClient(client -> search(client.gui.screen()).setValue("Sculk catalyst death"));
        context.takeScreenshot("pocket-sculk-catalyst-settings");
        context.runOnClient(client -> search(client.gui.screen()).setValue(""));
    }

    private static void testRangeThickness(ClientGameTestContext context) {
        context.runOnClient(client -> search(client.gui.screen()).setValue("Range line thickness"));
        context.runOnClient(
                client -> {
                    var settings = PocketClient.settings();
                    check(
                            settings.rangeLineThickness.category().equals("Ranges"),
                            "Range thickness must be in the Ranges tab");
                    field(client.gui.screen(), "Range line thickness").setValue("3");
                    for (String invalid : List.of("0", "2.5", "10.5", "NaN")) {
                        field(client.gui.screen(), "Range line thickness").setValue(invalid);
                        check(
                                settings.rangeLineThickness.get() == 3,
                                "Invalid range thickness must preserve the last valid value");
                    }
                });
        context.clickScreenButton("Reset tab");
        context.runOnClient(
                client -> {
                    check(
                            PocketClient.settings().rangeLineThickness.get() == 2,
                            "Reset tab must restore the default range thickness");
                    field(client.gui.screen(), "Range line thickness").setValue("3");
                });
        context.takeScreenshot("pocket-range-thickness");
        context.getInput().resizeWindow(640, 480);
        context.waitTicks(2);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-range-thickness-minimum");
        context.getInput().resizeWindow(1280, 720);
        context.runOnClient(client -> search(client.gui.screen()).setValue(""));
    }

    /** The zoom range slider: a click moves the nearer handle, and each end stays on its side. */
    private static void testZoomSlider(ClientGameTestContext context) {
        var settings = PocketClient.settings();
        // Track ends and its middle (1 px per block), in window pixels.
        double[][] points =
                context.computeOnClient(
                        client -> {
                            RangeSlider slider = null;
                            for (var child : client.gui.screen().children())
                                if (child instanceof ContainerObjectSelectionList<?> list)
                                    for (var row : list.children())
                                        for (var widget : row.children())
                                            if (widget instanceof RangeSlider found) slider = found;
                            check(slider != null, "The zoom range must be edited with a slider");
                            int first = Math.getExponent(settings.mapMinZoom.min());
                            int last = Math.getExponent(settings.mapMaxZoom.max());
                            int spacing = slider.stepX(first + 1) - slider.stepX(first);
                            for (int step = first + 1; step <= last; step++) {
                                check(
                                        slider.stepX(step) - slider.stepX(step - 1) == spacing,
                                        "Zoom ticks must be evenly spaced");
                            }
                            var window = client.getWindow();
                            double sx =
                                    window.getScreenWidth() / (double) window.getGuiScaledWidth();
                            double sy =
                                    window.getScreenHeight() / (double) window.getGuiScaledHeight();
                            double y = (slider.getY() + slider.getHeight() / 2.0) * sy;
                            return new double[][] {
                                {(slider.stepX(first) + 0.5) * sx, y},
                                {(slider.stepX(0) + 0.5) * sx, y},
                                {(slider.stepX(last) + 0.5) * sx, y}
                            };
                        });
        var input = context.getInput();
        input.setCursorPos(points[2][0], points[2][1]);
        input.pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTick();
        context.runOnClient(
                client ->
                        check(
                                settings.mapMaxZoom.get() == 128,
                                "A click near the right end must move the closest zoom there"));
        input.setCursorPos(points[2][0], points[2][1]);
        input.holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTick();
        input.setCursorPos(points[0][0], points[0][1]);
        context.waitTick();
        input.releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTick();
        context.runOnClient(
                client ->
                        check(
                                settings.mapMaxZoom.get() == 1
                                        && settings.mapMinZoom.get() == 1.0 / 128,
                                "The closest zoom must stop at 1 px per block"));
        // Both handles on 1: dragging left takes the farthest zoom along.
        context.runOnClient(client -> settings.mapMinZoom.edit("1"));
        input.setCursorPos(points[1][0], points[1][1]);
        input.holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTick();
        input.setCursorPos(points[0][0], points[0][1]);
        context.waitTick();
        input.releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTick();
        context.runOnClient(
                client -> {
                    check(
                            settings.mapMinZoom.get() == 1.0 / 128
                                    && settings.mapMaxZoom.get() == 1,
                            "Dragging stacked handles left must move the farthest zoom");
                    settings.mapMinZoom.edit("1/128");
                    settings.mapMaxZoom.edit("16");
                });
        // A value between two steps, which the number field took: its handle stands on the
        // nearest step, and a click there puts the value on it.
        context.runOnClient(client -> settings.mapMaxZoom.edit("100"));
        input.setCursorPos(points[2][0], points[2][1]);
        input.pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTick();
        context.runOnClient(
                client -> {
                    check(
                            settings.mapMaxZoom.get() == 128,
                            "A click on the step a value stands on must put it on that step");
                    settings.mapMaxZoom.edit("16");
                });
        input.setCursorPos(0, 0);
    }
}
