package io.github.oqydhygf.pocket.client.screen;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.item.AdventureModePredicate;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.item.component.DamageResistant;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.equipment.trim.ArmorTrim;
import net.minecraft.world.item.equipment.trim.TrimMaterial;
import net.minecraft.world.item.equipment.trim.TrimPattern;
import net.minecraft.world.level.block.Block;
import org.jspecify.annotations.Nullable;

/**
 * Every attribute the give menu can set on an item, grouped into sections. The state is kept per
 * grid entry for the session, and {@link #apply} turns it into the exact stack to give.
 */
final class ItemForm {
    private static final TagKey<Item> DYEABLE =
            TagKey.create(Registries.ITEM, Identifier.withDefaultNamespace("dyeable"));
    static final List<EquipmentSlotGroup> SLOTS =
            List.of(
                    EquipmentSlotGroup.MAINHAND,
                    EquipmentSlotGroup.OFFHAND,
                    EquipmentSlotGroup.HAND,
                    EquipmentSlotGroup.HEAD,
                    EquipmentSlotGroup.CHEST,
                    EquipmentSlotGroup.LEGS,
                    EquipmentSlotGroup.FEET,
                    EquipmentSlotGroup.ARMOR,
                    EquipmentSlotGroup.BODY,
                    EquipmentSlotGroup.ANY);
    private static final List<String> SLOT_NAMES =
            List.of(
                    UiText.mark("Main hand"),
                    UiText.mark("Off hand"),
                    UiText.mark("Either hand"),
                    UiText.mark("Head"),
                    UiText.mark("Chest"),
                    UiText.mark("Legs"),
                    UiText.mark("Feet"),
                    UiText.mark("Any armor slot"),
                    UiText.mark("Body (animals)"),
                    UiText.mark("Anywhere"));

    /** What the player changed on one item. Null or zero means "keep the item's own value". */
    static final class State {
        String name = "";
        final List<String> lore = new ArrayList<>();
        int rarity; // 0 = item's own, then Rarity.values() + 1
        final Map<Holder<Enchantment>, Integer> enchantments = new LinkedHashMap<>();
        boolean enchantmentsEdited, allEnchantments;
        boolean unbreakable;
        int durability, maxDurability; // 0 = default
        int glint; // 0 default, 1 always, 2 never
        String dye = "";
        int trimPattern, trimMaterial; // 0 = none, else index + 1
        boolean fireResistant, hideTooltip, glider;
        int maxStack, repairCost;
        int modifierSlot = -1;
        final Map<Holder<Attribute>, String> modifiers = new LinkedHashMap<>();

        /** Another item's model to draw this one with; blank keeps its own. */
        String model = "";

        /** What a spawn egg spawns instead of its own entity, and that entity's attributes. */
        EntityType<?> spawnType;

        EntityForm.State spawn = new EntityForm.State();

        /** For blocks: fixed state properties, and what the block entity starts with. */
        final BlockForm.State block = new BlockForm.State();

        final Map<String, Tag> blockData = new LinkedHashMap<>();
        final Map<String, String> blockDrafts = new LinkedHashMap<>();

        /** Blocks the item works on in Adventure mode, as typed. */
        String canPlaceOn = "", canBreak = "";

        /** Any other components, written as in a command. */
        String components = "";

        State(ItemStack base) {
            var existing = base.getOrDefault(storedType(base), ItemEnchantments.EMPTY);
            for (var entry : existing.entrySet())
                enchantments.put(entry.getKey(), entry.getIntValue());
            name = plainText(own(base, DataComponents.CUSTOM_NAME));
            ItemLore ownLore = own(base, DataComponents.LORE);
            if (ownLore != null && ownLore.lines().stream().allMatch(ItemForm::plain))
                for (Component line : ownLore.lines()) lore.add(line.getString());
            unbreakable = own(base, DataComponents.UNBREAKABLE) != null;
            Boolean ownGlint = own(base, DataComponents.ENCHANTMENT_GLINT_OVERRIDE);
            if (ownGlint != null) glint = ownGlint ? 1 : 2;
            TooltipDisplay display = own(base, DataComponents.TOOLTIP_DISPLAY);
            hideTooltip = display != null && display.hideTooltip();
            glider = own(base, DataComponents.GLIDER) != null;
            maxStack = Objects.requireNonNullElse(own(base, DataComponents.MAX_STACK_SIZE), 0);
            repairCost = Objects.requireNonNullElse(own(base, DataComponents.REPAIR_COST), 0);
            Identifier ownModel = own(base, DataComponents.ITEM_MODEL);
            if (ownModel != null) model = ownModel.toString();
            BlockItemStateProperties ownState = own(base, DataComponents.BLOCK_STATE);
            if (ownState != null) block.properties.putAll(ownState.properties());
        }

