package io.github.oqydhygf.pocket.client.scan;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import io.github.oqydhygf.pocket.scan.ScanPresetStore;
import io.github.oqydhygf.pocket.text.UiText;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.network.chat.Component;

public final class BlockScanCommands {
    private static final DynamicCommandExceptionType UNKNOWN_PRESET =
            new DynamicCommandExceptionType(
                    name -> UiText.component("Unknown scan preset: %s", name));

    private BlockScanCommands() {}

    public static LiteralArgumentBuilder<FabricClientCommandSource> command(
            BlockScanner scans, ScanPresetStore presets, CommandBuildContext access) {
        BlockListArgument blocks = new BlockListArgument(access);
        return literal("scan")
                .executes(
                        context -> {
                            context.getSource()
                                    .sendFeedback(
                                            UiText.component(
                                                    "/pocket scan <preset name or block IDs/#tags> [<start x y z> <end x y z>] | list. Manage scans and presets in Saved scans."));
                            return 1;
                        })
                .then(
                        literal("list")
                                .executes(
                                        context -> {
                                            if (!ready(scans, context.getSource())) return 0;
                                            var summary =
                                                    scans.summary(context.getSource().getClient());
                                            context.getSource()
                                                    .sendFeedback(
                                                            UiText.component(
                                                                    "%s marked blocks; %s chunks pending.",
                                                                    summary.total(),
                                                                    summary.pendingChunks()));
                                            summary.dimensions()
                                                    .forEach(
                                                            (dimension, counts) -> {
                                                                context.getSource()
                                                                        .sendFeedback(
                                                                                Component.literal(
                                                                                                dimension)
                                                                                        .withStyle(
                                                                                                ChatFormatting
                                                                                                        .AQUA));
                                                                counts.forEach(
                                                                        (block, count) ->
                                                                                context.getSource()
                                                                                        .sendFeedback(
                                                                                                Component
                                                                                                        .literal(
                                                                                                                "  "
                                                                                                                        + block
                                                                                                                        + ": "
                                                                                                                        + count)
                                                                                                        .withStyle(
                                                                                                                count
                                                                                                                                > 0
                                                                                                                        ? ChatFormatting
                                                                                                                                .WHITE
                                                                                                                        : ChatFormatting
                                                                                                                                .GRAY)));
                                                            });
                                            return 1;
                                        }))
                .then(
                        argument("targets", new ScanTargetArgument(blocks, presets))
                                .executes(context -> scan(scans, blocks, presets, context, false))
                                .then(
                                        argument("start", BlockPosArgument.blockPos())
                                                .then(
                                                        argument("end", BlockPosArgument.blockPos())
                                                                .executes(
                                                                        context ->
                                                                                scan(
                                                                                        scans,
                                                                                        blocks,
                                                                                        presets,
                                                                                        context,
                                                                                        true)))));
    }

    private static int scan(
            BlockScanner scans,
            BlockListArgument blocks,
            ScanPresetStore presets,
            CommandContext<FabricClientCommandSource> context,
            boolean area)
            throws CommandSyntaxException {
        var target = context.getArgument("targets", ScanTargetArgument.Target.class);
        ScanSelection selection;
        String query;
        if (target.preset() == null) {
            selection = target.blocks().selection();
            query = target.blocks().query();
        } else {
            String presetQuery = presets.presets().get(target.preset());
            if (presetQuery == null) throw UNKNOWN_PRESET.create(target.preset());
            selection = blocks.parseQuery(presetQuery).selection();
            query = target.preset();
        }
        if (selection.blocks().isEmpty()) {
            context.getSource().sendError(UiText.component("No blocks match this search."));
            return 0;
        }
        var bounds =
                area
                        ? BlockScanner.Bounds.between(
                                ScanPositions.resolve(context, "start"),
                                ScanPositions.resolve(context, "end"))
                        : null;
        BlockScanner.StartResult result =
                scans.start(context.getSource().getClient(), selection, bounds, query);
        if (!result.accepted()) {
            context.getSource().sendError(BlockScanner.startError(result.status()));
            return 0;
        }
        context.getSource()
                .sendFeedback(
                        UiText.component(
                                "Scan queued: %s loaded chunks. %s",
                                result.chunks(),
                                area
                                        ? UiText.text(
                                                "Remaining chunks will be checked when loaded.")
                                        : ""));
        return 1;
    }

    private static boolean ready(BlockScanner scans, FabricClientCommandSource source) {
        BlockScanner.Readiness status = scans.readiness(source.getClient());
        if (status == BlockScanner.Readiness.READY) return true;
        source.sendError(
                UiText.component(
                        status == BlockScanner.Readiness.LOADING
                                ? "Saved scans are loading. Try again shortly."
                                : "Join a world to manage scans."));
        return false;
    }
}
