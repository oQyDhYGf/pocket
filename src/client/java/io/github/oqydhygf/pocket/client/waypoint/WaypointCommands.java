package io.github.oqydhygf.pocket.client.waypoint;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import io.github.oqydhygf.pocket.client.scan.ScanPositions;
import io.github.oqydhygf.pocket.text.UiText;
import io.github.oqydhygf.pocket.waypoint.Waypoint;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * {@code /pocket waypoint add [<x y z> [<name>]]}: adds a waypoint in the current dimension, where
 * you stand unless a position is given (absolute, {@code ~} relative or {@code ^} local), named
 * like one added on the map unless a name is given.
 */
public final class WaypointCommands {
    private WaypointCommands() {}

    public static LiteralArgumentBuilder<FabricClientCommandSource> command(WaypointStore store) {
        return literal("waypoint")
                .executes(
                        context -> {
                            context.getSource()
                                    .sendFeedback(
                                            UiText.component(
                                                    "/pocket waypoint add [<x y z> [<name>]] adds a waypoint at your position, or at the one given."));
                            return 1;
                        })
                .then(
                        literal("add")
                                .executes(context -> add(store, context.getSource(), null, null))
                                .then(
                                        argument("position", BlockPosArgument.blockPos())
                                                .executes(
                                                        context ->
                                                                add(
                                                                        store,
                                                                        context.getSource(),
                                                                        ScanPositions.resolve(
                                                                                context,
                                                                                "position"),
                                                                        null))
                                                .then(
                                                        argument(
                                                                        "name",
                                                                        StringArgumentType
                                                                                .greedyString())
                                                                .executes(
                                                                        context ->
                                                                                add(
                                                                                        store,
                                                                                        context
                                                                                                .getSource(),
                                                                                        ScanPositions
                                                                                                .resolve(
                                                                                                        context,
                                                                                                        "position"),
                                                                                        StringArgumentType
                                                                                                .getString(
                                                                                                        context,
                                                                                                        "name"))))));
    }

    private static int add(
            WaypointStore store,
            FabricClientCommandSource source,
            @Nullable BlockPos position,
            @Nullable String name) {
        Minecraft client = source.getClient();
        if (client.player == null || client.level == null) {
            source.sendError(UiText.component("Join a world to add waypoints."));
            return 0;
        }
        if (!store.ready()) {
            source.sendError(UiText.component("Waypoints are loading. Try again shortly."));
            return 0;
        }
        BlockPos at = position != null ? position : client.player.blockPosition();
        if (!Waypoint.inWorld(at.getX(), at.getY(), at.getZ())) {
            source.sendError(UiText.component("That position is outside the world."));
            return 0;
        }
        Waypoint created =
                Waypoint.create(
                        name == null ? store.nextName() : name,
                        client.level.dimension().identifier().toString(),
                        at.getX(),
                        at.getY(),
                        at.getZ(),
                        store.nextColor());
        Waypoint added = store.add(created);
        source.sendFeedback(
                UiText.component(
                        added == created
                                ? "Added waypoint \"%s\" at %s, %s, %s."
                                : "Waypoint \"%s\" is already at %s, %s, %s.",
                        added.name(),
                        added.x(),
                        added.y(),
                        added.z()));
        return 1;
    }
}