        /** Chooses what a spawn egg spawns, null for its own entity. */
        void spawns(EntityType<?> type) {
            if (spawnType == type) return;
            spawnType = type;
            spawn.changeType();
        }
    }

    private ItemForm() {}

    /** A component given to this very stack, such as in a command, or null for the item's own. */
    private static <T> @Nullable T own(ItemStack stack, DataComponentType<T> type) {
        return stack.hasNonDefault(type) ? stack.get(type) : null;
    }

    /** Text the form can show and write back as it is: no style, translation or extra parts. */
    private static boolean plain(Component text) {
        return text.equals(Component.literal(text.getString()));
    }

    private static String plainText(@Nullable Component text) {
        return text != null && plain(text) ? text.getString() : "";
    }

    /**
     * Takes off what {@link State} read from the stack, back to the item's own values, so what was
     * turned off or cleared in the form is not left on.
     */
    private static void clearRead(ItemStack stack) {
        Component name = own(stack, DataComponents.CUSTOM_NAME);
        if (name != null && plain(name)) reset(stack, DataComponents.CUSTOM_NAME);
        ItemLore lore = own(stack, DataComponents.LORE);
        if (lore != null && lore.lines().stream().allMatch(ItemForm::plain))
            reset(stack, DataComponents.LORE);
        TooltipDisplay display = own(stack, DataComponents.TOOLTIP_DISPLAY);
        if (display != null)
            stack.set(
                    DataComponents.TOOLTIP_DISPLAY,
                    new TooltipDisplay(false, display.hiddenComponents()));
        reset(stack, DataComponents.UNBREAKABLE);
        reset(stack, DataComponents.ENCHANTMENT_GLINT_OVERRIDE);
        reset(stack, DataComponents.GLIDER);
        reset(stack, DataComponents.MAX_STACK_SIZE);
        reset(stack, DataComponents.REPAIR_COST);
        reset(stack, DataComponents.ITEM_MODEL);
        reset(stack, DataComponents.BLOCK_STATE);
    }

    private static <T> void reset(ItemStack stack, DataComponentType<T> type) {
        if (stack.hasNonDefault(type)) stack.set(type, stack.getPrototype().get(type));
    }

    private static DataComponentType<ItemEnchantments> storedType(ItemStack base) {
        return base.has(DataComponents.STORED_ENCHANTMENTS) || base.is(Items.ENCHANTED_BOOK)
                ? DataComponents.STORED_ENCHANTMENTS
                : DataComponents.ENCHANTMENTS;
    }

    // ---- Building the stack ----

