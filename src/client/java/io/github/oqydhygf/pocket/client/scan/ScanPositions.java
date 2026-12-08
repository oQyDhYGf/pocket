package io.github.oqydhygf.pocket.client.scan;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.coordinates.LocalCoordinates;
import net.minecraft.commands.arguments.coordinates.WorldCoordinates;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

/**
 * The scan form and the scan and waypoint commands share vanilla absolute, relative and local
 * coordinate rules.
 */
public final class ScanPositions {
    private ScanPositions() {}

    public static BlockPos parse(String text, Vec3 origin, Vec2 rotation)
            throws CommandSyntaxException {
        StringReader reader = new StringReader(text);
        Coordinates coordinates = BlockPosArgument.blockPos().parse(reader);
        reader.skipWhitespace();
        if (reader.canRead())
            throw CommandSyntaxException.BUILT_IN_EXCEPTIONS
                    .dispatcherUnknownArgument()
                    .createWithContext(reader);
        return resolve(coordinates, origin, rotation);
    }

    public static BlockPos resolve(CommandContext<FabricClientCommandSource> context, String name)
            throws CommandSyntaxException {
        return resolve(
                context.getArgument(name, Coordinates.class),
                context.getSource().getPosition(),
                context.getSource().getRotation());
    }

    public static BlockPos resolve(Coordinates coordinates, Vec3 origin, Vec2 rotation)
            throws CommandSyntaxException {
        Vec3 result;
        if (coordinates instanceof WorldCoordinates world)
            result =
                    new Vec3(
                            world.x().get(origin.x),
                            world.y().get(origin.y),
                            world.z().get(origin.z));
        else if (coordinates instanceof LocalCoordinates local)
            result =
                    Vec3.applyLocalCoordinatesToRotation(
                                    rotation, new Vec3(local.left(), local.up(), local.forwards()))
                            .add(origin);
        else throw new IllegalArgumentException("Unsupported coordinates");
        BlockPos position = BlockPos.containing(result);
        if (!Level.isInSpawnableBounds(position))
            throw BlockPosArgument.ERROR_OUT_OF_BOUNDS.create();
        return position;
    }
}
