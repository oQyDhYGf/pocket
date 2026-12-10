package io.github.oqydhygf.pocket.client;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.checkLayout;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.clickButton;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.createWorld;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.fullscreenShots;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.prepareGround;

import io.github.oqydhygf.pocket.client.render.ProtectedColumns;
import io.github.oqydhygf.pocket.client.screen.PocketSettingsScreen;
import io.github.oqydhygf.pocket.config.PocketSettings;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

@SuppressWarnings("UnstableApiUsage")
public final class MiningGameTest implements FabricClientGameTest {
    private static final BlockPos FLOOR = new BlockPos(2, 4, 2);
    private static final BlockPos UNDER_WALL = new BlockPos(3, 5, 0);
    private static final BlockPos WALL = new BlockPos(3, 8, 0);

    @Override
    public void runTest(ClientGameTestContext context) {
        try (TestSingleplayerContext game = createWorld(context)) {
            prepareGround(game);
            PocketSettings settings = PocketClient.settings();
            context.runOnClient(
                    client -> {
                        settings.floorHelper.edit("true");
                        settings.wallHelper.edit("true");
                        settings.wallBlocks.edit("minecraft:glass");
                        settings.wallRange.edit("384");
                        settings.miningBypassSneaking.edit("false");
                        settings.wallMessage.edit(PocketSettings.MESSAGE_ON);
                        settings.floorMessage.edit(PocketSettings.MESSAGE_CHAT);
                        client.gui.hud.getChat().clearMessages(true);
                    });

            check(!breaks(context, game, FLOOR), "The Floor helper must keep the floor");

            place(game, UNDER_WALL, "stone");
            place(game, WALL, "glass");
            check(
                    !breaks(context, game, UNDER_WALL),
                    "The Wall helper must keep a block under glass");
            game.getServer().runCommand("tp @a 0 5 0 facing 3 5.5 0");
            game.getConnection().waitForClientboundPackets();
            context.waitTicks(2);
            context.takeScreenshot("pocket-mining-wall-blocked");
            context.runOnClient(client -> settings.wallRange.edit("2"));
            check(
                    breaks(context, game, UNDER_WALL),
                    "A wall block beyond the wall range must not protect anything");

            // Tags work, and one bad entry does not switch off the rest.
            place(game, UNDER_WALL, "stone");
            place(game, WALL, "oak_log");
            context.runOnClient(
                    client -> {
                        settings.wallRange.edit("384");
                        settings.wallBlocks.edit("not_a_block, #logs");
                    });
            check(!breaks(context, game, UNDER_WALL), "A #tag entry must protect its column");

            context.runOnClient(client -> settings.miningBypassSneaking.edit("true"));
            context.getInput().holdKey(options -> options.keyShift);
            context.waitTicks(2);
            check(breaks(context, game, UNDER_WALL), "Sneaking must bypass the Wall helper");
            check(breaks(context, game, FLOOR), "Sneaking must bypass the Floor helper");
            context.getInput().releaseKey(options -> options.keyShift);

            place(game, UNDER_WALL, "stone");
            place(game, FLOOR, "stone");
            context.runOnClient(
                    client -> {
                        settings.floorHelper.edit("false");
                        settings.wallHelper.edit("false");
                    });
            check(breaks(context, game, FLOOR), "Nothing is protected with both helpers off");
            check(breaks(context, game, UNDER_WALL), "Nothing is protected with both helpers off");

            context.runOnClient(
                    client -> {
                        settings.wallBlocks.edit("minecraft:glass");
                        settings.miningBypassSneaking.edit("false");
                        settings.wallMessage.edit(PocketSettings.MESSAGE_ACTION_BAR);
                        settings.floorMessage.edit(PocketSettings.MESSAGE_ACTION_BAR);
                    });
            context.setScreen(() -> new PocketSettingsScreen(null, settings));
            clickButton(context, "Mining");
            context.runOnClient(client -> checkLayout(client.gui.screen()));
            fullscreenShots(context, "pocket-mining-settings");
            context.setScreen(() -> null);

            // The highlight works even with the Wall helper off, as it is here.
            place(game, WALL, "air");
            context.runOnClient(client -> client.gui.hud.getChat().clearMessages(true));
            game.getServer().runCommand("fill 2 10 6 7 10 6 minecraft:glass");
            place(game, new BlockPos(4, 9, 2), "glass");
            game.getServer().runCommand("tp @a 0 6 -3 facing 4.5 6 4");
            game.getConnection().waitForClientboundPackets();
            context.runOnClient(
                    client -> {
                        settings.wallRange.edit("6");
                        settings.wallHighlight.edit("true");
                    });
            context.waitTicks(12);
            context.runOnClient(
                    client -> {
                        var columns = PocketClient.overlays().protectedColumns().columns();
                        check(
                                columns.contains(new ProtectedColumns.Column(4, 2, 3, 8)),
                                "A wall block must protect the wall range below it: " + columns);
                        check(
                                columns.contains(new ProtectedColumns.Column(2, 6, 4, 9)),
                                "Each wall block in a row must protect its own column: " + columns);
                        check(columns.size() == 7, "Only columns under glass: " + columns);
                    });
            context.takeScreenshot("pocket-mining-protected-columns");
            context.runOnClient(client -> settings.wallHighlight.edit("false"));
            context.waitTick();
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.overlays().protectedColumns().columns().isEmpty(),
                                    "Turning the highlight off must forget its columns"));
        }
    }

    private static void place(TestSingleplayerContext game, BlockPos pos, String block) {
        game.getServer()
                .runCommand(
                        "setblock %s %s %s minecraft:%s"
                                .formatted(pos.getX(), pos.getY(), pos.getZ(), block));
        game.getConnection().waitForClientboundPackets();
    }

    /** Tries to break a block as the player (instantly, in creative) and says if it is gone. */
    private static boolean breaks(
            ClientGameTestContext context, TestSingleplayerContext game, BlockPos pos) {
        context.runOnClient(client -> client.gameMode.startDestroyBlock(pos, Direction.UP));
        context.waitTicks(2);
        game.getConnection().waitForClientboundPackets();
        return game.getServer()
                .computeOnServer(server -> server.overworld().getBlockState(pos).isAir());
    }
}