    static ItemStack apply(ItemStack base, State state, HolderLookup.Provider registries) {
        ItemStack stack = base.copyWithCount(1);
        clearRead(stack);
        String name = state.name.strip();
        if (!name.isEmpty()) stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
        List<Component> lore = new ArrayList<>();
        for (String line : state.lore) if (!line.isBlank()) lore.add(Component.literal(line));
        if (!lore.isEmpty()) stack.set(DataComponents.LORE, new ItemLore(lore));
        if (state.rarity > 0) stack.set(DataComponents.RARITY, Rarity.values()[state.rarity - 1]);
        if (state.enchantmentsEdited) {
            var enchantments = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
            state.enchantments.forEach(enchantments::set);
            stack.set(storedType(base), enchantments.toImmutable());
        }
        if (state.unbreakable) stack.set(DataComponents.UNBREAKABLE, Unit.INSTANCE);
        if (state.maxDurability > 0) stack.set(DataComponents.MAX_DAMAGE, state.maxDurability);
        int max = stack.getMaxDamage();
        if (state.durability > 0 && max > 0)
            stack.set(DataComponents.DAMAGE, Math.max(0, max - Math.min(state.durability, max)));
        if (state.glint > 0) stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, state.glint == 1);
        Integer dye = parseColor(state.dye);
        if (dye != null) stack.set(DataComponents.DYED_COLOR, new DyedItemColor(dye));
        var patterns = registryList(registries, Registries.TRIM_PATTERN);
        var materials = registryList(registries, Registries.TRIM_MATERIAL);
        if (state.trimPattern > 0
                && state.trimMaterial > 0
                && state.trimPattern <= patterns.size()
                && state.trimMaterial <= materials.size())
            stack.set(
                    DataComponents.TRIM,
                    new ArmorTrim(
                            materials.get(state.trimMaterial - 1),
                            patterns.get(state.trimPattern - 1)));
        if (state.fireResistant)
            registries
                    .lookup(Registries.DAMAGE_TYPE)
                    .flatMap(types -> types.get(DamageTypeTags.IS_FIRE))
                    .ifPresent(
                            fire ->
                                    stack.set(
                                            DataComponents.DAMAGE_RESISTANT,
                                            new DamageResistant(fire)));
        if (state.hideTooltip) {
            var display =
                    stack.getOrDefault(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT);
            stack.set(
                    DataComponents.TOOLTIP_DISPLAY,
                    new TooltipDisplay(true, display.hiddenComponents()));
        }
        if (state.glider) stack.set(DataComponents.GLIDER, Unit.INSTANCE);
        if (state.maxStack > 0) stack.set(DataComponents.MAX_STACK_SIZE, state.maxStack);
        if (state.repairCost > 0) stack.set(DataComponents.REPAIR_COST, state.repairCost);
        var modifiers =
                stack.getOrDefault(
                        DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
        boolean added = false;
        EquipmentSlotGroup slot = SLOTS.get(slotIndex(base, state));
        for (var entry : state.modifiers.entrySet()) {
            Double amount = FormRows.parseDouble(entry.getValue());
            if (amount == null || amount == 0) continue;
            String path =
                    entry.getKey()
                            .unwrapKey()
                            .map(key -> key.identifier().getPath())
                            .orElse("attribute");
            modifiers =
                    modifiers.withModifierAdded(
                            entry.getKey(),
                            new AttributeModifier(
                                    Identifier.fromNamespaceAndPath(
                                            "pocket", path + "_" + slot.getSerializedName()),
                                    amount,
                                    AttributeModifier.Operation.ADD_VALUE),
                            slot);
            added = true;
        }
        if (added) stack.set(DataComponents.ATTRIBUTE_MODIFIERS, modifiers);
        if (!state.model.isBlank()) {
            Identifier model = Identifier.tryParse(state.model.strip());
            if (model != null) stack.set(DataComponents.ITEM_MODEL, model);
        }
        EntityType<?> spawns = spawnType(base, state);
        if (spawns != null && (state.spawnType != null || !state.spawn.blank())) {
            var info = GiveSummonCatalog.info(Minecraft.getInstance(), spawns);
            CompoundTag data = EntityForm.nbt(info, state.spawn, registries);
            stack.set(DataComponents.ENTITY_DATA, TypedEntityData.of(spawns, data));
        }
        if (!state.block.properties.isEmpty()) {
            Map<String, String> properties =
                    new LinkedHashMap<>(
                            stack.getOrDefault(
                                            DataComponents.BLOCK_STATE,
                                            BlockItemStateProperties.EMPTY)
                                    .properties());
            properties.putAll(state.block.properties);
            stack.set(DataComponents.BLOCK_STATE, new BlockItemStateProperties(properties));
        }
        if (!state.blockData.isEmpty()) BlockItemData.apply(stack, state.blockData, registries);
        var placeOn = blocks(state.canPlaceOn, registries);
        if (placeOn != null) stack.set(DataComponents.CAN_PLACE_ON, placeOn);
        var breaks = blocks(state.canBreak, registries);
        if (breaks != null) stack.set(DataComponents.CAN_BREAK, breaks);
        var components = components(base, state.components, registries);
        if (components != null) stack.applyComponents(components);
        return stack;
    }

    /** Block IDs and tags such as {@code stone, #logs}; null when blank or not all known. */
    private static @Nullable AdventureModePredicate blocks(
            String text, HolderLookup.Provider registries) {
        ListTag predicates = new ListTag();
        for (String id : text.strip().split("[\\s,]+")) {
            if (id.isEmpty()) continue;
            CompoundTag predicate = new CompoundTag();
            predicate.putString("blocks", id);
            predicates.add(predicate);
        }
        if (predicates.isEmpty()) return null;
        return AdventureModePredicate.CODEC
                .parse(registries.createSerializationContext(NbtOps.INSTANCE), predicates)
                .result()
                .orElse(null);
    }

    /** Components as in {@code /give}, with or without brackets; null when blank or invalid. */
    private static @Nullable DataComponentPatch components(
            ItemStack base, String text, HolderLookup.Provider registries) {
        String list = text.strip();
        if (list.isEmpty()) return null;
        if (!list.startsWith("[")) list = "[" + list + "]";
        var reader = new StringReader(BuiltInRegistries.ITEM.getKey(base.getItem()) + list);
        try {
            var patch = new ItemParser(registries).parse(reader).components();
            return reader.canRead() ? null : patch;
        } catch (CommandSyntaxException exception) {
            return null;
        }
    }

