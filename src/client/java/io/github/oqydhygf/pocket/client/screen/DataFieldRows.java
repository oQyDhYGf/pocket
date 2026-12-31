package io.github.oqydhygf.pocket.client.screen;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.client.command.EntityDataFields;
import io.github.oqydhygf.pocket.client.command.EntityDataFields.Field;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Rows for the saved data of an entity or block entity. Chosen values go to {@code data}; what was
 * typed is kept in {@code drafts}, so text that is not valid yet survives a rebuild.
 */
record DataFieldRows(
        FormRows form,
        Screen screen,
        String path,
        Map<String, Tag> data,
        Map<String, String> drafts,
        HolderLookup.Provider registries) {
    /** How far away an entity can be picked with the crosshair. */
    private static final double AIM_RANGE = 64;

    void add(List<PocketList.Row> rows, List<Field> fields) {
        for (Field field : fields) rows.add(row(field));
    }

    private PocketList.Row row(Field field) {
        return switch (field.kind()) {
            case TOGGLE ->
                    form.toggle(
                            id(field),
                            label(field),
                            Component.literal(field.key()),
                            () -> on(field),
                            () -> {
                                Tag value = ByteTag.valueOf(!on(field));
                                if (value.equals(field.original())) data.remove(field.key());
                                else data.put(field.key(), value);
                            });
            case NUMBER, POSITION, SNBT ->
                    typed(
                            field,
                            field.kind() == EntityDataFields.Kind.SNBT ? 32500 : 40,
                            text -> EntityDataFields.parse(field.original(), text),
                            hint(field),
                            List.of());
            case TEXT -> text(field);
            case ENTITY -> entity(field);
            case ITEM -> item(field);
            case BLOCK -> block(field);
        };
    }

    private static String id(Field field) {
        return "data:" + field.key();
    }

    private static Component label(Field field) {
        return Component.literal(UiText.text(EntityDataFields.label(field.key())));
    }

    private boolean on(Field field) {
        return data.getOrDefault(field.key(), field.original()) instanceof ByteTag value
                && value.byteValue() != 0;
    }

    /** An example of what to type, or the value used while the field is blank. */
    private static Component hint(Field field) {
        if (field.kind() == EntityDataFields.Kind.POSITION) return Component.literal("x y z");
        return Component.literal(EntityDataFields.display(field.original()));
    }

    private PocketList.Row typed(
            Field field,
            int maxLength,
            Function<String, Tag> parser,
            Component hint,
            List<Shortcut> shortcuts) {
        String key = field.key();
        Component label = label(field);
        String saved = field.optional() ? "" : EntityDataFields.display(field.original());
        EditBox box =
                form.textBox(
                        label,
                        drafts.getOrDefault(key, saved),
                        maxLength,
                        text -> {
                            drafts.put(key, text);
                            Tag parsed = parser.apply(text);
                            if (parsed != null) data.put(key, parsed);
                            else data.remove(key);
                        });
        box.setHint(hint);
        List<FormRows.Control> controls = new ArrayList<>();
        controls.add(FormRows.Control.flex(box));
        for (Shortcut shortcut : shortcuts) {
            Button button =
                    PocketStyle.button(
                                    shortcut.label(),
                                    ignored -> {
                                        Entity entity = shortcut.entity().get();
                                        if (entity != null) box.setValue(entity.getStringUUID());
                                    })
                            .tooltip(Tooltip.create(shortcut.tooltip()))
                            .build();
            button.active = shortcut.entity().get() != null;
            // Narrow buttons leave room to read what is typed.
            int width = Minecraft.getInstance().font.width(shortcut.label()) + 10;
            controls.add(new FormRows.Control(button, width));
        }
        return form.labeled(
                id(field),
                label,
                () -> {
                    Tag value = data.get(key);
                    if (value != null)
                        return field.optional() || !value.equals(field.original())
                                ? PocketStyle.TEXT
                                : PocketStyle.MUTED;
                    // Text that does not fit the field is left out of the command.
                    return drafts.getOrDefault(key, "").isBlank()
                            ? PocketStyle.MUTED
                            : PocketStyle.AMBER;
                },
                Component.literal(key),
                controls);
    }

    private PocketList.Row text(Field field) {
        String key = field.key();
        Component label = label(field);
        String value = ((StringTag) data.getOrDefault(key, field.original())).value();
        var choices = registryChoices(registries, path, key);
        if (!choices.isEmpty()) {
            Button pick =
                    CategoryDropdownScreen.button(
                            screen,
                            EntityDataFields.label(key),
                            choices,
                            choices.contains(value) ? value : choices.getFirst(),
                            chosen -> data.put(key, StringTag.valueOf(chosen)),
                            0,
                            0,
                            60);
            return form.labeled(
                    id(field), label, Component.literal(key), List.of(FormRows.Control.flex(pick)));
        }
        EditBox box =
                form.textBox(
                        label,
                        value,
                        Math.max(200, value.length()),
                        text -> {
                            if (field.optional() && text.isBlank()) data.remove(key);
                            else data.put(key, StringTag.valueOf(text));
                        });
        return form.labeled(
                id(field), label, Component.literal(key), List.of(FormRows.Control.flex(box)));
    }

    /** A button that fills in an entity; the supplier gives null while there is none. */
    private record Shortcut(Component label, Component tooltip, Supplier<Entity> entity) {}

    private PocketList.Row entity(Field field) {
        return typed(
                field,
                40,
                DataFieldRows::entityId,
                UiText.component("Player or UUID"),
                List.of(
                        new Shortcut(
                                UiText.component("Me"),
                                UiText.component("Use yourself."),
                                () -> Minecraft.getInstance().player),
                        new Shortcut(
                                UiText.component("Aim"),
                                UiText.component(
                                        "Use the entity you are looking at (up to 64 blocks)."),
                                DataFieldRows::aimedEntity)));
    }

    /** The UUID typed, or that of an online player by name; null when it is neither. */
    static Tag entityId(String text) {
        String value = text.strip();
        if (value.isEmpty()) return null;
        UUID uuid = null;
        if (value.length() == 36) {
            try {
                uuid = UUID.fromString(value);
            } catch (IllegalArgumentException ignored) {
                // Not a UUID, and too long for a player name.
            }
        } else {
            var player = Minecraft.getInstance().player.connection.getPlayerInfoIgnoreCase(value);
            if (player != null) uuid = player.getProfile().id();
        }
        return uuid == null ? null : new IntArrayTag(UUIDUtil.uuidToIntArray(uuid));
    }

    private static Entity aimedEntity() {
        var player = Minecraft.getInstance().player;
        var from = player.getEyePosition();
        // Blocks in the way hide what is behind them.
        var to = player.pick(AIM_RANGE, 1, false).getLocation();
        var hit =
                ProjectileUtil.getEntityHitResult(
                        player,
                        from,
                        to,
                        player.getBoundingBox().expandTowards(to.subtract(from)).inflate(1),
                        entity -> !entity.isSpectator() && entity.isPickable(),
                        from.distanceToSqr(to));
        return hit == null ? null : hit.getEntity();
    }

    private PocketList.Row item(Field field) {
        String key = field.key();
        ItemStack stack =
                ItemStack.CODEC
                        .parse(
                                registries.createSerializationContext(NbtOps.INSTANCE),
                                data.getOrDefault(key, field.original()))
                        .result()
                        .orElse(ItemStack.EMPTY);
        return picker(
                field,
                stack,
                stack.isEmpty() ? UiText.component("Empty") : stack.getHoverName(),
                title ->
                        GiveSummonScreen.pickItem(
                                screen,
                                title,
                                stack.isEmpty() ? "" : ItemCommandText.argument(stack, registries),
                                text -> put(key, itemTag(text))));
    }

    private Tag itemTag(String text) {
        try {
            var stack = new ItemParser(registries).parse(new StringReader(text)).createItemStack(1);
            return ItemStack.CODEC
                    .encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), stack)
                    .result()
                    .orElse(null);
        } catch (CommandSyntaxException exception) {
            return null;
        }
    }

    private PocketList.Row block(Field field) {
        String key = field.key();
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        Tag current = data.get(key);
        if (current == null && !field.optional()) current = field.original();
        BlockState state =
                current == null ? null : BlockState.CODEC.parse(ops, current).result().orElse(null);
        return picker(
                field,
                state == null ? ItemStack.EMPTY : new ItemStack(state.getBlock()),
                state == null ? UiText.component("None") : state.getBlock().getName(),
                title ->
                        GiveSummonScreen.pickBlock(
                                screen,
                                title,
                                state == null ? "" : BlockStateParser.serialize(state),
                                false,
                                text -> put(key, blockTag(text))));
    }

    private Tag blockTag(String text) {
        try {
            var block =
                    BlockStateParser.parseForBlock(
                            registries.lookupOrThrow(Registries.BLOCK), text, true);
            return BlockState.CODEC
                    .encodeStart(
                            registries.createSerializationContext(NbtOps.INSTANCE),
                            block.blockState())
                    .result()
                    .orElse(null);
        } catch (CommandSyntaxException exception) {
            return null;
        }
    }

    private void put(String key, Tag value) {
        if (value != null) data.put(key, EntityForm.shortenIds(value));
    }

    private PocketList.Row picker(
            Field field, ItemStack icon, Component name, Function<Component, Screen> picker) {
        return form.entry(
                id(field),
                label(field),
                Component.literal(field.key()),
                () -> icon,
                () -> name,
                () ->
                        Minecraft.getInstance()
                                .gui
                                .setScreen(
                                        picker.apply(UiText.component("Choose %s", label(field)))),
                () -> data.containsKey(field.key()),
                () -> data.remove(field.key()));
    }

    /** IDs from a registry named after the entity and field, such as {@code pig_variant}. */
    private static List<String> registryChoices(
            HolderLookup.Provider registries, String entity, String key) {
        String suffix = key.toLowerCase(Locale.ROOT);
        for (String name : List.of(entity + "_" + suffix, suffix)) {
            Identifier id = Identifier.tryParse("minecraft:" + name);
            if (id == null) continue;
            ResourceKey<? extends Registry<Object>> registry = ResourceKey.createRegistryKey(id);
            var lookup = registries.lookup(registry);
            if (lookup.isEmpty()) continue;
            List<String> values = new ArrayList<>();
            lookup.get()
                    .listElementIds()
                    .forEach(element -> values.add(element.identifier().toString()));
            values.sort(String::compareTo);
            if (!values.isEmpty()) return values;
        }
        return List.of();
    }
}
