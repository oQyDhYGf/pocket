package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.command.EntityDataFields;
import io.github.oqydhygf.pocket.client.command.SummonOptions;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.item.ItemStack;

/**
 * Every attribute the summon menu can set on an entity: common flags, the entity's own saved fields
 * (read from a sample, so each type shows exactly what it supports), health and attributes,
 * equipment and effects. Only values that differ from the defaults are written.
 */
final class EntityForm {
    private static final List<EquipmentSlot> SLOTS =
            List.of(
                    EquipmentSlot.MAINHAND,
                    EquipmentSlot.OFFHAND,
                    EquipmentSlot.HEAD,
                    EquipmentSlot.CHEST,
                    EquipmentSlot.LEGS,
                    EquipmentSlot.FEET,
                    EquipmentSlot.BODY,
                    EquipmentSlot.SADDLE);

    /** An entity riding another, with its own attributes (and riders of its own). */
    record Passenger(EntityType<?> type, State state) {}

    static final class State {
        String name = "";
        boolean nameVisible;
        boolean noAi, invulnerable, silent, noGravity, glowing, persistent, pickUpLoot, leftHanded;
        boolean baby;
        int fireSeconds;
        final Map<String, Tag> data = new LinkedHashMap<>();
        final Map<String, String> drafts = new LinkedHashMap<>();
        String health = "";
        final Map<Holder<Attribute>, String> attributes = new LinkedHashMap<>();
        final Map<EquipmentSlot, ItemStack> equipment = new EnumMap<>(EquipmentSlot.class);
        final Map<Holder<MobEffect>, Integer> effects = new LinkedHashMap<>();
        int effectSeconds;
        boolean hideParticles;
        final List<Passenger> passengers = new ArrayList<>();

        /** Drops what is set for one kind of entity, which another kind may not have. */
        void changeType() {
            data.clear();
            drafts.clear();
            health = "";
            attributes.clear();
            equipment.clear();
        }

        /** True while nothing has been set, so the entity keeps all of its defaults. */
        boolean blank() {
            return name.isBlank()
                    && !nameVisible
                    && !noAi
                    && !invulnerable
                    && !silent
                    && !noGravity
                    && !glowing
                    && !persistent
                    && !pickUpLoot
                    && !leftHanded
                    && !baby
                    && fireSeconds == 0
                    && data.isEmpty()
                    && health.isBlank()
                    && attributes.values().stream().allMatch(String::isBlank)
                    && equipment.isEmpty()
                    && effects.values().stream().allMatch(level -> level <= 0)
                    && passengers.isEmpty();
        }
    }

    private EntityForm() {}

    /** Whether the entity can use a slot once tamed: some only wear a saddle or armor then. */
    private static boolean canUseSlotTamed(LivingEntity living, EquipmentSlot slot) {
        if (living instanceof AbstractHorse horse && !horse.isTamed()) {
            horse.setTamed(true);
            try {
                return horse.canUseSlot(slot);
            } finally {
                horse.setTamed(false);
            }
        }
        if (living instanceof TamableAnimal animal && !animal.isTame()) {
            animal.setTame(true, false);
            try {
                return animal.canUseSlot(slot);
            } finally {
                animal.setTame(false, false);
            }
        }
        return living.canUseSlot(slot);
    }

    // ---- NBT ----