    /** The entity a spawn egg makes: the one chosen, else the egg's own; null for other items. */
    static EntityType<?> spawnType(ItemStack base, State state) {
        var data = base.get(DataComponents.ENTITY_DATA);
        if (data == null) return null;
        return state.spawnType != null ? state.spawnType : data.type();
    }

    static boolean spawnEgg(ItemStack base) {
        return base.has(DataComponents.ENTITY_DATA) && base.getItem() instanceof SpawnEggItem;
    }

    /** The slot extra modifiers apply in: chosen, or where the item is normally worn or held. */
    static int slotIndex(ItemStack base, State state) {
        if (state.modifierSlot >= 0) return state.modifierSlot;
        var equippable = base.get(DataComponents.EQUIPPABLE);
        if (equippable != null) {
            int index = SLOTS.indexOf(EquipmentSlotGroup.bySlot(equippable.slot()));
            if (index >= 0) return index;
        }
        return 0;
    }

    static Integer parseColor(String text) {
        String hex = text.strip();
        if (hex.startsWith("#")) hex = hex.substring(1);
        if (hex.length() != 6) return null;
        try {
            return Integer.parseInt(hex, 16);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    static <T> List<Holder<T>> registryList(
            HolderLookup.Provider registries, ResourceKey<? extends Registry<? extends T>> key) {
        @SuppressWarnings("unchecked")
        var lookup =
                (Optional<HolderLookup.RegistryLookup<T>>) (Optional<?>) registries.lookup(key);
        if (lookup.isEmpty()) return List.of();
        List<Holder<T>> list = new ArrayList<>(lookup.get().listElements().toList());
        list.sort(
                Comparator.comparing(
                        holder -> holder.unwrapKey().map(Object::toString).orElse("")));
        return list;
    }

    static void rows(
            List<PocketList.Row> rows,
            FormRows form,
            ItemStack base,
            State state,
            HolderLookup.Provider registries,
            int width,
            Runnable rebuild,
            Screen screen,
            Runnable editSpawn) {
        rows.add(form.heading("Basics", UiText.component("Basics")));
        rows.add(
                form.text(
                        "name",
                        UiText.component("Name"),
                        UiText.component(
                                "Shown instead of the item's name, in italics like an anvil rename."),
                        base.getHoverName(),
                        state.name,
                        100,
                        value -> state.name = value));
        for (int i = 0; i < state.lore.size(); i++) {
            int index = i;
            EditBox line =
                    form.textBox(
                            UiText.component("Lore line %s", i + 1),
                            state.lore.get(i),
                            200,
                            value -> state.lore.set(index, value));
            Button remove =
                    PocketStyle.button(
                                    Component.literal("×"),
                                    button -> {
                                        state.lore.remove(index);
                                        rebuild.run();
                                    })
                            .createNarration(
                                    n -> UiText.component("Remove lore line %s", index + 1))
                            .build();
            rows.add(
                    form.labeled(
                            "lore:" + i,
                            UiText.component("Lore %s", i + 1),
                            null,
                            List.of(
                                    FormRows.Control.flex(line),
                                    new FormRows.Control(remove, 16))));
        }
        Button addLore =
                PocketStyle.button(
                                state.lore.isEmpty()
                                        ? UiText.component("Add line")
                                        : UiText.component("Add another line"),
                                button -> {
                                    state.lore.add("");
                                    rebuild.run();
                                })
                        .build();
        rows.add(
                form.labeled(
                        "lore:add",
                        state.lore.isEmpty() ? UiText.component("Lore") : Component.empty(),
                        UiText.component("Extra lines under the name, in purple italics."),
                        List.of(new FormRows.Control(addLore, addLore.getWidth()))));
        // The item's own rarity is simply the one selected until another is chosen.
        Rarity own = base.getOrDefault(DataComponents.RARITY, Rarity.COMMON);
        List<Component> rarities = new ArrayList<>();
        for (Rarity rarity : Rarity.values()) rarities.add(rarityLabel(rarity));
        rows.add(
                form.cycle(
                        "rarity",
                        UiText.component("Rarity"),
                        UiText.component("Colors the name: white, yellow, aqua or light purple."),
                        rarities.size(),
                        () -> state.rarity == 0 ? own.ordinal() : state.rarity - 1,
                        value -> state.rarity = value == own.ordinal() ? 0 : value + 1,
                        rarities::get));

        if (spawnEgg(base)) spawnRows(rows, form, base, state, screen, editSpawn);

        if (base.getItem() instanceof BlockItem item)
            blockRows(rows, form, base, item.getBlock(), state, registries, screen);

        enchantmentRows(rows, form, base, state, registries, width, rebuild);

        if (base.isDamageableItem()) {
            rows.add(form.heading("Durability", UiText.component("Durability")));
            rows.add(
                    form.toggle(
                            "unbreakable",
                            UiText.component("Unbreakable"),
                            null,
                            () -> state.unbreakable,
                            () -> state.unbreakable = !state.unbreakable));
            int max = base.getMaxDamage();
            rows.add(
                    form.stepper(
                            "durability",
                            UiText.component("Durability left"),
                            () -> PocketStyle.MUTED,
                            UiText.component("Uses left before it breaks. Blank means new."),
                            () -> state.durability,
                            value -> state.durability = value,
                            65535,
                            UiText.component("%s (new)", max)));
            rows.add(
                    form.stepper(
                            "max_durability",
                            UiText.component("Max durability"),
                            () -> PocketStyle.MUTED,
                            UiText.component("Total uses when new."),
                            () -> state.maxDurability,
                            value -> state.maxDurability = value,
                            65535,
                            Component.literal(String.valueOf(max))));
        }

        rows.add(form.heading("Look", UiText.component("Look")));
        rows.add(
                form.segmented(
                        "glint",
                        UiText.component("Glint"),
                        UiText.component("The enchantment shimmer, with or without enchantments."),
                        List.of(
                                UiText.component("Auto"),
                                UiText.component("On"),
                                UiText.component("Off")),
                        () -> state.glint,
                        value -> state.glint = value));
        rows.add(
                form.entry(
                        "model",
                        UiText.component("Icon"),
                        UiText.component(
                                "Draw it as another item. It keeps working like this one."),
                        () -> {
                            Item item = modelItem(state);
                            return item == null ? base : new ItemStack(item);
                        },
                        () -> {
                            Item item = modelItem(state);
                            return item == null
                                    ? base.getItem().getName(base)
                                    : item.getName(new ItemStack(item));
                        },
                        () ->
                                Minecraft.getInstance()
                                        .gui
                                        .setScreen(
                                                EntryPickerScreen.items(
                                                        screen,
                                                        UiText.component("Choose how it looks"),
                                                        entry ->
                                                                state.model =
                                                                        BuiltInRegistries.ITEM
                                                                                .getKey(
                                                                                        entry.stack()
                                                                                                .getItem())
                                                                                .toString())),
                        () -> !state.model.isBlank(),
                        () -> state.model = ""));
        if (base.is(DYEABLE) || base.has(DataComponents.DYED_COLOR))
            rows.add(
                    form.text(
                            "dye",
                            UiText.component("Dye color"),
                            UiText.component("Hex color such as #3366FF, like dyed leather."),
                            Component.literal("#RRGGBB"),
                            state.dye,
                            7,
                            value -> state.dye = value));
        if (base.is(ItemTags.TRIMMABLE_ARMOR)) {
            var patterns = registryList(registries, Registries.TRIM_PATTERN);
            var materials = registryList(registries, Registries.TRIM_MATERIAL);
            rows.add(
                    form.cycle(
                            "trim_pattern",
                            UiText.component("Trim pattern"),
                            UiText.component("Armor trim design. Needs a material too."),
                            patterns.size() + 1,
                            () -> state.trimPattern,
                            value -> state.trimPattern = value,
                            index ->
                                    index == 0
                                            ? UiText.component("None")
                                            : ((TrimPattern) patterns.get(index - 1).value())
                                                    .description()));
            rows.add(
                    form.cycle(
                            "trim_material",
                            UiText.component("Trim material"),
                            UiText.component("The trim's color."),
                            materials.size() + 1,
                            () -> state.trimMaterial,
                            value -> state.trimMaterial = value,
                            index ->
                                    index == 0
                                            ? UiText.component("None")
                                            : ((TrimMaterial) materials.get(index - 1).value())
                                                    .description()));
        }

        rows.add(form.heading("Behavior", UiText.component("Behavior")));
        if (!base.has(DataComponents.DAMAGE_RESISTANT))
            rows.add(
                    form.toggle(
                            "fire",
                            UiText.component("Fire resistant"),
                            UiText.component(
                                    "Survives fire and lava as a dropped item, like netherite."),
                            () -> state.fireResistant,
                            () -> state.fireResistant = !state.fireResistant));
        rows.add(
                form.toggle(
                        "glider",
                        UiText.component("Glider"),
                        UiText.component("Lets you glide like elytra when worn."),
                        () -> state.glider,
                        () -> state.glider = !state.glider));
        rows.add(
                form.toggle(
                        "hide_tooltip",
                        UiText.component("Hide tooltip"),
                        null,
                        () -> state.hideTooltip,
                        () -> state.hideTooltip = !state.hideTooltip));
        if (!base.isDamageableItem())
            rows.add(
                    form.stepper(
                            "max_stack",
                            UiText.component("Stack size"),
                            () -> PocketStyle.MUTED,
                            UiText.component("How many fit in one slot, up to 99."),
                            () -> state.maxStack,
                            value -> state.maxStack = value,
                            99,
                            Component.literal(String.valueOf(base.getMaxStackSize()))));
        rows.add(
                form.stepper(
                        "repair_cost",
                        UiText.component("Anvil cost"),
                        () -> PocketStyle.MUTED,
                        UiText.component("Extra levels anvils charge to repair or rename it."),
                        () -> state.repairCost,
                        value -> state.repairCost = value,
                        1000,
                        Component.literal("0")));

        if (base.getItem() instanceof BlockItem)
            rows.add(
                    checked(
                            form,
                            "can_place_on",
                            UiText.component("Can place on"),
                            UiText.component(
                                    "Blocks it can be placed on in Adventure mode, such as stone, #logs."),
                            "stone, #logs",
                            state.canPlaceOn,
                            value -> state.canPlaceOn = value,
                            () -> blocks(state.canPlaceOn, registries) != null));
        rows.add(
                checked(
                        form,
                        "can_break",
                        UiText.component("Can break"),
                        UiText.component(
                                "Blocks it can break in Adventure mode, such as stone, #logs."),
                        "stone, #logs",
                        state.canBreak,
                        value -> state.canBreak = value,
                        () -> blocks(state.canBreak, registries) != null));
        rows.add(
                checked(
                        form,
                        "components",
                        UiText.component("Other components"),
                        UiText.component(
                                "Any other item components, written as in /give and separated by commas."),
                        "food={nutrition:4,saturation:2}",
                        state.components,
                        value -> state.components = value,
                        () -> components(base, state.components, registries) != null));

        rows.add(form.heading("Attributes", UiText.component("Attributes")));
        rows.add(
                form.note(
                        UiText.component(
                                "Added on top of the item's own bonuses while it is in the chosen slot. Use negative numbers to lower a value."),
                        PocketStyle.MUTED,
                        width));
        rows.add(
                form.cycle(
                        "modifier_slot",
                        UiText.component("Active in"),
                        UiText.component("Where the item must be for these bonuses to apply."),
                        SLOTS.size(),
                        () -> slotIndex(base, state),
                        value -> state.modifierSlot = value,
                        index -> UiText.component(SLOT_NAMES.get(index))));
        List<Holder<Attribute>> attributes = new ArrayList<>();
        BuiltInRegistries.ATTRIBUTE.listElements().forEach(attributes::add);
        attributes.sort(Comparator.comparing(holder -> attributeName(holder).getString()));
        for (var attribute : attributes) {
            EditBox amount =
                    form.textBox(
                            attributeName(attribute),
                            state.modifiers.getOrDefault(attribute, ""),
                            12,
                            value -> state.modifiers.put(attribute, value));
            amount.setHint(Component.literal("+0"));
            rows.add(
                    form.labeled(
                            "attribute:" + attribute.getRegisteredName(),
                            attributeName(attribute),
                            () ->
                                    FormRows.parseDouble(
                                                            state.modifiers.getOrDefault(
                                                                    attribute, ""))
                                                    != null
                                            ? PocketStyle.TEXT
                                            : PocketStyle.MUTED,
                            Component.literal(attribute.getRegisteredName()),
                            List.of(FormRows.Control.flex(amount))));
        }
    }

    /** A text row whose label turns amber while its text is not valid and so is left out. */
    private static PocketList.Row checked(
            FormRows form,
            String key,
            Component label,
            Component tooltip,
            String example,
            String value,
            Consumer<String> set,
            BooleanSupplier valid) {
        // Checked as it is typed, not on every frame.
        boolean[] fits = {value.isBlank() || valid.getAsBoolean()};
        EditBox box =
                form.textBox(
                        label,
                        value,
                        32500,
                        text -> {
                            set.accept(text);
                            fits[0] = text.isBlank() || valid.getAsBoolean();
                        });
        box.setHint(Component.literal(example));
        return form.labeled(
                key,
                label,
                () ->
                        !fits[0]
                                ? PocketStyle.AMBER
                                : box.getValue().isBlank() ? PocketStyle.MUTED : PocketStyle.TEXT,
                tooltip,
                List.of(FormRows.Control.flex(box)));
    }

    /** The state a block item places, and what its block entity starts with. */
    private static void blockRows(
            List<PocketList.Row> rows,
            FormRows form,
            ItemStack base,
            Block block,
            State state,
            HolderLookup.Provider registries,
            Screen screen) {
        if (!block.getStateDefinition().getProperties().isEmpty()) {
            rows.add(form.heading("Block state", UiText.component("Block state")));
            BlockForm.itemRows(rows, form, block, state.block);
        }
        var fields = BlockItemData.fields(base, registries);
        if (fields.isEmpty()) return;
        rows.add(form.heading("Block entity", UiText.component("Block entity")));
        new DataFieldRows(
                        form,
                        screen,
                        BuiltInRegistries.BLOCK.getKey(block).getPath(),
                        state.blockData,
                        state.blockDrafts,
                        registries)
                .add(rows, fields);
    }

    private static Item modelItem(State state) {
        Identifier id = state.model.isBlank() ? null : Identifier.tryParse(state.model.strip());
        if (id == null) return null;
        return BuiltInRegistries.ITEM.getOptional(id).orElse(null);
    }

    /** A spawn egg's entity: which one, and its attributes through the entity form. */
    private static void spawnRows(
            List<PocketList.Row> rows,
            FormRows form,
            ItemStack base,
            State state,
            Screen screen,
            Runnable editSpawn) {
        rows.add(form.heading("Spawns", UiText.component("Spawns")));
        rows.add(
                form.entry(
                        "spawn_type",
                        UiText.component("Entity"),
                        UiText.component("What the egg spawns when used."),
                        () -> CommandChoices.entityIcon(spawnType(base, state)),
                        () -> spawnType(base, state).getDescription(),
                        () ->
                                Minecraft.getInstance()
                                        .gui
                                        .setScreen(
                                                EntryPickerScreen.entities(
                                                        screen,
                                                        UiText.component(
                                                                "Choose what the egg spawns"),
                                                        entry -> state.spawns(entry.type()))),
                        () -> state.spawnType != null,
                        () -> state.spawns(null)));
        Button edit =
                PocketStyle.button(UiText.component("Edit entity…"), button -> editSpawn.run())
                        .build();
        rows.add(
                form.labeled(
                        "spawn_edit",
                        UiText.component("Attributes"),
                        () -> state.spawn.blank() ? PocketStyle.MUTED : PocketStyle.SIGNAL,
                        UiText.component(
                                "Name, equipment, effects, riders and everything else the summon menu sets."),
                        List.of(new FormRows.Control(edit, edit.getWidth()))));
    }

    private static void enchantmentRows(
            List<PocketList.Row> rows,
            FormRows form,
            ItemStack base,
            State state,
            HolderLookup.Provider registries,
            int width,
            Runnable rebuild) {
        List<Holder<Enchantment>> all = registryList(registries, Registries.ENCHANTMENT);
        boolean book =
                storedType(base) == DataComponents.STORED_ENCHANTMENTS || base.is(Items.BOOK);
        List<Holder<Enchantment>> fitting = new ArrayList<>(), other = new ArrayList<>();
        for (var holder : all)
            if (book
                    || holder.value().canEnchant(base)
                    || state.enchantments.getOrDefault(holder, 0) > 0) fitting.add(holder);
            else other.add(holder);
        Comparator<Holder<Enchantment>> order =
                Comparator.comparing(
                                (Holder<Enchantment> holder) -> holder.is(EnchantmentTags.CURSE))
                        .thenComparing(holder -> holder.value().description().getString());
        fitting.sort(order);
        other.sort(order);
        Button max =
                PocketStyle.button(
                                UiText.component("Best"),
                                button -> {
                                    state.enchantments.clear();
                                    for (var holder :
                                            ItemCommandText.bestEnchantments(base, registries))
                                        state.enchantments.put(
                                                holder, holder.value().getMaxLevel());
                                    state.enchantmentsEdited = true;
                                    rebuild.run();
                                })
                        .tooltip(
                                Tooltip.create(
                                        UiText.component(
                                                "Every compatible enchantment at its highest level, without curses.")))
                        .build();
        max.active = !fitting.isEmpty() && !book;
        Button clear =
                PocketStyle.button(
                                UiText.component("Clear"),
                                button -> {
                                    state.enchantments.clear();
                                    state.enchantmentsEdited = true;
                                    rebuild.run();
                                })
                        .build();
        // Typing a level edits in place, without a rebuild; Clear follows along.
        Runnable levelsChanged = () -> clear.active = !state.enchantments.isEmpty();
        levelsChanged.run();
        rows.add(
                form.section(
                        "Enchantments",
                        UiText.component("Enchantments"),
                        List.of(max, clear),
                        () -> {
                            int set = state.enchantments.size();
                            return set == 0 ? Component.empty() : UiText.component("%s set", set);
                        }));
        if (fitting.isEmpty())
            rows.add(
                    form.note(
                            UiText.component(
                                    "Nothing enchants this item normally. Commands can still add any enchantment below."),
                            PocketStyle.MUTED,
                            width));
        for (var holder : fitting)
            rows.add(enchantmentRow(form, base, state, holder, book, levelsChanged));
        if (other.isEmpty()) return;
        rows.add(
                form.disclosure(
                        "other_enchantments",
                        UiText.component("Other enchantments (%s)", other.size()),
                        UiText.component(
                                "Enchantments this item cannot get from a table or anvil. Commands allow them anyway."),
                        () -> state.allEnchantments || fitting.isEmpty(),
                        () -> {
                            state.allEnchantments = !state.allEnchantments;
                            rebuild.run();
                        }));
        if (state.allEnchantments || fitting.isEmpty())
            for (var holder : other)
                rows.add(enchantmentRow(form, base, state, holder, book, levelsChanged));
    }

    private static PocketList.Row enchantmentRow(
            FormRows form,
            ItemStack base,
            State state,
            Holder<Enchantment> holder,
            boolean book,
            Runnable levelsChanged) {
        int maxLevel = holder.value().getMaxLevel();
        return form.stepper(
                "enchantment:" + holder.getRegisteredName(),
                holder.value().description(),
                () -> enchantmentColor(base, state, holder, book),
                enchantmentTooltip(base, state, holder, book),
                () -> state.enchantments.getOrDefault(holder, 0),
                level -> {
                    state.enchantmentsEdited = true;
                    if (level <= 0) state.enchantments.remove(holder);
                    else state.enchantments.put(holder, level);
                    levelsChanged.run();
                },
                255,
                UiText.component("max %s", maxLevel));
    }

    private static int enchantmentColor(
            ItemStack base, State state, Holder<Enchantment> holder, boolean book) {
        int level = state.enchantments.getOrDefault(holder, 0);
        boolean conflict =
                state.enchantments.keySet().stream()
                        .anyMatch(
                                other ->
                                        !other.equals(holder)
                                                && !Enchantment.areCompatible(other, holder));
        if (conflict) return PocketStyle.AMBER;
        if (level > 0)
            return holder.is(EnchantmentTags.CURSE) ? PocketStyle.RED : PocketStyle.SIGNAL;
        return book || holder.value().canEnchant(base) ? PocketStyle.TEXT : PocketStyle.MUTED;
    }

    private static Component enchantmentTooltip(
            ItemStack base, State state, Holder<Enchantment> holder, boolean book) {
        var text =
                UiText.component(
                        "Level 1–%s normally. Blank removes it.", holder.value().getMaxLevel());
        if (!book && !holder.value().canEnchant(base))
            text.append("\n").append(UiText.component("This item cannot normally have it."));
        for (var other : state.enchantments.keySet())
            if (!other.equals(holder) && !Enchantment.areCompatible(other, holder))
                text.append("\n")
                        .append(
                                UiText.component(
                                        "Conflicts with %s.", other.value().description()));
        if (holder.is(EnchantmentTags.CURSE))
            text.append("\n").append(UiText.component("A curse."));
        return text;
    }

    static Component attributeName(Holder<Attribute> attribute) {
        return Component.translatable(attribute.value().getDescriptionId());
    }

    private static Component rarityLabel(Rarity rarity) {
        return Component.literal(rarityName(rarity)).withStyle(rarity.color());
    }

    private static String rarityName(Rarity rarity) {
        return switch (rarity) {
            case COMMON -> UiText.text("Common");
            case UNCOMMON -> UiText.text("Uncommon");
            case RARE -> UiText.text("Rare");
            case EPIC -> UiText.text("Epic");
        };
    }
}
