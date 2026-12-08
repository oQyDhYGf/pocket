package io.github.oqydhygf.pocket.map;

import java.util.Optional;
import java.util.stream.Collectors;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.jspecify.annotations.Nullable;

/**
 * Converts block words ({@link SurfaceData#packBlock}) to and from names for saved map tiles.
 *
 * <p>Runtime block state and biome IDs depend on the installed mods and the server's registries, so
 * tile files store a palette of {@code namespace:block[property=value,...]} strings and biome names
 * instead, and map them back to IDs when loaded.
 */
public final class SurfaceNames {
    /** Biome name/ID mapping for the world a tile store belongs to. */
    public interface Biomes {
        /** Registry ID for a biome name, or -1 when unknown. */
        int id(String name);

        /** Name for a biome registry ID, or {@code null} when unknown. */
        @Nullable String name(int id);
    }

    /** No biome registry available: biomes are dropped when saving and unknown when loading. */
    public static final Biomes NO_BIOMES =
            new Biomes() {
                @Override
                public int id(String name) {
                    return -1;
                }

                @Override
                public @Nullable String name(int id) {
                    return null;
                }
            };

    private SurfaceNames() {}

    /** Serializes a global block state ID, or returns {@code ""} when it is unknown. */
    public static String stateName(int stateId) {
        if (stateId <= 0) return "";
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        if (state == null) return "";
        StringBuilder name =
                new StringBuilder(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
        String values =
                state.getValues().map(Property.Value::toString).collect(Collectors.joining(","));
        if (!values.isEmpty()) name.append('[').append(values).append(']');
        return name.toString();
    }

    /** Parses a name written by {@link #stateName}; returns 0 when the block no longer exists. */
    public static int stateId(String name) {
        if (name == null || name.isEmpty()) return 0;
        int bracket = name.indexOf('[');
        String blockName = bracket < 0 ? name : name.substring(0, bracket);
        Identifier id = Identifier.tryParse(blockName);
        if (id == null) return 0;
        Optional<Block> block = BuiltInRegistries.BLOCK.getOptional(id);
        if (block.isEmpty()) return 0;
        BlockState state = block.get().defaultBlockState();
        if (bracket >= 0 && name.endsWith("]")) {
            String props = name.substring(bracket + 1, name.length() - 1);
            for (String pair : props.split(",")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                Property<?> property =
                        block.get().getStateDefinition().getProperty(pair.substring(0, eq));
                if (property == null) continue;
                state = withValue(state, property, pair.substring(eq + 1));
            }
        }
        return Math.max(0, Block.getId(state));
    }

    private static <T extends Comparable<T>> BlockState withValue(
            BlockState state, Property<T> property, String value) {
        return property.getValue(value).map(v -> state.setValue(property, v)).orElse(state);
    }
}