    static CompoundTag nbt(
            GiveSummonCatalog.MobInfo info, State state, HolderLookup.Provider registries) {
        var support = info.support();
        CompoundTag tag = new CompoundTag();
        if (state.noAi && support.mob()) tag.putBoolean("NoAI", true);
        if (state.invulnerable) tag.putBoolean("Invulnerable", true);
        if (state.silent) tag.putBoolean("Silent", true);
        if (state.noGravity) tag.putBoolean("NoGravity", true);
        if (state.glowing) tag.putBoolean("Glowing", true);
        if (state.persistent && support.mob()) tag.putBoolean("PersistenceRequired", true);
        if (state.pickUpLoot && support.mob()) tag.putBoolean("CanPickUpLoot", true);
        if (state.leftHanded && support.mob()) tag.putBoolean("LeftHanded", true);
        if (state.baby) {
            switch (support.baby()) {
                case AGE -> tag.putInt("Age", -24000);
                case FLAG -> tag.putBoolean("IsBaby", true);
                case NONE -> {}
            }
        }
        if (state.fireSeconds > 0)
            tag.putShort("Fire", (short) Math.min(32767, state.fireSeconds * 20));
        String name = state.name.strip();
        if (!name.isEmpty()) {
            tag.putString("CustomName", name);
            if (state.nameVisible) tag.putBoolean("CustomNameVisible", true);
        }
        state.data.forEach(
                (key, value) -> {
                    Tag original = info.saved().get(key);
                    if (original == null || !original.equals(value)) tag.put(key, value);
                });
        if (info.living() != null) {
            ListTag attributes = new ListTag();
            Double maxHealth = null;
            for (var entry : state.attributes.entrySet()) {
                Double value = FormRows.parseDouble(entry.getValue());
                if (value == null) continue;
                CompoundTag attribute = new CompoundTag();
                attribute.putString("id", entry.getKey().getRegisteredName());
                attribute.putDouble("base", value);
                attributes.add(attribute);
                if (entry.getKey().getRegisteredName().equals("minecraft:max_health"))
                    maxHealth = value;
            }
            if (!attributes.isEmpty()) tag.put("attributes", attributes);
            Double health = FormRows.parseDouble(state.health);
            // A higher max health is only useful if the entity spawns with it filled.
            if (health == null) health = maxHealth;
            if (health != null) tag.putFloat("Health", health.floatValue());
            var ops = registries.createSerializationContext(NbtOps.INSTANCE);
            CompoundTag equipment = new CompoundTag();
            state.equipment.forEach(
                    (slot, stack) ->
                            ItemStack.CODEC
                                    .encodeStart(ops, stack)
                                    .result()
                                    .ifPresent(
                                            item -> equipment.put(slot.getSerializedName(), item)));
            if (!equipment.isEmpty()) tag.put("equipment", equipment);
            ListTag effects = new ListTag();
            int duration =
                    state.effectSeconds > 0
                            ? state.effectSeconds * 20
                            : MobEffectInstance.INFINITE_DURATION;
            state.effects.forEach(
                    (effect, level) -> {
                        if (level <= 0) return;
                        MobEffectInstance.CODEC
                                .encodeStart(
                                        ops,
                                        new MobEffectInstance(
                                                effect,
                                                duration,
                                                level - 1,
                                                false,
                                                !state.hideParticles))
                                .result()
                                .ifPresent(effects::add);
                    });
            if (!effects.isEmpty()) tag.put("active_effects", effects);
        }
        if (!state.passengers.isEmpty()) {
            ListTag riders = new ListTag();
            for (Passenger passenger : state.passengers) {
                var riderInfo = GiveSummonCatalog.info(Minecraft.getInstance(), passenger.type());
                CompoundTag rider = nbt(riderInfo, passenger.state(), registries);
                var riderId = BuiltInRegistries.ENTITY_TYPE.getKey(passenger.type());
                rider.putString(
                        "id",
                        riderId.getNamespace().equals("minecraft")
                                ? riderId.getPath()
                                : riderId.toString());
                riders.add(rider);
            }
            tag.put("Passengers", riders);
        }
        // Data fields can hold typed text, such as a text display's, which stays as it was typed.
        for (String key : tag.keySet())
            if (!key.equals("CustomName")
                    && !key.equals("Passengers")
                    && !state.data.containsKey(key)) tag.put(key, shortenIds(tag.get(key)));
        return tag;
    }

    /** {@code "minecraft:diamond_sword"} reads the same as {@code "diamond_sword"}. */
    private static Tag shortenIds(Tag tag) {
        return switch (tag) {
            case StringTag string when string.value().matches("minecraft:[a-z0-9_./-]+") ->
                    StringTag.valueOf(string.value().substring("minecraft:".length()));
            case CompoundTag compound -> {
                CompoundTag copy = new CompoundTag();
                for (String key : compound.keySet()) {
                    Tag value = compound.get(key);
                    copy.put(key, ItemCommandText.holdsText(key) ? value : shortenIds(value));
                }
                yield copy;
            }
            case ListTag list -> {
                ListTag copy = new ListTag();
                for (Tag element : list) copy.add(shortenIds(element));
                yield copy;
            }
            default -> tag;
        };
    }

    // ---- Rows ----

