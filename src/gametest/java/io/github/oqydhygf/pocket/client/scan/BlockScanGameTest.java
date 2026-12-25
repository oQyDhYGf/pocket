package io.github.oqydhygf.pocket.client.scan;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.client.screen.MinimapHud;
import io.github.oqydhygf.pocket.client.screen.SavedScansGameTest;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.scan.ScanStore;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;

@SuppressWarnings("UnstableApiUsage")
public final class BlockScanGameTest implements FabricClientGameTest {
    private static final BlockPos[] POSITIONS = {
        new BlockPos(-17, 17, -17),
        new BlockPos(-16, 16, -16),
        new BlockPos(15, 15, 15),
        new BlockPos(16, 16, 16)
    };
    private static final BlockPos OUTSIDE = new BlockPos(-18, 17, -17);

    @Override
    public void runTest(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    check(
                            BlockScanner.serverKey("Example.ORG")
                                    .equals(BlockScanner.serverKey("example.org:25565")),
                            "Hostname case and implicit default port must share marks");
                    check(
                            !BlockScanner.serverKey("example.org:25565")
                                    .equals(BlockScanner.serverKey("example.org:25566")),
                            "Different ports must have separate marks");
                    check(
                            !BlockScanner.serverKey("example.org")
                                    .equals(BlockScanner.serverKey("other.org")),
                            "Different servers must have separate marks");
                });
        TestWorldSave save;
        String key;
        try (TestSingleplayerContext game = context.worldBuilder().create()) {
            save = game.getWorldSave();
            game.getConnection().waitForChunksDownload();
            game.getServer().runCommand("gamemode creative @a");
            game.getServer().runCommand("fill -8 4 -4 8 4 16 stone");
            game.getServer().runCommand("tp @a 0 5 0 0 0");
            for (int i = 0; i < POSITIONS.length; i++)
                set(game, POSITIONS[i], i % 2 == 0 ? "diamond_ore" : "emerald_ore");
            set(game, OUTSIDE, "diamond_ore");
            set(game, new BlockPos(0, 15, 15), "lime_wool");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client -> client.level.getBlockState(POSITIONS[0]).is(Blocks.DIAMOND_ORE));
            context.runOnClient(
                    client -> {
                        int queued = 0;
                        for (int i = 0; i < 40; i++) {
                            var result =
                                    PocketClient.scans()
                                            .start(
                                                    client,
                                                    Set.of(Blocks.ANCIENT_DEBRIS),
                                                    new BlockScanner.Bounds(0, 80, 0, 15, 95, 15));
                            check(
                                    result.accepted() == (i < 32),
                                    "Queue-full scans must be rejected explicitly");
                            if (i >= 32)
                                check(
                                        result.status() == BlockScanner.StartStatus.QUEUE_FULL,
                                        "A rejected scan must report queue-full status");
                            queued += result.chunks();
                        }
                        check(queued == 32, "Repeated commands must have a bounded scan queue");
                    });
            done(context);
            GameTestSupport.deleteScans(context);
            key = context.computeOnClient(BlockScanner::worldKey);
            testPendingLoadAndColorInvalidation(context);
            testStorageLimit(context);
            testChunkFilter(context);

            // A palette miss reads no individual blocks, even in a nonempty world.
            command(context, "pocket scan ancient_debris 0 80 0 15 95 15");
            done(context);
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().paletteChecks() == 1,
                                "An exact section should require one palette check");
                        check(
                                PocketClient.scans().blockReads() == 0,
                                "A palette miss must skip all block iteration");
                        check(
                                PocketClient.scans().markedCount() == 0,
                                "Palette misses must not add marks");
                    });

            command(context, "pocket scan diamond_ore,minecraft:emerald_ore 16 17 16 -17 15 -17");
            done(context);
            context.runOnClient(
                    client -> {
                        for (BlockPos position : POSITIONS)
                            check(
                                    PocketClient.scans().contains(position),
                                    "Inclusive reversed bounds must include " + position);
                        check(
                                !PocketClient.scans().contains(OUTSIDE),
                                "Area scans must reject the block outside the inclusive bounds");
                        check(
                                PocketClient.scans().markedCount() == 4,
                                "The first scan must mark exactly four blocks");
                    });
            // Re-scanning uses OR, not replacement; duplicates are not counted twice.
            command(context, "pocket scan diamond_ore emerald_ore");
            done(context);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 5
                                            && PocketClient.scans().contains(OUTSIDE),
                                    "A second scan must add marks and keep existing marks"));
            var wool = new BlockPos(0, 15, 15);
            command(context, "pocket scan lime_wool ~ ~10 ~15 ~ ~10 ~15");
            done(context);
            checkScansOf(context, wool, 1, "Relative coordinates must resolve");
            command(context, "pocket scan minecraft:lime_wool ^ ^10 ^15 ^ ^10 ^15");
            done(context);
            checkScansOf(context, wool, 2, "Local coordinates must resolve");
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 6
                                            && PocketClient.scans().contains(wool),
                                    "A block found by two scans must be counted once"));
            for (String invalid :
                    new String[] {
                        "pocket scan missing_block",
                        "pocket scan stone,",
                        "pocket scan stone ~ ~ ~",
                        "pocket scan stone -2147483648 0 0 2147483647 0 0"
                    }) {
                command(context, invalid);
                context.runOnClient(
                        client ->
                                check(
                                        PocketClient.scans().markedCount() == 6
                                                && !PocketClient.scans().busy(),
                                        "Invalid commands must leave saved marks unchanged"));
            }

            // Vanilla predicts the break first; rejected breaks must keep the mark.
            context.runOnClient(
                    client -> {
                        var prediction =
                                ((BlockScanLevelAccess) client.level).pocket$predictionHandler();
                        try (var ignored = prediction.startPredicting()) {
                            client.level.setBlock(POSITIONS[0], Blocks.AIR.defaultBlockState(), 3);
                        }
                        check(
                                PocketClient.scans().contains(POSITIONS[0]),
                                "An unconfirmed predicted break must keep its mark");
                        client.level.setServerVerifiedBlockState(
                                POSITIONS[0], Blocks.DIAMOND_ORE.defaultBlockState(), 19);
                        prediction.endPredictionsUpTo(prediction.currentSequence(), client.level);
                        check(
                                PocketClient.scans().contains(POSITIONS[0])
                                        && client.level
                                                .getBlockState(POSITIONS[0])
                                                .is(Blocks.DIAMOND_ORE),
                                "A server-rejected break must restore the block and retain its mark");
                        try (var ignored = prediction.startPredicting()) {
                            client.level.setBlock(POSITIONS[0], Blocks.AIR.defaultBlockState(), 3);
                        }
                        client.level.setServerVerifiedBlockState(
                                POSITIONS[0], Blocks.AIR.defaultBlockState(), 19);
                        prediction.endPredictionsUpTo(prediction.currentSequence(), client.level);
                        check(
                                !PocketClient.scans().contains(POSITIONS[0]),
                                "A confirmed break must unmark even when the predicted client state is already air");
                        client.level.setServerVerifiedBlockState(
                                POSITIONS[0], Blocks.DIAMOND_ORE.defaultBlockState(), 19);
                    });
            command(context, "pocket scan diamond_ore -17 17 -17 -17 17 -17");
            done(context);
            set(game, POSITIONS[0], "air");
            set(game, new BlockPos(1, 15, 15), "diamond_ore");
            game.getConnection().waitForClientboundPackets();
            context.waitTicks(10);
            context.runOnClient(
                    client -> {
                        check(
                                !PocketClient.scans().contains(POSITIONS[0])
                                        && PocketClient.scans().markedCount() == 5,
                                "Breaking a marked block must unmark it");
                        check(
                                !PocketClient.scans().contains(new BlockPos(1, 15, 15)),
                                "New terrain must remain unmarked until explicitly scanned");
                        var summary = PocketClient.scans().summary(client);
                        check(
                                summary.dimensions()
                                                .get("minecraft:overworld")
                                                .get("minecraft:diamond_ore")
                                        == 2,
                                "Breaking must also decrement the block-type summary");
                        check(
                                summary.dimensions()
                                                .get("minecraft:overworld")
                                                .containsKey("minecraft:ancient_debris")
                                        == false,
                                "Completed scans with no remaining marks must be removed");
                    });
            set(game, POSITIONS[0], "diamond_ore");
            game.getConnection().waitForClientboundPackets();
            context.waitTicks(3);
            context.runOnClient(
                    client ->
                            check(
                                    !PocketClient.scans().contains(POSITIONS[0]),
                                    "Placing a replacement in a completed area must not remark it"));
            command(context, "pocket scan diamond_ore -17 17 -17 -17 17 -17");
            done(context);

            set(game, new BlockPos(-2, 5, -2), "oak_slab[type=bottom]");
            game.getConnection().waitForClientboundPackets();
            command(context, "pocket scan oak_slab -2 5 -2 -2 5 -2");
            done(context);
            set(game, new BlockPos(-2, 5, -2), "oak_slab[type=top]");
            game.getConnection().waitForClientboundPackets();
            context.waitTicks(3);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().contains(new BlockPos(-2, 5, -2)),
                                    "State-property changes must keep the mark on the same block type"));
            set(game, new BlockPos(-2, 5, -2), "air");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(client -> PocketClient.scans().markedCount() == 6);
            context.runOnClient(
                    client -> {
                        if (client.gui.hud.isHidden()) client.gui.hud.toggle();
                        client.gui.hud.getChat().clearMessages(false);
                    });
            command(context, "pocket scan list");
            context.runOnClient(
                    client -> client.gui.openChatScreen(ChatComponent.ChatMethod.MESSAGE));
            context.waitTicks(3);
            context.takeScreenshot("pocket-scan-list");
            context.setScreen(() -> null);

            game.getServer().runCommand("tp @a 1024 5 1024");
            context.waitFor(
                    client ->
                            client.level.getChunkSource().getChunk(-2, -2, ChunkStatus.FULL, false)
                                            == null
                                    && client.level
                                                    .getChunkSource()
                                                    .getChunk(64, 64, ChunkStatus.FULL, false)
                                            != null,
                    300);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 6
                                            && PocketClient.scans().contains(POSITIONS[0]),
                                    "Unloading chunks must keep every mark"));
            game.getServer()
                    .runOnServer(
                            server ->
                                    server.overworld()
                                            .setBlock(
                                                    POSITIONS[0],
                                                    Blocks.AIR.defaultBlockState(),
                                                    3));
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().contains(POSITIONS[0]),
                                    "An unloaded chunk must not be guessed to contain air"));
            game.getServer().runCommand("tp @a 0 5 0 0 0");
            game.getConnection().waitForChunksDownload();
            context.waitFor(
                    client ->
                            client.level.getChunkSource().getChunk(-2, -2, ChunkStatus.FULL, false)
                                            != null
                                    && client.level
                                                    .getChunkSource()
                                                    .getChunk(0, 0, ChunkStatus.FULL, false)
                                            != null
                                    && client.player.getX() < 1
                                    && client.player.getZ() < 1);
            context.waitFor(client -> client.level.getBlockState(POSITIONS[0]).isAir(), 300);
            done(context);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 5
                                            && !PocketClient.scans().contains(POSITIONS[0]),
                                    "Reloading a chunk must remove blocks broken while the chunk was unloaded"));
            game.getServer()
                    .runOnServer(
                            server ->
                                    server.overworld()
                                            .setBlock(
                                                    POSITIONS[0],
                                                    Blocks.DIAMOND_ORE.defaultBlockState(),
                                                    3));
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client -> client.level.getBlockState(POSITIONS[0]).is(Blocks.DIAMOND_ORE));
            command(context, "pocket scan diamond_ore -17 17 -17 -17 17 -17");
            done(context);

            // The pending work is a snapshot, and clear cancels it before it can add anything.
            game.getServer().runOnServer(server -> server.overworld().getChunk(0, 0));
            game.getServer().runCommand("fill 0 32 0 15 47 15 black_concrete");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            client.level
                                    .getBlockState(new BlockPos(0, 32, 0))
                                    .is(Blocks.CONCRETE.pick(DyeColor.BLACK)));
            context.runOnClient(
                    client -> {
                        client.player.connection.sendCommand(
                                "pocket scan black_concrete 0 32 0 15 47 15");
                        GameTestSupport.deleteScans(client);
                        check(
                                !PocketClient.scans().busy()
                                        && PocketClient.scans().markedCount() == 0,
                                "Clear must cancel pending scans too");
                        client.player.connection.sendCommand(
                                "pocket scan black_concrete 0 32 0 15 47 15");
                        // A break before the queued snapshot runs must not be restored by that
                        // snapshot.
                        client.level.setBlock(
                                new BlockPos(0, 32, 0), Blocks.AIR.defaultBlockState(), 3);
                    });
            done(context);
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().markedCount() == 4095,
                                "Scans must include every surviving match without the block-range limit");
                        check(
                                PocketClient.scans().blockReads() == 4096,
                                "A full matching section must inspect exactly its 4096 blocks");
                        check(
                                !PocketClient.scans().contains(new BlockPos(0, 32, 0)),
                                "A pending snapshot must not resurrect a broken block");
                    });

            GameTestSupport.deleteScans(context);
            game.getServer().runCommand("fill 0 32 0 15 47 15 air");
            game.getServer().runCommand("fill -5 5 4 5 9 4 stone");
            game.getServer().runCommand("fill -2 6 8 0 6 8 diamond_ore");
            game.getServer().runCommand("setblock 3 7 10 emerald_ore");
            game.getConnection().waitForClientboundPackets();
            // The fixture spans two chunks, which reach the client separately.
            context.waitFor(
                    client ->
                            client.level
                                            .getBlockState(new BlockPos(-2, 6, 8))
                                            .is(Blocks.DIAMOND_ORE)
                                    && client.level
                                            .getBlockState(new BlockPos(0, 6, 8))
                                            .is(Blocks.DIAMOND_ORE)
                                    && client.level
                                            .getBlockState(new BlockPos(3, 7, 10))
                                            .is(Blocks.EMERALD_ORE));
            command(context, "pocket scan diamond_ore,emerald_ore -4 5 7 4 9 12");
            done(context);
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().markedCount() == 4,
                                "The wall fixture must have four marks");
                        PocketClient.settings().rangeThroughWalls.edit("false");
                        PocketClient.settings().scanColor.edit("#FF55FF");
                        PocketClient.scans().flush();
                        try (ScanStore disk =
                                new ScanStore(
                                        Pocket.configDir().resolve("scans"),
                                        message -> {
                                            throw new AssertionError(message);
                                        })) {
                            var data = disk.loadState(BlockScanner.worldKey(client)).marks();
                            check(
                                    data.values().stream()
                                                    .flatMap(sections -> sections.values().stream())
                                                    .mapToInt(BitSet::cardinality)
                                                    .sum()
                                            == 4,
                                    "Saved files must restore exact marks in a fresh store");
                        }
                    });
            context.runOnClient(
                    client -> {
                        if (!client.gui.hud.isHidden()) client.gui.hud.toggle();
                    });
            game.getConnection().waitForChunksRender();
            context.waitTicks(5);
            context.takeScreenshot("pocket-scan-through-wall");
            context.runOnClient(client -> PocketClient.settings().scanThroughWalls.edit("false"));
            context.waitTicks(2);
            context.takeScreenshot("pocket-scan-occluded-by-wall");
            context.runOnClient(client -> PocketClient.settings().scanThroughWalls.edit("true"));
            context.waitTicks(2);
            context.runOnClient(
                    client -> {
                        PocketClient.settings().scanColor.faceFill().edit("true");
                    });
            context.waitTicks(1);
            context.takeScreenshot("pocket-scan-through-wall-faces");
            context.runOnClient(
                    client -> {
                        PocketClient.settings().scanColor.faceFill().edit("false");
                    });
            context.runOnClient(client -> PocketClient.settings().scanColor.edit("#55FFFF"));
            context.waitTicks(3);
            context.takeScreenshot("pocket-scan-color");
            context.runOnClient(
                    client -> {
                        if (client.gui.hud.isHidden()) client.gui.hud.toggle();
                    });

            // Coordinate queries retain untouched chunks, both for partially and fully unloaded
            // areas.
            game.getServer()
                    .runOnServer(
                            server -> {
                                server.overworld()
                                        .setBlock(
                                                new BlockPos(0, 30, 0),
                                                Blocks.DIAMOND_ORE.defaultBlockState(),
                                                3);
                                server.overworld()
                                        .setBlock(
                                                new BlockPos(512, 30, 0),
                                                Blocks.DIAMOND_ORE.defaultBlockState(),
                                                3);
                                server.overworld()
                                        .setBlock(
                                                new BlockPos(1024, 30, 0),
                                                Blocks.DIAMOND_ORE.defaultBlockState(),
                                                3);
                                server.overworld()
                                        .setBlock(
                                                new BlockPos(1024, 30, 1),
                                                Blocks.DIAMOND_ORE.defaultBlockState(),
                                                3);
                                server.overworld()
                                        .setBlock(
                                                new BlockPos(1040, 30, 0),
                                                Blocks.EMERALD_ORE.defaultBlockState(),
                                                3);
                            });
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            client.level
                                    .getBlockState(new BlockPos(0, 30, 0))
                                    .is(Blocks.DIAMOND_ORE));
            context.runOnClient(
                    client ->
                            check(
                                    client.level
                                                    .getChunkSource()
                                                    .getChunk(64, 0, ChunkStatus.FULL, false)
                                            == null,
                                    "The remote fixture must be unloaded on the client"));
            var hud = PocketClient.settings();
            context.runOnClient(
                    client -> {
                        hud.minimapCorner.edit(PocketSettings.MINIMAP_TOP_RIGHT);
                        hud.minimap.edit("true");
                    });
            context.waitFor(
                    client ->
                            MinimapHud.progressTop(client) > BlockScanner.effectRowsBottom(client),
                    100);
            int[] beforeScan = new int[1];
            context.runOnClient(client -> beforeScan[0] = MinimapHud.progressTop(client));
            command(context, "pocket scan diamond_ore 0 30 0 1024 30 0");
            done(context);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 5
                                            && PocketClient.scans().pendingChunks() > 0,
                                    "Partly unloaded areas must scan their loaded portion and retain the rest"));
            context.waitFor(client -> PocketClient.scans().hudBottom() > beforeScan[0], 100);
            context.takeScreenshot("scan-below-minimap");
            context.runOnClient(
                    client -> {
                        check(
                                MinimapHud.progressTop(client) == beforeScan[0],
                                "Pending chunks must leave the minimap in place");
                        hud.minimap.reset();
                        hud.minimapCorner.reset();
                    });
            command(context, "pocket scan emerald_ore 1024 30 0 1040 30 0");
            done(context);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 5
                                            && PocketClient.scans().pendingChunks() >= 2,
                                    "A fully unloaded area must remain pending without adding imaginary blocks"));
            game.getServer().runCommand("tp @a 1024 5 0");
            context.waitFor(
                    client ->
                            PocketClient.scans().contains(new BlockPos(1024, 30, 0))
                                    && PocketClient.scans().contains(new BlockPos(1040, 30, 0)),
                    300);
            done(context);
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().markedCount() == 7,
                                "Loading the areas must add both requested block types");
                        check(
                                !PocketClient.scans().contains(new BlockPos(1024, 30, 1)),
                                "Deferred scans must still respect the exact area bounds");
                    });
            set(game, new BlockPos(1024, 30, 0), "air");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(client -> !PocketClient.scans().contains(new BlockPos(1024, 30, 0)));
            set(game, new BlockPos(1024, 30, 0), "diamond_ore");
            game.getConnection().waitForClientboundPackets();
            game.getServer().runCommand("tp @a 0 5 0");
            context.waitFor(
                    client ->
                            client.level.getChunkSource().getChunk(64, 0, ChunkStatus.FULL, false)
                                    == null,
                    300);
            game.getServer().runCommand("tp @a 1024 5 0");
            context.waitFor(
                    client ->
                            client.level
                                    .getBlockState(new BlockPos(1024, 30, 0))
                                    .is(Blocks.DIAMOND_ORE),
                    300);
            done(context);
            context.runOnClient(
                    client ->
                            check(
                                    !PocketClient.scans().contains(new BlockPos(1024, 30, 0))
                                            && PocketClient.scans().markedCount() == 6,
                                    "Already checked chunks must not remark broken/replaced blocks on a reload"));
            game.getServer().runCommand("tp @a 0 5 0");
            context.waitFor(client -> client.player.getX() < 1, 300);
            context.runOnClient(
                    client -> {
                        PocketClient.scans().flush();
                        try (ScanStore disk =
                                new ScanStore(
                                        Pocket.configDir().resolve("scans"),
                                        message -> {
                                            throw new AssertionError(message);
                                        })) {
                            var state = disk.loadState(BlockScanner.worldKey(client));
                            check(
                                    !state.pending().isEmpty(),
                                    "Remaining area work must be saved for relogs");
                            check(
                                    state.pending().stream()
                                            .allMatch(area -> !area.checkedChunks().isEmpty()),
                                    "Checked chunks must be persisted to prevent repeat scans");
                        }
                    });

            game.getServer().runCommand("execute as @a in minecraft:the_nether run tp @s 0 80 0");
            context.waitFor(
                    client ->
                            client.level
                                            .dimension()
                                            .identifier()
                                            .toString()
                                            .equals("minecraft:the_nether")
                                    && client.level
                                                    .getChunkSource()
                                                    .getChunk(0, 0, ChunkStatus.FULL, false)
                                            != null,
                    300);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 0,
                                    "Overworld marks must not appear in the Nether"));
            game.getServer()
                    .runCommand(
                            "execute in minecraft:the_nether run setblock 0 80 4 ancient_debris");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            client.level
                                    .getBlockState(new BlockPos(0, 80, 4))
                                    .is(Blocks.ANCIENT_DEBRIS));
            command(context, "pocket scan ancient_debris 0 80 4 0 80 4");
            done(context);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 1,
                                    "Each dimension must have its own marks"));
            game.getServer().runCommand("execute as @a in minecraft:overworld run tp @s 0 5 0 0 0");
            context.waitFor(
                    client ->
                            client.level
                                    .dimension()
                                    .identifier()
                                    .toString()
                                    .equals("minecraft:overworld"),
                    300);
            context.waitTicks(2);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 6,
                                    "Returning to a dimension must restore its marks"));
        }
        context.waitFor(client -> client.level == null);
        try (TestSingleplayerContext other = context.worldBuilder().create()) {
            other.getConnection().waitForChunksDownload();
            context.waitTicks(2);
            context.runOnClient(
                    client -> {
                        check(
                                !key.equals(BlockScanner.worldKey(client)),
                                "Different saves must have distinct identities");
                        check(
                                PocketClient.scans().markedCount() == 0,
                                "Marks must not leak into another singleplayer world");
                    });
        }
        try (TestSingleplayerContext reopened = save.open()) {
            reopened.getConnection().waitForChunksDownload();
            context.waitTicks(2);
            context.runOnClient(
                    client -> {
                        check(
                                key.equals(BlockScanner.worldKey(client)),
                                "Relogging must resolve the same saved-world identity");
                        check(
                                PocketClient.scans().markedCount() == 6
                                        && PocketClient.scans().contains(new BlockPos(0, 6, 8)),
                                "Relogging must restore marks");
                        check(
                                PocketClient.scans()
                                                .summary(client)
                                                .dimensions()
                                                .get("minecraft:overworld")
                                                .get("minecraft:diamond_ore")
                                        == 4,
                                "Relogging must restore per-type counts as well");
                    });
            reopened.getServer().runCommand("tp @a 512 5 0");
            context.waitFor(client -> PocketClient.scans().contains(new BlockPos(512, 30, 0)), 300);
            done(context);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 7,
                                    "Deferred coordinates must resume after a relog when another part loads"));
            command(context, "pocket scan emerald_ore 2048 30 0 2048 30 0");
            done(context);
            GameTestSupport.deleteScans(context);
            context.waitTicks(2);
            context.runOnClient(client -> PocketClient.scans().flush());
            context.runOnClient(
                    client -> {
                        try (ScanStore disk =
                                new ScanStore(
                                        Pocket.configDir().resolve("scans"),
                                        message -> {
                                            throw new AssertionError(message);
                                        })) {
                            check(
                                    disk.loadState(key).marks().isEmpty()
                                            && disk.loadState(key).pending().isEmpty(),
                                    "Clear must remove both marks and pending work in every dimension");
                        }
                    });
            reopened.getServer()
                    .runOnServer(
                            server ->
                                    server.overworld()
                                            .setBlock(
                                                    new BlockPos(2048, 30, 0),
                                                    Blocks.EMERALD_ORE.defaultBlockState(),
                                                    3));
            reopened.getServer().runCommand("tp @a 2048 5 0");
            context.waitFor(
                    client ->
                            client.level
                                    .getBlockState(new BlockPos(2048, 30, 0))
                                    .is(Blocks.EMERALD_ORE),
                    300);
            done(context);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 0
                                            && PocketClient.scans().pendingChunks() == 0,
                                    "Loading a cleared area must not add marks"));
        }
        try (TestSingleplayerContext reopened = save.open()) {
            reopened.getConnection().waitForChunksDownload();
            context.waitTicks(2);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 0,
                                    "Clear must stay cleared after a relog"));
        }
        context.runOnClient(
                client -> {
                    PocketClient.settings().rangeThroughWalls.reset();
                    PocketClient.settings().scanColor.reset();
                });
        new SavedScansGameTest().runTest(context);
    }

    /** Requires {@code count} scans of only {@code pos}, each with its block marked. */
    private static void checkScansOf(
            ClientGameTestContext context, BlockPos pos, int count, String message) {
        context.runOnClient(
                client ->
                        check(
                                PocketClient.scans().savedScans(client).stream()
                                                .filter(
                                                        scan ->
                                                                BlockScanner.Bounds.between(
                                                                                        pos, pos)
                                                                                .equals(
                                                                                        scan
                                                                                                .bounds())
                                                                        && scan.marks() == 1)
                                                .count()
                                        == count,
                                message));
    }

    private static void command(ClientGameTestContext context, String command) {
        context.runOnClient(client -> client.player.connection.sendCommand(command));
    }

    private static void done(ClientGameTestContext context) {
        context.waitFor(
                client -> {
                    check(
                            PocketClient.scans().capturedSections() <= 64,
                            "Capture must stop before the shared palette budget is exceeded");
                    return !PocketClient.scans().busy();
                },
                300);
    }

    private static void set(TestSingleplayerContext game, BlockPos pos, String block) {
        game.getServer()
                .runCommand(
                        "setblock "
                                + pos.getX()
                                + " "
                                + pos.getY()
                                + " "
                                + pos.getZ()
                                + " "
                                + block);
    }

    private static void testPendingLoadAndColorInvalidation(ClientGameTestContext context) {
        Path directory;
        try {
            directory = Files.createTempDirectory("pocket-scan-review");
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
        var loading = new CompletableFuture<ScanStore.State>();
        var store = new ScanStore(directory, message -> {});
        var scanner = new BlockScanner(store, PocketClient.settings(), key -> loading);
        long affected = SectionPos.asLong(1000, 5, 1000);
        long unrelated = SectionPos.asLong(1001, 5, 1000);
        try {
            context.runOnClient(
                    client -> {
                        check(
                                scanner.readiness(client) == BlockScanner.Readiness.LOADING,
                                "Held loads must remain pending");
                        var result = scanner.start(client, Set.of(Blocks.STONE), null);
                        check(
                                !result.accepted()
                                        && result.status() == BlockScanner.StartStatus.LOADING,
                                "A start during loading must return without waiting");
                        check(
                                scanner.savedScans(client).isEmpty()
                                        && scanner.summary(client).total() == 0,
                                "Saved scans/list must return promptly without adopting incomplete data");
                        check(
                                !loading.isDone(),
                                "Commands must not require the held load to finish");
                    });
            var state = ScanStore.State.empty();
            var stone = new BitSet();
            stone.set(0);
            var dirt = new BitSet();
            dirt.set(1);
            String dimension = "minecraft:overworld";
            state.marks().put(dimension, new HashMap<>(Map.of(affected, stone, unrelated, dirt)));
            state.types()
                    .put(
                            dimension,
                            new HashMap<>(
                                    Map.of(
                                            affected,
                                                    new HashMap<>(Map.of("minecraft:stone", stone)),
                                            unrelated,
                                                    new HashMap<>(
                                                            Map.of("minecraft:dirt", dirt)))));
            state.scans()
                    .put(
                            dimension,
                            new ScanStore.ScanInfo(
                                    dimension,
                                    "minecraft:stone,minecraft:dirt",
                                    0,
                                    16000,
                                    80,
                                    16000,
                                    16031,
                                    95,
                                    16015,
                                    false));
            loading.complete(state);
            context.waitFor(
                    client -> {
                        scanner.tick(client);
                        return scanner.available(client) && !scanner.busy();
                    });
            var before = context.computeOnClient(client -> scanner.mesh(unrelated));
            check(before != null, "The unrelated section must have cached geometry");
            context.runOnClient(
                    client ->
                            scanner.setColor(
                                    client,
                                    new BlockScanner.ScanId(
                                            BlockScanner.worldKey(client), dimension),
                                    "minecraft:stone",
                                    0xFF123456));
            context.waitFor(
                    client -> {
                        scanner.tick(client);
                        return !scanner.busy();
                    });
            context.runOnClient(
                    client -> {
                        check(
                                scanner.mesh(unrelated) == before,
                                "A color change must preserve unrelated geometry");
                        check(
                                scanner.mesh(affected).getFirst().color() == 0xFF123456,
                                "The affected section must use the new color");
                        var empty =
                                scanner.start(
                                        client,
                                        Set.of(Blocks.STONE),
                                        new BlockScanner.Bounds(
                                                16000, 80, 16000, 16015, 95, 16015));
                        check(
                                empty.accepted()
                                        && empty.chunks() == 0
                                        && scanner.pendingChunks() == 1,
                                "A zero-loaded-chunk area must still be accepted and deferred");
                    });
        } finally {
            context.runOnClient(client -> scanner.close());
            try (var paths = Files.walk(directory)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                    Files.delete(path);
            } catch (IOException exception) {
                throw new AssertionError(exception);
            }
        }
    }

    /**
     * An area scan limited to some of its chunks (a map selection) never searches the others: they
     * count as checked from the start, also once the scan is saved and loaded again.
     */
    private static void testChunkFilter(ClientGameTestContext context) {
        Path directory;
        try {
            directory = Files.createTempDirectory("pocket-scan-chunks");
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
        // The stone floor at y=4 spans chunks x -1 to 0 and z -1 to 1; two of the six are searched:
        // 9 by 16 blocks of it in chunk (0, 0) and 8 by 1 in chunk (-1, 1).
        var floor = new BlockScanner.Bounds(-8, 4, -4, 8, 4, 16);
        LongSet chosen = LongSet.of(ChunkPos.pack(0, 0), ChunkPos.pack(-1, 1));
        ScanSelection stone = ScanSelection.all(Set.of(Blocks.STONE));
        int expected = 9 * 16 + 8;
        var scanner =
                new BlockScanner(new ScanStore(directory, message -> {}), PocketClient.settings());
        try {
            waitAvailable(context, scanner);
            context.runOnClient(
                    client -> {
                        long[] empty = scanner.storageUsage();
                        // The four chunks left out are saved with the scan; they do not fit.
                        scanner.storageLimits(empty[0] + 4, Long.MAX_VALUE);
                        check(
                                scanner.start(
                                                        client,
                                                        stone,
                                                        floor,
                                                        "minecraft:stone",
                                                        chosen::contains)
                                                .status()
                                        == BlockScanner.StartStatus.STORAGE_FULL,
                                "A scan must not start when the chunks it skips do not fit");
                        scanner.storageLimits(Long.MAX_VALUE, Long.MAX_VALUE);
                        check(
                                scanner.start(
                                                client,
                                                stone,
                                                floor,
                                                "minecraft:stone",
                                                chosen::contains)
                                        .accepted(),
                                "A scan of some chunks of an area must start");
                    });
            context.waitFor(
                    client -> {
                        scanner.tick(client);
                        return !scanner.busy();
                    },
                    300);
            context.runOnClient(
                    client -> {
                        var scan = scanner.savedScans(client).getFirst();
                        check(
                                scan.marks() == expected,
                                "Only the chosen chunks must be searched: " + scan.marks());
                        check(
                                scan.pendingChunks() == 0,
                                "The chunks left out must count as checked: "
                                        + scan.pendingChunks());
                    });
        } finally {
            context.runOnClient(client -> scanner.close());
        }
        var reopened =
                new BlockScanner(new ScanStore(directory, message -> {}), PocketClient.settings());
        try {
            waitAvailable(context, reopened);
            context.waitFor(
                    client -> {
                        reopened.tick(client);
                        return !reopened.busy();
                    },
                    300);
            context.runOnClient(
                    client -> {
                        var scan = reopened.savedScans(client).getFirst();
                        check(
                                scan.marks() == expected && scan.pendingChunks() == 0,
                                "Loaded again, the chunks left out must stay unsearched: "
                                        + scan.marks()
                                        + " marks, "
                                        + scan.pendingChunks()
                                        + " pending");
                    });
        } finally {
            context.runOnClient(client -> reopened.close());
            try (var paths = Files.walk(directory)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                    Files.delete(path);
            } catch (IOException exception) {
                throw new AssertionError(exception);
            }
        }
    }

    private static void waitAvailable(ClientGameTestContext context, BlockScanner scanner) {
        context.waitFor(
                client -> {
                    scanner.tick(client);
                    return scanner.available(client);
                });
    }

    /** Scans pause before a save could exceed the file limits, keep marks, then resume. */
    private static void testStorageLimit(ClientGameTestContext context) {
        Path directory;
        try {
            directory = Files.createTempDirectory("pocket-scan-storage");
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
        var scanner =
                new BlockScanner(new ScanStore(directory, message -> {}), PocketClient.settings());
        // The stone floor at y=4 spans six chunks, one section each.
        var floor = new BlockScanner.Bounds(-8, 4, -4, 8, 4, 16);
        try {
            context.waitFor(
                    client -> {
                        scanner.tick(client);
                        return scanner.available(client);
                    });
            context.runOnClient(
                    client -> {
                        long[] empty = scanner.storageUsage();
                        // Room for the scan's metadata and about one section of marks.
                        scanner.storageLimits(empty[0] + 8, Long.MAX_VALUE);
                        check(
                                scanner.start(client, Set.of(Blocks.STONE), floor).accepted(),
                                "A scan must start below the storage limit");
                    });
            context.waitFor(
                    client -> {
                        scanner.tick(client);
                        return !scanner.busy();
                    });
            context.runOnClient(
                    client -> {
                        var scan = scanner.savedScans(client).getFirst();
                        check(
                                scan.marks() > 0 && scan.marks() < 17 * 21,
                                "A paused scan must keep the marks found so far: " + scan.marks());
                        check(
                                scan.pendingChunks() > 0,
                                "A paused area scan must keep its unchecked chunks");
                        check(
                                scanner.checkStart(client) == BlockScanner.StartStatus.STORAGE_FULL,
                                "New scans must be refused while storage is full");
                        scanner.storageLimits(Long.MAX_VALUE, Long.MAX_VALUE);
                    });
            context.waitFor(
                    client -> {
                        scanner.tick(client);
                        var scans = scanner.savedScans(client);
                        return !scanner.busy()
                                && scans.size() == 1
                                && scans.getFirst().pendingChunks() == 0;
                    },
                    300);
            context.runOnClient(
                    client ->
                            check(
                                    scanner.savedScans(client).getFirst().marks() == 17 * 21
                                            && !scanner.savedScans(client).getFirst().stopped(),
                                    "Freed storage must resume the paused area to completion"));
            context.runOnClient(
                    client -> {
                        var id = scanner.savedScans(client).getFirst().id();
                        String stone = "minecraft:stone";
                        int unset = scanner.color(id, stone);
                        long[] used = scanner.storageUsage();
                        scanner.storageLimits(used[0] - ScanStore.ENTRY_HEADROOM, Long.MAX_VALUE);
                        scanner.setColor(client, id, stone, 0xFF123456);
                        check(
                                scanner.color(id, stone) == unset,
                                "A new color must not push the library past the file format's limit");
                        scanner.storageLimits(used[0], Long.MAX_VALUE);
                        scanner.setColor(client, id, stone, 0xFF123456);
                        check(
                                scanner.color(id, stone) == 0xFF123456,
                                "Colors must stay editable while scans are paused for storage");
                        scanner.storageLimits(used[0] - ScanStore.ENTRY_HEADROOM, Long.MAX_VALUE);
                        scanner.setColor(client, id, stone, 0xFF654321);
                        check(
                                scanner.color(id, stone) == 0xFF654321,
                                "A color that is already saved must always be editable");
                        scanner.storageLimits(Long.MAX_VALUE, Long.MAX_VALUE);
                    });
            // A scan of loaded chunks has no area to resume: cut short, it reads as stopped.
            BlockScanner.ScanId[] loaded = new BlockScanner.ScanId[1];
            context.runOnClient(
                    client -> {
                        long[] used = scanner.storageUsage();
                        scanner.storageLimits(used[0] + 8, Long.MAX_VALUE);
                        var result = scanner.start(client, Set.of(Blocks.STONE), null);
                        check(
                                result.accepted(),
                                "A scan of loaded chunks must start below the storage limit");
                        loaded[0] = result.id();
                    });
            context.waitFor(
                    client -> {
                        scanner.tick(client);
                        return !scanner.busy();
                    });
            context.runOnClient(
                    client -> {
                        var scan =
                                scanner.savedScans(client).stream()
                                        .filter(saved -> saved.id().equals(loaded[0]))
                                        .findFirst()
                                        .orElseThrow();
                        check(
                                scan.marks() > 0 && scan.stopped(),
                                "A scan of loaded chunks cut short must read as stopped: " + scan);
                        scanner.storageLimits(Long.MAX_VALUE, Long.MAX_VALUE);
                        scanner.flush();
                    });
            // It still reads as stopped once the library is read again, as after rejoining.
            var reopened =
                    new BlockScanner(
                            new ScanStore(directory, message -> {}), PocketClient.settings());
            try {
                context.waitFor(
                        client -> {
                            reopened.tick(client);
                            return reopened.available(client);
                        });
                context.runOnClient(
                        client ->
                                check(
                                        reopened.savedScans(client).stream()
                                                .anyMatch(
                                                        saved ->
                                                                saved.id().equals(loaded[0])
                                                                        && saved.stopped()),
                                        "A stopped scan must still read as stopped after rejoining"));
            } finally {
                context.runOnClient(client -> reopened.close());
            }
        } finally {
            context.runOnClient(client -> scanner.close());
            try (var paths = Files.walk(directory)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                    Files.delete(path);
            } catch (IOException exception) {
                throw new AssertionError(exception);
            }
        }
    }
}
