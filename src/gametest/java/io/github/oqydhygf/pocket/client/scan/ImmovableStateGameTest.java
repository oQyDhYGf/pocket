package io.github.oqydhygf.pocket.client.scan;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.createWorld;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.scan.ScanSnapshot;
import io.github.oqydhygf.pocket.scan.ScanStore;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.PistonType;

/** Exhaustive state audit plus live piston transitions and persistent, deferred matching. */
@SuppressWarnings("UnstableApiUsage")
public final class ImmovableStateGameTest implements FabricClientGameTest {
    private static final BlockPos NORMAL = new BlockPos(20, 16, 0);
    private static final BlockPos RETRACTED = new BlockPos(22, 16, 0);
    private static final BlockPos STICKY = new BlockPos(24, 16, 0);
    private static final BlockPos RETRACTED_STICKY = new BlockPos(26, 16, 0);
    private static final String AREA = " 20 16 0 26 16 0";

    @Override
    public void runTest(ClientGameTestContext context) {
        TestWorldSave save;
        try (TestSingleplayerContext game = createWorld(context)) {
            save = game.getWorldSave();
            context.waitFor(client -> PocketClient.scans().available(client), 300);
            audit(context);
            placePistons(game, 20);
            waitForPistons(context, 20);
            scan(context, "pocket scan #pocket:immovable" + AREA);
            checkBases(context, 20);

            // Deleting a saved search cancels all of its filtered marks and work.
            context.runOnClient(
                    client -> {
                        var scans = PocketClient.scans();
                        scans.delete(client, scans.savedScans(client).getFirst().id());
                        check(
                                !scans.contains(STICKY) && !scans.contains(NORMAL),
                                "Deleting a scan must remove its state-filtered marks");
                    });
            scan(context, "pocket scan #pocket:immovable" + AREA);
            checkBases(context, 20);
            game.getServer().runCommand("setblock 24 15 0 stone");
            context.waitFor(
                    client ->
                            !extended(client.level.getBlockState(STICKY))
                                    && !PocketClient.scans().contains(STICKY),
                    300);
            check(
                    context.computeOnClient(client -> PocketClient.scans().contains(NORMAL)),
                    "Retracting one piston must retain the other extended base");

            // An explicit type widens only that type's matches, including overlapping old marks.
            scan(context, "pocket scan #pocket:immovable,piston" + AREA);
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().contains(RETRACTED),
                                "An explicit piston ID must include its retracted state");
                        check(
                                !PocketClient.scans().contains(RETRACTED_STICKY),
                                "The sticky piston must remain state-filtered");
                    });
            game.getServer().runCommand("setblock 20 15 0 stone");
            context.waitFor(client -> !extended(client.level.getBlockState(NORMAL)), 300);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().contains(NORMAL),
                                    "An overlapping explicit scan must retain its mark after retraction"));

            GameTestSupport.deleteScans(context);
            placePistons(game, 20);
            waitForPistons(context, 20);
            // Retraction after capture must not be restored by queued section work.
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans()
                                        .start(
                                                client,
                                                selection(client.level.registryAccess()),
                                                new BlockScanner.Bounds(20, 16, 0, 26, 16, 0))
                                        .accepted(),
                                "Queue the state-filtered scan");
                    });
            context.runOnClient(
                    client ->
                            client.level.setServerVerifiedBlockState(
                                    NORMAL,
                                    Blocks.PISTON
                                            .defaultBlockState()
                                            .setValue(PistonBaseBlock.FACING, Direction.UP),
                                    19));
            done(context);
            context.runOnClient(
                    client -> {
                        check(
                                !PocketClient.scans().contains(NORMAL),
                                "Queued snapshots must not restore a now-movable base");
                        client.level.setServerVerifiedBlockState(
                                NORMAL,
                                Blocks.PISTON
                                        .defaultBlockState()
                                        .setValue(PistonBaseBlock.FACING, Direction.UP)
                                        .setValue(PistonBaseBlock.EXTENDED, true),
                                19);
                    });
            scan(context, "pocket scan #pocket:immovable" + AREA);
            checkBases(context, 20);

            placePistons(game, 4096);
            scan(context, "pocket scan #pocket:immovable 4096 16 0 4102 16 0");
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().pendingChunks() > 0,
                                "The distant state query must be deferred");
                        PocketClient.scans().flush();
                    });
        }
        try (TestSingleplayerContext game = save.open()) {
            game.getConnection().waitForChunksDownload();
            context.waitFor(client -> PocketClient.scans().available(client), 300);
            done(context);
            checkBases(context, 20);
            game.getServer().runCommand("setblock 20 15 0 stone");
            context.waitFor(
                    client ->
                            !extended(client.level.getBlockState(NORMAL))
                                    && !PocketClient.scans().contains(NORMAL),
                    300);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().contains(STICKY),
                                    "Saved state filters must survive reconnecting and preserve other marks"));

            game.getServer().runCommand("tp @a 4096 20 0");
            game.getConnection().waitForChunksDownload();
            context.waitFor(
                    client ->
                            PocketClient.scans().contains(new BlockPos(4096, 16, 0))
                                    && PocketClient.scans().contains(new BlockPos(4100, 16, 0)),
                    600);
            done(context);
            checkBases(context, 4096);
            GameTestSupport.deleteScans(context);
        }
    }

    private static ScanSelection selection(HolderLookup.Provider registries) {
        try {
            return new BlockListArgument(registries).parseQuery("#pocket:immovable").selection();
        } catch (CommandSyntaxException exception) {
            throw new AssertionError(exception);
        }
    }

    private static void audit(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var lookup = client.level.registryAccess().lookupOrThrow(Registries.BLOCK);
                    ScanSelection selection = selection(client.level.registryAccess());
                    List<BlockState> states = new ArrayList<>();
                    List<String> formerlyMissed = new ArrayList<>();
                    int blocks = 0;
                    for (var holder : lookup.listElements().toList()) {
                        var block = holder.value();
                        states.addAll(block.getStateDefinition().getPossibleStates());
                        if (selection.blocks().contains(block)
                                && !selection.matches(block.defaultBlockState()))
                            formerlyMissed.add(holder.key().identifier().toString());
                        blocks++;
                    }
                    boolean[] expected = new boolean[states.size()];
                    int blockers = 0;
                    for (int i = 0; i < states.size(); i++) {
                        BlockState state = states.get(i);
                        for (Direction direction : Direction.values()) {
                            boolean blocked =
                                    !PistonBaseBlock.isPushable(
                                            state,
                                            client.level,
                                            new BlockPos(0, 16, 0),
                                            direction,
                                            true,
                                            direction);
                            check(
                                    selection.matches(state) == blocked,
                                    "Immovable matching must agree with native piston rules for "
                                            + state
                                            + " towards "
                                            + direction);
                            expected[i] = blocked;
                        }
                        if (expected[i]) blockers++;
                    }
                    var data = ScanStore.State.empty();
                    var world =
                            new ScanWorld(
                                    "audit",
                                    new ScanWorld.Loaded(
                                            data,
                                            new ScanSnapshot.Source(Map.of(), Map.of(), Map.of())));
                    var work = new ScanWork(world, "audit", selection, null, null, false);
                    var template = client.level.getChunkAt(BlockPos.ZERO).getSection(0).getStates();
                    for (int offset = 0; offset < states.size(); offset += 4096) {
                        var palette = template.copy();
                        for (int index = 0; index < 4096; index++)
                            palette.set(
                                    index & 15,
                                    index >> 8,
                                    index >> 4 & 15,
                                    offset + index < states.size()
                                            ? states.get(offset + index)
                                            : Blocks.AIR.defaultBlockState());
                        long key = SectionPos.asLong(offset / 4096, 0, 0);
                        var section = new ScanWork.Section(key, palette);
                        while (!work.advanceSection(section)) {}
                        BitSet marks =
                                world.data
                                        .getOrDefault("audit", Map.of())
                                        .getOrDefault(key, new BitSet());
                        BitSet filtered =
                                world.immovableMarks
                                        .getOrDefault("audit", Map.of())
                                        .getOrDefault(key, new BitSet());
                        for (int index = 0;
                                index < 4096 && offset + index < states.size();
                                index++) {
                            check(
                                    marks.get(index) == expected[offset + index],
                                    "The actual scan must match native rules for "
                                            + states.get(offset + index));
                            check(
                                    filtered.get(index) == expected[offset + index],
                                    "Every immovable-only mark must retain its state filter");
                        }
                    }
                    check(
                            work.found == blockers,
                            "The exhaustive scan must find exactly the immovable states");
                    Pocket.LOGGER.info(
                            "Immovable audit: {} blocks, {} states, {} blocked states; default-state omissions: {}",
                            blocks,
                            states.size(),
                            blockers,
                            formerlyMissed);
                });
    }

    private static void placePistons(TestSingleplayerContext game, int x) {
        game.getServer()
                .runOnServer(
                        server -> {
                            var level = server.overworld();
                            for (int i = 0; i < 4; i++) {
                                BlockPos pos = new BlockPos(x + i * 2, 16, 0);
                                boolean extended = i % 2 == 0, sticky = i >= 2;
                                level.setBlock(
                                        pos.below(),
                                        (extended ? Blocks.REDSTONE_BLOCK : Blocks.STONE)
                                                .defaultBlockState(),
                                        18);
                                level.setBlock(
                                        pos,
                                        (sticky ? Blocks.STICKY_PISTON : Blocks.PISTON)
                                                .defaultBlockState()
                                                .setValue(PistonBaseBlock.FACING, Direction.UP)
                                                .setValue(PistonBaseBlock.EXTENDED, extended),
                                        18);
                                level.setBlock(
                                        pos.above(),
                                        extended
                                                ? Blocks.PISTON_HEAD
                                                        .defaultBlockState()
                                                        .setValue(
                                                                PistonHeadBlock.FACING,
                                                                Direction.UP)
                                                        .setValue(
                                                                PistonHeadBlock.TYPE,
                                                                sticky
                                                                        ? PistonType.STICKY
                                                                        : PistonType.DEFAULT)
                                                : Blocks.AIR.defaultBlockState(),
                                        18);
                            }
                        });
        game.getConnection().waitForClientboundPackets();
    }

    private static boolean extended(BlockState state) {
        return (state.is(Blocks.PISTON) || state.is(Blocks.STICKY_PISTON))
                && state.getValue(PistonBaseBlock.EXTENDED);
    }

    private static void waitForPistons(ClientGameTestContext context, int x) {
        context.waitFor(
                client ->
                        extended(client.level.getBlockState(new BlockPos(x, 16, 0)))
                                && extended(client.level.getBlockState(new BlockPos(x + 4, 16, 0))),
                300);
    }

    private static void checkBases(ClientGameTestContext context, int x) {
        context.runOnClient(
                client -> {
                    for (int i = 0; i < 4; i++)
                        check(
                                PocketClient.scans().contains(new BlockPos(x + i * 2, 16, 0))
                                        == (i % 2 == 0),
                                "Only extended piston bases must match at " + (x + i * 2));
                });
    }

    private static void command(ClientGameTestContext context, String command) {
        context.runOnClient(client -> client.player.connection.sendCommand(command));
    }

    private static void scan(ClientGameTestContext context, String command) {
        command(context, command);
        done(context);
    }

    private static void done(ClientGameTestContext context) {
        context.waitFor(client -> !PocketClient.scans().busy(), 300);
    }
}