    static void rows(
            List<PocketList.Row> rows,
            FormRows form,
            Screen screen,
            EntityType<?> type,
            GiveSummonCatalog.MobInfo info,
            State state,
            HolderLookup.Provider registries,
            int width,
            Runnable rebuild,
            IntConsumer editPassenger) {
        var support = info.support();
        LivingEntity living = info.living();

        rows.add(form.heading("Basics", UiText.component("Basics")));
        rows.add(
                form.text(
                        "name",
                        UiText.component("Name"),
                        null,
                        UiText.component("No name"),
                        state.name,
                        100,
                        value -> state.name = value));
        rows.add(
                form.toggle(
                        "name_visible",
                        UiText.component("Always show name"),
                        UiText.component("Show the custom name from any angle, through walls."),
                        () -> state.nameVisible,
                        () -> state.nameVisible = !state.nameVisible));

        rows.add(form.heading("Behavior", UiText.component("Behavior")));
        if (support.mob())
            rows.add(
                    form.toggle(
                            "no_ai",
                            UiText.component("No AI"),
                            UiText.component("Stands still: no movement, attacks or pathfinding."),
                            () -> state.noAi,
                            () -> state.noAi = !state.noAi));
        if (support.baby() != SummonOptions.Baby.NONE)
            rows.add(
                    form.toggle(
                            "baby",
                            UiText.component("Baby"),
                            support.baby() == SummonOptions.Baby.AGE
                                    ? UiText.component(
                                            "Spawns young and grows up after 20 minutes.")
                                    : UiText.component("Spawns as a baby that never grows up."),
                            () -> state.baby,
                            () -> state.baby = !state.baby));
        rows.add(
                form.toggle(
                        "invulnerable",
                        UiText.component("Invulnerable"),
                        UiText.component(
                                "Ignores damage except from the void and Creative players."),
                        () -> state.invulnerable,
                        () -> state.invulnerable = !state.invulnerable));
        if (support.mob()) {
            rows.add(
                    form.toggle(
                            "persistent",
                            UiText.component("Never despawn"),
                            UiText.component("Stays even when no player is nearby."),
                            () -> state.persistent,
                            () -> state.persistent = !state.persistent));
            rows.add(
                    form.toggle(
                            "loot",
                            UiText.component("Picks up items"),
                            UiText.component("Picks up and wears or holds items it walks over."),
                            () -> state.pickUpLoot,
                            () -> state.pickUpLoot = !state.pickUpLoot));
            rows.add(
                    form.toggle(
                            "left_handed",
                            UiText.component("Left-handed"),
                            UiText.component("Holds its main-hand item in the left hand."),
                            () -> state.leftHanded,
                            () -> state.leftHanded = !state.leftHanded));
        }
        rows.add(
                form.toggle(
                        "silent",
                        UiText.component("Silent"),
                        null,
                        () -> state.silent,
                        () -> state.silent = !state.silent));
        rows.add(
                form.toggle(
                        "no_gravity",
                        UiText.component("No gravity"),
                        UiText.component("Floats in place instead of falling."),
                        () -> state.noGravity,
                        () -> state.noGravity = !state.noGravity));
        rows.add(
                form.toggle(
                        "glowing",
                        UiText.component("Glowing"),
                        null,
                        () -> state.glowing,
                        () -> state.glowing = !state.glowing));
        rows.add(
                form.stepper(
                        "fire",
                        UiText.component("On fire (seconds)"),
                        () -> PocketStyle.MUTED,
                        null,
                        () -> state.fireSeconds,
                        value -> state.fireSeconds = value,
                        1,
                        1638,
                        UiText.component("Off")));

        dataRows(rows, form, screen, type, info, state, registries);
        passengerRows(rows, form, screen, state, width, rebuild, editPassenger);

        if (living == null) return;
        rows.add(form.heading("Health", UiText.component("Health and attributes")));
        float defaultHealth = living.getMaxHealth();
        EditBox health =
                form.textBox(
                        UiText.component("Health"),
                        state.health,
                        12,
                        value -> state.health = value);
        health.setHint(
                Component.literal(EntityDataFields.display(FloatTag.valueOf(defaultHealth))));
        rows.add(
                form.labeled(
                        "health",
                        UiText.component("Health"),
                        UiText.component(
                                "Health at spawn. Raising Max health below also fills it."),
                        List.of(FormRows.Control.flex(health))));
        @SuppressWarnings("unchecked")
        var castType = (EntityType<? extends LivingEntity>) type;
        if (DefaultAttributes.hasSupplier(type)) {
            var supplier = DefaultAttributes.getSupplier(castType);
            List<Holder<Attribute>> attributes = new ArrayList<>();
            BuiltInRegistries.ATTRIBUTE
                    .listElements()
                    .filter(supplier::hasAttribute)
                    .forEach(attributes::add);
            attributes.sort(
                    Comparator.comparing(holder -> ItemForm.attributeName(holder).getString()));
            for (var attribute : attributes) {
                EditBox box =
                        form.textBox(
                                ItemForm.attributeName(attribute),
                                state.attributes.getOrDefault(attribute, ""),
                                16,
                                value -> state.attributes.put(attribute, value));
                box.setHint(
                        Component.literal(
                                EntityDataFields.display(
                                        DoubleTag.valueOf(supplier.getBaseValue(attribute)))));
                rows.add(
                        form.labeled(
                                "attribute:" + attribute.getRegisteredName(),
                                ItemForm.attributeName(attribute),
                                () ->
                                        FormRows.parseDouble(
                                                                state.attributes.getOrDefault(
                                                                        attribute, ""))
                                                        != null
                                                ? PocketStyle.TEXT
                                                : PocketStyle.MUTED,
                                Component.literal(attribute.getRegisteredName()),
                                List.of(FormRows.Control.flex(box))));
            }
        }

        rows.add(form.heading("Equipment", UiText.component("Equipment")));
        for (EquipmentSlot slot : SLOTS) {
            boolean usable;
            try {
                usable = canUseSlotTamed(living, slot);
            } catch (RuntimeException exception) {
                usable = false;
            }
            if (!usable) continue;
            rows.add(
                    form.entry(
                            "equipment:" + slot.getSerializedName(),
                            slotName(slot),
                            null,
                            () -> state.equipment.getOrDefault(slot, ItemStack.EMPTY),
                            () -> {
                                ItemStack stack = state.equipment.get(slot);
                                return stack == null
                                        ? UiText.component("Empty")
                                        : stack.getHoverName();
                            },
                            () ->
                                    Minecraft.getInstance()
                                            .gui
                                            .setScreen(
                                                    EntryPickerScreen.items(
                                                            screen,
                                                            UiText.component(
                                                                    "Choose %s", slotName(slot)),
                                                            entry ->
                                                                    state.equipment.put(
                                                                            slot,
                                                                            entry.stack()
                                                                                    .copyWithCount(
                                                                                            1)))),
                            () -> state.equipment.containsKey(slot),
                            () -> state.equipment.remove(slot)));
        }

        rows.add(form.heading("Effects", UiText.component("Effects")));
        rows.add(
                form.stepper(
                        "effect_duration",
                        UiText.component("Duration (seconds)"),
                        () -> PocketStyle.MUTED,
                        UiText.component(
                                "How long every chosen effect lasts. Blank lasts forever."),
                        () -> state.effectSeconds,
                        value -> state.effectSeconds = value,
                        1,
                        1_000_000,
                        UiText.component("Forever")));
        rows.add(
                form.toggle(
                        "hide_particles",
                        UiText.component("Hide particles"),
                        null,
                        () -> state.hideParticles,
                        () -> state.hideParticles = !state.hideParticles));
        List<Holder<MobEffect>> effects = new ArrayList<>();
        BuiltInRegistries.MOB_EFFECT.listElements().forEach(effects::add);
        effects.sort(Comparator.comparing(holder -> holder.value().getDisplayName().getString()));
        for (var effect : effects)
            rows.add(
                    form.stepper(
                            "effect:" + effect.getRegisteredName(),
                            effect.value().getDisplayName(),
                            () ->
                                    state.effects.getOrDefault(effect, 0) > 0
                                            ? PocketStyle.SIGNAL
                                            : PocketStyle.TEXT,
                            UiText.component("Effect level. Blank means none."),
                            () -> state.effects.getOrDefault(effect, 0),
                            level -> {
                                if (level <= 0) state.effects.remove(effect);
                                else state.effects.put(effect, level);
                            },
                            1,
                            256,
                            UiText.component("Off")));
    }

