package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.components.Button;

/** Exercise compact navigation, search scope, validation drafts and reset recovery. */
@SuppressWarnings("UnstableApiUsage")
final class SettingsInteractionGameTest {
    static void verify(ClientGameTestContext context) {
        Path directory;
        try {
            directory = Files.createTempDirectory("pocket-ui-interactions");
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
        var settings =
                new PocketSettings(
                        new ConfigStore(directory.resolve("config.json"), ignored -> {}));
        try {
            context.getInput().resizeWindow(640, 480);
            context.setScreen(() -> new PocketSettingsScreen(null, settings));
            context.runOnClient(
                    client -> {
                        var screen = (PocketSettingsScreen) client.gui.screen();
                        check(screen.compact(), "Minimum windows must use compact navigation");
                        checkLayout(screen);
                        check(
                                !settings.projectileRange.prerequisite().isEmpty(),
                                "Inactive reach must explain its prerequisite");
                        field(screen, "Projectile interaction range").setValue("7");
                        field(screen, "Projectile interaction range").setValue("NaN");
                        check(
                                settings.projectileRange.get() == 7,
                                "Invalid edits must retain the applied value");
                    });
            context.takeScreenshot("pocket-settings-compact-validation");
            context.getInput().resizeWindow(1280, 720);
            context.runOnClient(
                    client ->
                            check(
                                    field(client.gui.screen(), "Projectile interaction range")
                                            .getValue()
                                            .equals("NaN"),
                                    "Invalid drafts must survive resizing"));
            context.getInput().resizeWindow(640, 480);
            context.clickScreenButton("Projectiles");
            context.waitForScreen(CategoryDropdownScreen.class);
            context.takeScreenshot("pocket-dropdown-settings");
            clickButton(context, "Explosions");
            context.waitForScreen(PocketSettingsScreen.class);
            context.runOnClient(
                    client -> {
                        search(client.gui.screen()).setValue("Projectile interaction range");
                        check(
                                controls(client.gui.screen()).stream()
                                        .noneMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                .getString()
                                                                .equals(
                                                                        "Projectile interaction range")),
                                "Tab search must respect its category");
                    });
            context.clickScreenButton("This tab");
            context.runOnClient(
                    client ->
                            check(
                                    field(client.gui.screen(), "Projectile interaction range")
                                            .getValue()
                                            .equals("NaN"),
                                    "Global search must find settings outside the current category"));
            context.takeScreenshot("pocket-settings-global-search");
            context.clickScreenButton("×");
            context.waitTick();
            context.runOnClient(
                    client -> {
                        check(
                                search(client.gui.screen()).getValue().isEmpty(),
                                "Clear search must clear the query");
                        check(
                                client.gui.screen().getFocused() == search(client.gui.screen()),
                                "Clear search must return keyboard focus to the input");
                        settings.explosionHold.edit("9");
                        settings.projectileRange.edit("12");
                    });
            context.clickScreenButton("Reset tab");
            context.runOnClient(
                    client -> {
                        check(
                                settings.explosionHold.get() == 2,
                                "Reset must affect the selected category");
                        check(
                                settings.projectileRange.get() == 12,
                                "Global search must not broaden a tab reset");
                    });
            context.clickScreenButton("Undo reset");
            context.runOnClient(
                    client -> {
                        check(
                                settings.explosionHold.get() == 9,
                                "Undo must restore the reset value");
                        var labels =
                                client.gui.screen().children().stream()
                                        .filter(Button.class::isInstance)
                                        .map(
                                                child ->
                                                        ((net.minecraft.client.gui.components
                                                                                .Button)
                                                                        child)
                                                                .getMessage()
                                                                .getString())
                                        .toList();
                        check(
                                labels.contains("Reset tab") && !labels.contains("Undo reset"),
                                "After undoing, the one reset button offers a reset again: "
                                        + labels);
                        checkLayout(client.gui.screen());
                    });
            context.takeScreenshot("pocket-settings-reset-undo");
        } finally {
            context.setScreen(() -> null);
            context.getInput().resizeWindow(1280, 720);
            try (var paths = Files.walk(directory)) {
                paths.sorted(Comparator.reverseOrder())
                        .forEach(
                                path -> {
                                    try {
                                        Files.deleteIfExists(path);
                                    } catch (IOException failure) {
                                        throw new UncheckedIOException(failure);
                                    }
                                });
            } catch (IOException failure) {
                throw new AssertionError(failure);
            }
        }
    }
}
