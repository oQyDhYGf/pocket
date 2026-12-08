package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.checkLayout;

import io.github.oqydhygf.pocket.client.PocketClient;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/** The settings footer must say whether the current server supplies exact data. */
@SuppressWarnings("UnstableApiUsage")
public final class ServerStatusGameTest {
    private ServerStatusGameTest() {}

    public static void verify(ClientGameTestContext context, String state, String screenshot) {
        var previous = context.computeOnClient(client -> client.gui.screen());
        context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    var screen = client.gui.screen();
                    var status =
                            screen.children().stream()
                                    .filter(ServerModStatus.class::isInstance)
                                    .map(ServerModStatus.class::cast)
                                    .findFirst()
                                    .orElseThrow();
                    check(
                            status.visible && status.state().name().equals(state),
                            "The server mod status must read " + state + ": " + status.state());
                    check(
                            status.getMessage().getString().startsWith("Server mod: "),
                            "The status must name what it reports: " + status.getMessage());
                    check(
                            status.getWidth()
                                    <= client.font.width(status.getMessage().getString()) + 20,
                            "The status, and so its tooltip, must cover only its own text");
                    checkLayout(screen);
                });
        context.takeScreenshot(screenshot);
        context.setScreen(() -> previous);
    }
}