    /** Entities riding this one; each opens its own form, so riders can carry riders. */
    private static void passengerRows(
            List<PocketList.Row> rows,
            FormRows form,
            Screen screen,
            State state,
            int width,
            Runnable rebuild,
            IntConsumer editPassenger) {
        Button add =
                PocketStyle.button(
                                UiText.component("Add rider"),
                                button ->
                                        Minecraft.getInstance()
                                                .gui
                                                .setScreen(
                                                        EntryPickerScreen.entities(
                                                                screen,
                                                                UiText.component("Choose a rider"),
                                                                entry ->
                                                                        state.passengers.add(
                                                                                new Passenger(
                                                                                        entry
                                                                                                .type(),
                                                                                        new State())))))
                        .tooltip(
                                Tooltip.create(
                                        UiText.component(
                                                "Add an entity that rides this one, like a spider jockey.")))
                        .build();
        rows.add(form.section("Riders", UiText.component("Riders"), List.of(add)));
        if (state.passengers.isEmpty())
            rows.add(
                    form.note(
                            UiText.component("Nothing rides this entity."),
                            PocketStyle.MUTED,
                            width));
        for (int i = 0; i < state.passengers.size(); i++) {
            int index = i;
            Passenger passenger = state.passengers.get(i);
            Button edit =
                    PocketStyle.button(
                                    UiText.component("Edit"), button -> editPassenger.accept(index))
                            .tooltip(
                                    Tooltip.create(
                                            UiText.component(
                                                    "Set this rider's attributes, equipment and riders.")))
                            .build();
            Button remove =
                    PocketStyle.button(
                                    Component.literal("×"),
                                    button -> {
                                        state.passengers.remove(index);
                                        rebuild.run();
                                    })
                            .createNarration(
                                    n ->
                                            UiText.component(
                                                    "Remove %s", passenger.type().getDescription()))
                            .build();
            rows.add(
                    form.labeled(
                            "rider:" + i,
                            passenger.type().getDescription(),
                            () -> PocketStyle.TEXT,
                            null,
                            List.of(
                                    FormRows.Control.flex(edit),
                                    new FormRows.Control(remove, PocketStyle.CONTROL_HEIGHT))));
        }
    }

