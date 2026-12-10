package io.github.oqydhygf.pocket.map;

import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.material.MapColor;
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

    /** Block state name/ID mapping that tile block words are numbered by. */
    public interface Blocks {
        /** Name for a block state ID, or {@code ""} when unknown. */
        String name(int stateId);

        /** Block state ID for a name, or 0 when the block no longer exists. */
        int id(String name);

        /**
         * The {@link MapColor} ID (0 to 63) a block state is sampled with, 0 when it has none or is
         * unknown. Saved tiles keep it beside each state's name, to tell their colors from.
         */
        default int mapColor(int stateId) {
            return mapColorOf(parseState(name(stateId)));
        }
    }

    /** The numbering in use right now, which Fabric changes on joining and leaving servers. */
    public static final Blocks CURRENT =
            new Blocks() {
                @Override
                public String name(int stateId) {
                    return stateName(stateId);
                }

                @Override
                public int id(String name) {
                    return stateId(name);
                }

                @Override
                public int mapColor(int stateId) {
                    return stateId <= 0 ? 0 : mapColorOf(Block.BLOCK_STATE_REGISTRY.byId(stateId));
                }
            };

    // More names than any game has block states: only junk could grow the cache further.
    private static final int MAX_PARSED_NAMES = 1 << 20;

    private SurfaceNames() {}

    /**
     * Keeps the block state numbering in use now. Fabric numbers states anew on joining a server
     * whose blocks are numbered differently, and back on leaving, so tiles sampled under one
     * numbering are saved (on another thread, maybe after leaving) through this copy of it.
     */
    public static Blocks fixedBlocks() {
        int size = Block.BLOCK_STATE_REGISTRY.size();
        BlockState[] byId = new BlockState[size];
        Reference2IntOpenHashMap<BlockState> ids = new Reference2IntOpenHashMap<>(size);
        for (int id = 1; id < size; id++) {
            BlockState state = Block.BLOCK_STATE_REGISTRY.byId(id);
            byId[id] = state;
            if (state != null) ids.putIfAbsent(state, id);
        }
        // Every tile load and save names the same few hundred states again, so each is worked
        // out once. Names are immutable, so threads may share them without locking.
        String[] names = new String[size];
        ConcurrentHashMap<String, Integer> parsed = new ConcurrentHashMap<>();
        return new Blocks() {
            @Override
            public String name(int stateId) {
                if (stateId <= 0 || stateId >= byId.length) return "";
                String name = names[stateId];
                if (name == null) names[stateId] = name = stateName(byId[stateId]);
                return name;
            }

            @Override
            public int id(String name) {
                Integer known = parsed.get(name);
                if (known != null) return known;
                BlockState state = parseState(name);
                int id = state == null ? 0 : ids.getInt(state);
                // Bounded by the names saved tiles hold: every state, plus a few of removed mods.
                if (parsed.size() < MAX_PARSED_NAMES) parsed.put(name, id);
                return id;
            }

            @Override
            public int mapColor(int stateId) {
                return stateId <= 0 || stateId >= byId.length ? 0 : mapColorOf(byId[stateId]);
            }
        };
    }

    /** Serializes a global block state ID, or returns {@code ""} when it is unknown. */
    public static String stateName(int stateId) {
        return stateId <= 0 ? "" : stateName(Block.BLOCK_STATE_REGISTRY.byId(stateId));
    }

    private static String stateName(@Nullable BlockState state) {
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
        BlockState state = parseState(name);
        return state == null ? 0 : Math.max(0, Block.getId(state));
    }

    private static @Nullable BlockState parseState(@Nullable String name) {
        if (name == null || name.isEmpty()) return null;
        int bracket = name.indexOf('[');
        String blockName = bracket < 0 ? name : name.substring(0, bracket);
        Identifier id = Identifier.tryParse(blockName);
        if (id == null) return null;
        Optional<Block> block = BuiltInRegistries.BLOCK.getOptional(id);
        if (block.isEmpty()) return null;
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
        return state;
    }

    /** The map color ID a state is sampled with (see {@link SurfaceData}), 0 for none. */
    private static int mapColorOf(@Nullable BlockState state) {
        if (state == null) return 0;
        try {
            return state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).id;
        } catch (RuntimeException exception) {
            // A block whose color needs a level: told apart per column instead.
            return 0;
        }
    }

    private static <T extends Comparable<T>> BlockState withValue(
            BlockState state, Property<T> property, String value) {
        return property.getValue(value).map(v -> state.setValue(property, v)).orElse(state);
    }
}
