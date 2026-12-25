package io.github.oqydhygf.pocket.client.waypoint;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.createWorld;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.gametest.TestProbe;
import io.github.oqydhygf.pocket.client.screen.MapScreen;
import io.github.oqydhygf.pocket.client.screen.WaypointsScreen;
import io.github.oqydhygf.pocket.map.MapServerConfig;
import io.github.oqydhygf.pocket.map.MapServerService;
import io.github.oqydhygf.pocket.waypoint.Waypoint;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.world.level.storage.LevelResource;

/** Verifies end-to-end server-authoritative shared waypoint sync on the integrated server. */
@SuppressWarnings("UnstableApiUsage")
public final class WaypointSyncGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (TestSingleplayerContext game = createWorld(context)) {
            context.waitFor(
                    client ->
                            PocketClient.waypoints().ready()
                                    && PocketClient.waypoints().serverSharedAllowed(),
                    100);
            MapServerConfig original = MapServerService.config().copy();
            String id = null;
            try {
                // Publish a local waypoint to the server and confirm promotion avoids duplicates.
                Waypoint created =
                        context.computeOnClient(
                                client -> {
                                    WaypointStore store = PocketClient.waypoints();
                                    Waypoint local =
                                            Waypoint.create(
                                                    "Shared Test",
                                                    client.level
                                                            .dimension()
                                                            .identifier()
                                                            .toString(),
                                                    12,
                                                    64,
                                                    -18,
                                                    0xFF5AB0F0);
                                    store.add(local);
                                    check(
                                            PocketClient.waypointSync().publishLocal(local),
                                            "publishLocal must send create packet");
                                    return local;
                                });
                id = created.id();
                String wpId = id;
                context.waitFor(client -> PocketClient.waypoints().isShared(wpId), 100);
                context.runOnClient(
                        client -> {
                            WaypointStore store = PocketClient.waypoints();
                            check(
                                    store.personal().stream().noneMatch(w -> w.id().equals(wpId)),
                                    "Published waypoint must leave personal list");
                            check(
                                    store.all().stream().filter(w -> w.id().equals(wpId)).count()
                                            == 1,
                                    "Published waypoint must appear exactly once in all()");
                        });

                // Confirm persistence file is written in the server world's data directory.
                Path serverFile =
                        game.getServer()
                                .computeOnServer(
                                        server ->
                                                server.getWorldPath(LevelResource.ROOT)
                                                        .resolve("data")
                                                        .resolve("pocket-shared-waypoints.json"));
                long deadline = System.currentTimeMillis() + 5_000L;
                while (Files.notExists(serverFile) && System.currentTimeMillis() < deadline) {
                    context.waitTicks(1);
                }
                check(
                        Files.isRegularFile(serverFile),
                        "Server shared waypoint file must be saved under world data/");

                // Hide locally, then update server-side name; local visibility stays hidden.
                context.runOnClient(
                        client -> {
                            WaypointStore store = PocketClient.waypoints();
                            Waypoint wp = store.byId(wpId).orElseThrow();
                            store.update(wp.withVisible(false));
                            check(
                                    store.isSharedHidden(wpId),
                                    "Hiding a shared waypoint must persist locally");
                            PocketClient.waypointSync()
                                    .update(wp, wp.withName("Renamed Shared").withVisible(false));
                        });
                context.waitFor(
                        client ->
                                PocketClient.waypoints()
                                        .byId(wpId)
                                        .map(w -> w.name().equals("Renamed Shared"))
                                        .orElse(false),
                        100);
                context.runOnClient(
                        client ->
                                check(
                                        !PocketClient.waypoints()
                                                .byId(wpId)
                                                .orElseThrow()
                                                .visible(),
                                        "Server update must preserve local hidden override"));

                // Saving a visibility change from an old editor must not revert the rename.
                context.runOnClient(
                        client ->
                                PocketClient.waypointSync()
                                        .update(created, created.withVisible(false)));
                game.getServer().runOnServer(server -> {});
                context.waitTicks(3);
                context.runOnClient(
                        client ->
                                check(
                                        PocketClient.waypoints()
                                                .byId(wpId)
                                                .orElseThrow()
                                                .name()
                                                .equals("Renamed Shared"),
                                        "Visibility-only save must preserve newer server fields"));

                // Opening WaypointsScreen with a shared waypoint renders cleanly.
                context.runOnClient(
                        client -> {
                            MapScreen map = new MapScreen(null);
                            client.gui.setScreen(new WaypointsScreen(map));
                        });
                context.waitForScreen(WaypointsScreen.class);
                context.waitTicks(2);
                context.runOnClient(client -> client.gui.setScreen(null));

                // Disabling sync clears shared state; re-enabling restores snapshot and hide flag.
                game.getServer()
                        .runOnServer(
                                server -> {
                                    MapServerConfig disabled = original.copy();
                                    disabled.allowWaypointSync = false;
                                    MapServerService.applyConfig(server, disabled);
                                });
                context.waitFor(
                        client ->
                                !PocketClient.waypoints().serverSharedAllowed()
                                        && PocketClient.waypoints().sharedAll().isEmpty(),
                        100);
                game.getServer()
                        .runOnServer(server -> MapServerService.applyConfig(server, original));
                context.waitFor(
                        client ->
                                PocketClient.waypoints().serverSharedAllowed()
                                        && PocketClient.waypoints().isShared(wpId),
                        100);
                context.runOnClient(
                        client ->
                                check(
                                        !PocketClient.waypoints()
                                                .byId(wpId)
                                                .orElseThrow()
                                                .visible(),
                                        "Re-enabling sync must retain local hidden override"));

                // Operators-only hides shared waypoints from non-operator players.
                TestProbe.hostIsOperator = false;
                game.getServer()
                        .runOnServer(
                                server -> {
                                    MapServerConfig opsOnly = original.copy();
                                    opsOnly.waypointSyncOperatorsOnly = true;
                                    MapServerService.applyConfig(server, opsOnly);
                                });
                context.waitFor(client -> !PocketClient.waypoints().serverSharedAllowed(), 100);
                TestProbe.hostIsOperator = true;
                game.getServer()
                        .runOnServer(server -> MapServerService.applyConfig(server, original));
                context.waitFor(
                        client ->
                                PocketClient.waypoints().serverSharedAllowed()
                                        && PocketClient.waypoints().isShared(wpId),
                        100);

                // Unsharing removes from server and keeps a local copy with its local visibility.
                context.runOnClient(
                        client -> {
                            Waypoint wp = PocketClient.waypoints().byId(wpId).orElseThrow();
                            check(
                                    PocketClient.waypointSync().unshare(wp.withName("Local draft")),
                                    "unshare must send delete packet");
                        });
                context.waitFor(client -> !PocketClient.waypoints().isShared(wpId), 100);
                context.runOnClient(
                        client -> {
                            WaypointStore store = PocketClient.waypoints();
                            Waypoint local = store.byId(wpId).orElseThrow();
                            check(!local.visible(), "Unshared local copy must keep visibility");
                            check(
                                    local.name().equals("Local draft"),
                                    "Unsharing must preserve edits");
                            store.remove(wpId);
                        });
            } finally {
                TestProbe.hostIsOperator = true;
                game.getServer()
                        .runOnServer(server -> MapServerService.applyConfig(server, original));
            }
        }
    }
}
