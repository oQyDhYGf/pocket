package io.github.oqydhygf.pocket.client.screen;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;

/** Writes an item stack as a command item argument and finds its best enchantments. */
final class ItemCommandText {
    /** Picked first when two enchantments exclude each other. */
    private static final List<String> PREFERRED =
            List.of(
                    "minecraft:sharpness",
                    "minecraft:protection",
                    "minecraft:fortune",
                    "minecraft:mending",
                    "minecraft:loyalty",
                    "minecraft:channeling",
                    "minecraft:multishot",
                    "minecraft:depth_strider",
                    "minecraft:density");

    /**
     * Components holding player-written text, directly or inside saved entities, blocks and items,
     * which must stay exactly as typed even where it looks like an ID.
     */
    private static final Set<String> TEXT_COMPONENTS =
            Set.of(
                    "custom_name",
                    "item_name",
                    "lore",
                    "written_book_content",
                    "writable_book_content",
                    "custom_data",
                    "custom_model_data",
                    "entity_data",
                    "bucket_entity_data",
                    "block_entity_data",
                    "container",
                    "bundle_contents",
                    "charged_projectiles",
                    "use_remainder",
                    "profile");

    private static final Pattern DEFAULT_ID = Pattern.compile("\"minecraft:([a-z0-9_./-]+)\"");

    private ItemCommandText() {}

    /** {@code "minecraft:sharpness"} reads the same as {@code "sharpness"}, and is shorter. */
    static String shortenIds(String snbt) {
        return DEFAULT_ID.matcher(snbt).replaceAll("\"$1\"");
    }

    /** {@code id[component=value,...]} with every component that differs from the item's own. */
    static String argument(ItemStack stack, HolderLookup.Provider registries) {
        String id = shortId(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        List<String> components = new ArrayList<>();
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        for (Map.Entry<DataComponentType<?>, Optional<?>> entry :
                stack.getComponentsPatch().entrySet()) {
            DataComponentType<?> type = entry.getKey();
            var key = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(type);
            if (key == null || type.isTransient()) continue;
            String name = shortId(key.toString());
            if (entry.getValue().isEmpty()) {
                components.add("!" + name);
                continue;
            }
            encode(type, entry.getValue().get(), ops)
                    .ifPresent(value -> components.add(component(name, value)));
        }
        return components.isEmpty() ? id : id + "[" + String.join(",", components) + "]";
    }

    /** {@code name=value}, with IDs shortened unless the value can hold typed text. */
    static String component(String name, String value) {
        // Modifiers only hold text when one is given its own line in the tooltip.
        boolean text =
                holdsText(name)
                        || shortId(name).equals("attribute_modifiers")
                                && value.contains("display:");
        return name + "=" + (text ? value : shortenIds(value));
    }

    /** Whether a component can hold text a player wrote. */
    static boolean holdsText(String component) {
        return TEXT_COMPONENTS.contains(shortId(component));
    }

    @SuppressWarnings("unchecked")
    private static <T> Optional<String> encode(
            DataComponentType<T> type, Object value, RegistryOps<Tag> ops) {
        try {
            return type.codecOrThrow().encodeStart(ops, (T) value).result().map(Object::toString);
        } catch (RuntimeException exception) {
            return Optional.empty();
        }
    }

    static String shortId(String id) {
        return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
    }

    /**
     * Every non-curse enchantment the item accepts, at its maximum level, skipping ones that
     * conflict with an earlier pick.
     */
    static List<Holder<Enchantment>> bestEnchantments(
            ItemStack stack, HolderLookup.Provider registries) {
        var lookup = registries.lookup(Registries.ENCHANTMENT);
        if (lookup.isEmpty()) return List.of();
        List<Holder<Enchantment>> candidates = new ArrayList<>();
        lookup.get()
                .listElements()
                .filter(holder -> !holder.is(EnchantmentTags.CURSE))
                .filter(holder -> holder.value().canEnchant(stack))
                .forEach(candidates::add);
        candidates.sort(
                Comparator.comparingInt(
                                (Holder<Enchantment> holder) -> {
                                    int index = PREFERRED.indexOf(name(holder));
                                    return index < 0 ? PREFERRED.size() : index;
                                })
                        .thenComparing(ItemCommandText::name));
        List<Holder<Enchantment>> chosen = new ArrayList<>();
        for (var candidate : candidates)
            if (chosen.stream().allMatch(other -> Enchantment.areCompatible(other, candidate)))
                chosen.add(candidate);
        return chosen;
    }

    private static String name(Holder<Enchantment> holder) {
        return holder.unwrapKey().map(key -> key.identifier().toString()).orElse("");
    }
}
