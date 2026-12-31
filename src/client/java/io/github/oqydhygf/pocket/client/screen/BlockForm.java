package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.properties.Property;
import org.jspecify.annotations.Nullable;

/**
 * A block for a command argument: its state properties, each left at the default (or "any" in a
 * filter) until chosen, and block entity data for blocks that keep some.
 */
final class BlockForm {
    /** Chosen property values by name; a property that is missing keeps its default. */
    static final class State {
        final Map<String, String> properties = new LinkedHashMap<>();
        String data = "";
    }

    private BlockForm() {}

    /** The state written in a command, such as {@code acacia_hanging_sign[rotation=8]}. */
    static State from(BlockStateParser.BlockResult result) {
        State state = new State();
        result.properties()
                .forEach(
                        (property, value) ->
                                state.properties.put(property.getName(), name(property, value)));
        if (result.nbt() != null && !result.nbt().isEmpty()) state.data = result.nbt().toString();
        return state;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String name(Property property, Comparable value) {
        return property.getName(value);
    }

    static Block block(String id) {
        var key = Identifier.tryParse(id);
        return key == null ? null : BuiltInRegistries.BLOCK.getOptional(key).orElse(null);
    }

    /** The command text for this block: short ID, chosen properties in order, then data. */
    static String argument(Block block, State state) {
        var key = BuiltInRegistries.BLOCK.getKey(block);
        StringBuilder text =
                new StringBuilder(
                        key.getNamespace().equals("minecraft") ? key.getPath() : key.toString());
        List<String> chosen = new ArrayList<>();
        for (Property<?> property : block.getStateDefinition().getProperties()) {
            String value = state.properties.get(property.getName());
            if (value != null) chosen.add(property.getName() + "=" + value);
        }
        if (!chosen.isEmpty()) text.append('[').append(String.join(",", chosen)).append(']');
        if (!state.data.isBlank()) text.append(state.data.strip());
        return text.toString();
    }

    static void rows(
            List<PocketList.Row> rows,
            FormRows form,
            Block block,
            State state,
            boolean filter,
            int width) {
        var properties = block.getStateDefinition().getProperties();
        rows.add(
                form.section(
                        "Properties",
                        UiText.component("Properties"),
                        List.of(),
                        () ->
                                state.properties.isEmpty()
                                        ? Component.empty()
                                        : UiText.component("%s set", state.properties.size())));
        if (properties.isEmpty())
            rows.add(
                    form.note(
                            UiText.component("This block has no properties."),
                            PocketStyle.MUTED,
                            width));
        for (Property<?> property : properties)
            rows.add(
                    propertyRow(
                            form,
                            block,
                            state,
                            property,
                            filter ? UiText.component("Any") : null,
                            filter
                                    ? UiText.component(
                                            "Any leaves %s unchecked.", property.getName())
                                    : UiText.component(
                                            "Placed blocks use %s unless you choose.",
                                            defaultName(block, property))));
        if (block instanceof EntityBlock) {
            rows.add(form.heading("Block entity", UiText.component("Block entity")));
            rows.add(
                    form.text(
                            "data",
                            UiText.component("Data"),
                            UiText.component(
                                    "SNBT for the block entity, such as a chest's items or a sign's text."),
                            Component.literal("{...}"),
                            state.data,
                            32500,
                            value -> state.data = value));
        }
    }

    /** Properties a block item can fix; the rest are decided as usual when it is placed. */
    static void itemRows(List<PocketList.Row> rows, FormRows form, Block block, State state) {
        for (Property<?> property : block.getStateDefinition().getProperties())
            rows.add(
                    propertyRow(
                            form,
                            block,
                            state,
                            property,
                            UiText.component("Auto"),
                            UiText.component(
                                    "Auto decides %s when the block is placed.",
                                    property.getName())));
    }

    private static <T extends Comparable<T>> String defaultName(Block block, Property<T> property) {
        return property.getName(block.defaultBlockState().getValue(property));
    }

    /**
     * {@code unset} names the choice that leaves the property out; without one, the default value
     * stands for it.
     */
    private static <T extends Comparable<T>> PocketList.Row propertyRow(
            FormRows form,
            Block block,
            State state,
            Property<T> property,
            @Nullable Component unset,
            Component tooltip) {
        String name = property.getName();
        List<String> values = new ArrayList<>();
        for (T value : property.getPossibleValues()) values.add(property.getName(value));
        // A state shows its default value as chosen; choosing it again writes nothing. Filters and
        // items start at their own choice instead, since leaving a property out means more there.
        int offset = unset != null ? 1 : 0;
        List<Component> options = new ArrayList<>();
        if (unset != null) options.add(unset);
        for (String value : values) options.add(Component.literal(value));
        Component label = Component.literal(label(name));
        int defaultIndex = values.indexOf(defaultName(block, property));
        IntSupplier selected =
                () -> {
                    String value = state.properties.get(name);
                    if (value == null) return unset != null ? 0 : defaultIndex;
                    return values.indexOf(value) + offset;
                };
        IntConsumer choose =
                index -> {
                    int value = index - offset;
                    if (value < 0 || (unset == null && value == defaultIndex))
                        state.properties.remove(name);
                    else state.properties.put(name, values.get(value));
                };
        int textWidth = 0;
        for (String value : values) textWidth = Math.max(textWidth, value.length());
        if (options.size() <= 3 && textWidth <= 6)
            // Short choices read best side by side.
            return form.segmented("property:" + name, label, tooltip, options, selected, choose);
        return form.cycle(
                "property:" + name, label, tooltip, options.size(), selected, choose, options::get);
    }

    /** {@code waterlogged} reads as "Waterlogged", {@code north_east} as "North east". */
    static String label(String name) {
        String spaced = name.replace('_', ' ');
        return spaced.isEmpty()
                ? spaced
                : spaced.substring(0, 1).toUpperCase(Locale.ROOT) + spaced.substring(1);
    }
}
