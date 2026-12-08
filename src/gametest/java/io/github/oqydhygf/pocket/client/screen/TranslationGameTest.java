package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.text.UiText;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

final class TranslationGameTest {
    static void run(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    JsonObject catalog;
                    try (var input =
                                    TranslationGameTest.class.getResourceAsStream(
                                            "/assets/pocket/lang/en_us.json");
                            var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                        catalog = JsonParser.parseReader(reader).getAsJsonObject();
                    } catch (IOException exception) {
                        throw new AssertionError(exception);
                    }
                    for (Setting<?> setting : PocketClient.settings().store.settings()) {
                        for (UiText.Message message : setting.messages())
                            checkCatalog(catalog, message);
                    }
                    var breeze =
                            PocketClient.settings().store.settings().stream()
                                    .filter(
                                            setting ->
                                                    setting.key()
                                                            .equals(
                                                                    "ranges.entities.breeze.enabled"))
                                    .findFirst()
                                    .orElseThrow();
                    var follow =
                            PocketClient.settings().store.settings().stream()
                                    .filter(
                                            setting ->
                                                    setting.key()
                                                            .equals(
                                                                    "ranges.entities.breeze.follow"))
                                    .findFirst()
                                    .orElseThrow();
                    GameTestSupport.withTranslations(
                            Map.of(
                                    "Render %s ranges",
                                    "%s anzeigen",
                                    "Breeze",
                                    "Brise",
                                    "Normally %s blocks.",
                                    "Folgeradius: %s Blöcke.",
                                    "%s (%s blocks)",
                                    "%s (%s Blöcke)",
                                    "Sculk sensor",
                                    "Sculk-Sensor",
                                    "Entities",
                                    "Wesen"),
                            () -> {
                                check(
                                        breeze.label().equals("Brise anzeigen"),
                                        "Nested metadata must translate at display time");
                                check(
                                        follow.summary().equals("Folgeradius: 24 Blöcke."),
                                        "Numeric metadata must retain a template key");
                                check(
                                        follow.section().equals("Entities"),
                                        "Section identity must remain independent of language");
                                check(
                                        UiText.format(
                                                        "%s (%s blocks)",
                                                        UiText.text("Sculk sensor"), 8)
                                                .equals("Sculk-Sensor (8 Blöcke)"),
                                        "Listener labels must translate without radius-specific keys");
                            });
                    check(
                            breeze.label().equals("Render Breeze ranges"),
                            "Restoring language must refresh existing metadata");
                });
    }

    private static void checkCatalog(JsonObject catalog, UiText.Message message) {
        if (!message.fallback().isEmpty()) {
            check(
                    catalog.has(UiText.key(message.fallback())),
                    "Missing declared metadata: " + message.fallback());
        }
        for (Object argument : message.arguments()) {
            if (argument instanceof UiText.Message nested) checkCatalog(catalog, nested);
        }
    }
}
