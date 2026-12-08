package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.config.Setting;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

@SuppressWarnings("UnstableApiUsage")
final class SettingsOwnershipGameTest {
    static void verify(ClientGameTestContext context) {
        var values =
                context.computeOnClient(
                        client ->
                                PocketClient.settings().store.settings().stream()
                                        .collect(
                                                Collectors.toMap(
                                                        Setting::key, Setting::displayValue)));
        try {
            context.runOnClient(
                    client -> {
                        PocketClient.settings().overlays.edit("true");
                        PocketClient.settings().scans.edit("true");
                        PocketClient.settings().rangeOverlays.edit("true");
                        PocketClient.settings().explosions.edit("true");
                    });
            context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
            clickButton(context, "Rendering");
            context.runOnClient(
                    client -> {
                        checkLayout(client.gui.screen());
                        check(
                                controls(client.gui.screen()).stream()
                                        .noneMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                        .getString()
                                                                        .equals(
                                                                                "Show through walls")
                                                                || widget.getMessage()
                                                                        .getString()
                                                                        .equals(
                                                                                "Range and explosion distance")),
                                "Rendering must contain only the master switch and shared sphere quality");
                    });
            context.takeScreenshot("pocket-rendering-shared-quality");
            clickButton(context, "Ranges");
            double explosionDistance =
                    context.computeOnClient(
                            client -> PocketClient.settings().explosionDistance.get());
            context.runOnClient(
                    client -> field(client.gui.screen(), "Range distance").setValue("13"));
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.settings().rangeDistance.get() == 13
                                            && PocketClient.settings().explosionDistance.get()
                                                    == explosionDistance,
                                    "Editing a range distance must not affect explosions"));
            clickButton(context, "Explosions");
            context.runOnClient(
                    client -> field(client.gui.screen(), "Explosion distance").setValue("65"));
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.settings().rangeDistance.get() == 13
                                            && PocketClient.settings().explosionDistance.get()
                                                    == 65,
                                    "Editing an explosion distance must not affect ranges"));
            clickButton(context, "Scan rendering");
            context.runOnClient(
                    client -> {
                        checkLayout(client.gui.screen());
                        PocketClient.settings().scanColor.faceFill().edit("false");
                        check(
                                PocketClient.settings()
                                        .scanColor
                                        .category()
                                        .equals("Scan rendering"),
                                "Scan display preferences must live in the normal settings category");
                    });
            // Faces lives in the color picker, beside the face opacity.
            clickButton(context, "Block scan color");
            context.waitForScreen(ColorPickerScreen.class);
            context.runOnClient(client -> checkLayout(client.gui.screen()));
            context.takeScreenshot("pocket-color-picker-faces");
            context.clickScreenButton("Off");
            context.clickScreenButton("Done");
            context.waitForScreen(PocketSettingsScreen.class);
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.settings().scanColor.faceFill().get(),
                                "The category must edit actual block face settings");
                        field(client.gui.screen(), "Block scan line thickness").setValue("3");
                        search(client.gui.screen()).setValue("Scans through walls");
                        PocketClient.settings().scanThroughWalls.edit("true");
                    });
            context.waitTick();
            clickButton(context, "On");
            context.runOnClient(
                    client -> {
                        check(
                                !PocketClient.settings().scanThroughWalls.get()
                                        && PocketClient.settings().scanAreaThroughWalls.get(),
                                "Block visibility must not change area visibility");
                        search(client.gui.screen()).setValue("Scan areas through walls");
                    });
            context.waitTick();
            clickButton(context, "On");
            context.runOnClient(
                    client -> {
                        check(
                                !PocketClient.settings().scanAreaThroughWalls.get()
                                        && !PocketClient.settings().scanThroughWalls.get(),
                                "Area visibility must have its own control");
                        search(client.gui.screen()).setValue("Pending chunk coordinates");
                        field(client.gui.screen(), "Pending chunk coordinates").setValue("5");
                        check(
                                PocketClient.settings().scanPendingChunkLimit.get() == 5,
                                "The HUD preview limit must be configurable");
                        search(client.gui.screen()).setValue("");
                    });
            context.takeScreenshot("pocket-scan-rendering-settings");
            context.getInput().resizeWindow(640, 480);
            context.runOnClient(client -> checkLayout(client.gui.screen()));
            context.takeScreenshot("pocket-scan-rendering-minimum");
            context.clickScreenButton("Scans");
            context.waitForScreen(SavedScansScreen.class);
            context.runOnClient(
                    client ->
                            check(
                                    client.gui.screen().children().stream()
                                            .noneMatch(
                                                    widget ->
                                                            widget
                                                                            instanceof
                                                                            net.minecraft.client.gui
                                                                                            .components
                                                                                            .Button
                                                                                    button
                                                                    && button.getMessage()
                                                                            .getString()
                                                                            .equals("Display")),
                                    "The scan library must no longer contain a display settings button"));
        } finally {
            context.runOnClient(
                    client -> {
                        PocketClient.settings()
                                .store
                                .settings()
                                .forEach(setting -> setting.edit(values.get(setting.key())));
                        check(
                                PocketClient.settings().store.save(),
                                "Restore display preferences after testing");
                    });
            context.setScreen(() -> null);
            context.getInput().resizeWindow(1280, 720);
        }
    }
}