    /** The entity's own saved fields, such as a creeper's fuse or a slime's size. */
    private static void dataRows(
            List<PocketList.Row> rows,
            FormRows form,
            Screen screen,
            EntityType<?> type,
            GiveSummonCatalog.MobInfo info,
            State state,
            HolderLookup.Provider registries) {
        var fields = EntityDataFields.fields(info.saved());
        if (fields.isEmpty()) return;
        rows.add(
                form.heading(
                        "Data", UiText.component("%s data", type.getDescription().getString())));
        String path = BuiltInRegistries.ENTITY_TYPE.getKey(type).getPath();
        for (var field : fields) {
            String key = field.key();
            Component label = Component.literal(UiText.text(EntityDataFields.label(key)));
            Tag current = state.data.getOrDefault(key, field.original());
            switch (field.kind()) {
                case TOGGLE ->
                        rows.add(
                                form.toggle(
                                        "data:" + key,
                                        label,
                                        Component.literal(key),
                                        () ->
                                                state.data.getOrDefault(key, field.original())
                                                                instanceof ByteTag value
                                                        && value.byteValue() != 0,
                                        () -> {
                                            boolean on =
                                                    state.data.getOrDefault(key, field.original())
                                                                    instanceof ByteTag value
                                                            && value.byteValue() != 0;
                                            state.data.put(key, ByteTag.valueOf(!on));
                                        }));
                case NUMBER -> {
                    String draft =
                            state.drafts.getOrDefault(key, EntityDataFields.display(current));
                    EditBox box =
                            form.textBox(
                                    label,
                                    draft,
                                    24,
                                    value -> {
                                        state.drafts.put(key, value);
                                        Tag parsed =
                                                EntityDataFields.parse(field.original(), value);
                                        if (parsed != null) state.data.put(key, parsed);
                                        else state.data.remove(key);
                                    });
                    rows.add(
                            form.labeled(
                                    "data:" + key,
                                    label,
                                    () ->
                                            state.data.containsKey(key)
                                                            && !state.data
                                                                    .get(key)
                                                                    .equals(field.original())
                                                    ? PocketStyle.TEXT
                                                    : PocketStyle.MUTED,
                                    Component.literal(key),
                                    List.of(FormRows.Control.flex(box))));
                }
                case TEXT -> {
                    var choices = registryChoices(registries, path, key);
                    if (!choices.isEmpty()) {
                        String value = ((StringTag) current).value();
                        Button pick =
                                CategoryDropdownScreen.button(
                                        screen,
                                        EntityDataFields.label(key),
                                        choices,
                                        choices.contains(value) ? value : choices.getFirst(),
                                        chosen -> state.data.put(key, StringTag.valueOf(chosen)),
                                        0,
                                        0,
                                        60);
                        rows.add(
                                form.labeled(
                                        "data:" + key,
                                        label,
                                        Component.literal(key),
                                        List.of(FormRows.Control.flex(pick))));
                    } else {
                        EditBox box =
                                form.textBox(
                                        label,
                                        ((StringTag) current).value(),
                                        200,
                                        text -> state.data.put(key, StringTag.valueOf(text)));
                        rows.add(
                                form.labeled(
                                        "data:" + key,
                                        label,
                                        Component.literal(key),
                                        List.of(FormRows.Control.flex(box))));
                    }
                }
            }
        }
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

    static Component slotName(EquipmentSlot slot) {
        return switch (slot) {
            case MAINHAND -> UiText.component("Main hand");
            case OFFHAND -> UiText.component("Off hand");
            case HEAD -> UiText.component("Head");
            case CHEST -> UiText.component("Chest");
            case LEGS -> UiText.component("Legs");
            case FEET -> UiText.component("Feet");
            case BODY -> UiText.component("Body armor");
            case SADDLE -> UiText.component("Saddle");
        };
    }
}
