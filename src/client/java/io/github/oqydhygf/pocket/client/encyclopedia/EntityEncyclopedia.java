package io.github.oqydhygf.pocket.client.encyclopedia;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Registered entity types with the values every new entity of that type starts with. Nothing here
 * needs a world: sizes and attribute defaults come from the type itself.
 */
public final class EntityEncyclopedia {
    private EntityEncyclopedia() {}

    private static final Set<EntityType<?>> NEVER_DESPAWN =
            Set.of(
                    EntityTypes.ENDER_DRAGON,
                    EntityTypes.WITHER,
                    EntityTypes.WARDEN,
                    EntityTypes.ELDER_GUARDIAN);

    public enum Kind {
        HOSTILE(UiText.mark("Hostile mobs")),
        ANIMAL(UiText.mark("Animals")),
        WATER(UiText.mark("Water mobs")),
        AMBIENT(UiText.mark("Ambient mobs")),
        OTHER_LIVING(UiText.mark("Other living")),
        NON_LIVING(UiText.mark("Objects and effects"));

        public final String label;

        Kind(String label) {
            this.label = label;
        }

        static Kind of(EntityType<?> type, boolean living) {
            if (!living) return NON_LIVING;
            return switch (type.getCategory()) {
                case MONSTER -> HOSTILE;
                case CREATURE -> ANIMAL;
                case AMBIENT -> AMBIENT;
                case WATER_CREATURE, WATER_AMBIENT, UNDERGROUND_WATER_CREATURE, AXOLOTLS -> WATER;
                case MISC -> OTHER_LIVING;
            };
        }
    }

    /**
     * Whether an ordinary mob of a type despawns far from players, or null when only a world can
     * tell: the rule belongs to each mob class, not to its category.
     */
    @FunctionalInterface
    public interface DespawnCheck {
        Boolean despawns(EntityType<?> type);
    }

    /** One entity type; {@code attributes} is null for entities without health. */
    public record Entry(
            EntityType<?> type,
            String id,
            String name,
            Kind kind,
            AttributeSupplier attributes,
            DespawnCheck despawnCheck) {
        public boolean living() {
            return attributes != null;
        }

        /**
         * Without a world, the category's default, which a few mobs override. Bosses never despawn,
         * and wardens and elder guardians stay even though they are monsters.
         */
        public boolean despawnsFarAway() {
            if (NEVER_DESPAWN.contains(type)) return false;
            Boolean known = despawnCheck.despawns(type);
            return known != null ? known : living() && !category().isPersistent();
        }

        public MetricValue value(EntityMetric metric) {
            return metric.value(this);
        }

        public float width() {
            return type.getDimensions().width();
        }

        public float height() {
            return type.getDimensions().height();
        }

        public float eyeHeight() {
            return type.getDimensions().eyeHeight();
        }

        /** Free space a natural spawn needs, which some mobs enlarge beyond their hitbox. */
        public AABB spawnBox() {
            return type.getSpawnAABB(0, 0, 0);
        }

        /** An attachment point relative to the feet, or null when the type has none. */
        public Vec3 attachment(EntityAttachment attachment) {
            try {
                return type.getDimensions().attachments().getNullable(attachment, 0, 0);
            } catch (RuntimeException exception) {
                return null;
            }
        }

        /** Base value of an attribute this type has, or NaN. */
        public double attribute(Holder<Attribute> attribute) {
            return attributes != null && attributes.hasAttribute(attribute)
                    ? attributes.getBaseValue(attribute)
                    : Double.NaN;
        }

        /** Its tags, vanilla ones without their namespace; null outside a world. */
        public List<String> tags() {
            return EncyclopediaTags.names(BuiltInRegistries.ENTITY_TYPE.wrapAsHolder(type));
        }

        /** Every attribute this type starts with, in registry order. */
        public List<Holder.Reference<Attribute>> attributeList() {
            if (attributes == null) return List.of();
            return BuiltInRegistries.ATTRIBUTE
                    .listElements()
                    .filter(attributes::hasAttribute)
                    .toList();
        }

        public MobCategory category() {
            return type.getCategory();
        }

        String searchText() {
            return (name + " " + id).toLowerCase(Locale.ROOT);
        }
    }

    /** Every entity type enabled by {@code features}, sorted by name. */
    public static List<Entry> entries(FeatureFlagSet features, DespawnCheck despawnCheck) {
        List<Entry> entries = new ArrayList<>();
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            if (!type.isEnabled(features)) continue;
            AttributeSupplier attributes = attributes(type);
            entries.add(
                    new Entry(
                            type,
                            BuiltInRegistries.ENTITY_TYPE.getKey(type).toString(),
                            type.getDescription().getString(),
                            Kind.of(type, attributes != null),
                            attributes,
                            despawnCheck));
        }
        entries.sort(
                Comparator.comparing((Entry entry) -> entry.name().toLowerCase(Locale.ROOT))
                        .thenComparing(Entry::id));
        return List.copyOf(entries);
    }

    @SuppressWarnings("unchecked")
    private static AttributeSupplier attributes(EntityType<?> type) {
        if (!DefaultAttributes.hasSupplier(type)) return null;
        try {
            return DefaultAttributes.getSupplier((EntityType<? extends LivingEntity>) type);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /**
     * Entries whose name or ID contains every word of the query, optionally of one kind. Words
     * starting with # match tags instead.
     */
    public static List<Entry> search(List<Entry> entries, String query, Kind kind) {
        String[] words = query.toLowerCase(Locale.ROOT).trim().split("\\s+");
        List<Predicate<Holder<EntityType<?>>>> tags = new ArrayList<>();
        for (String word : words)
            tags.add(
                    EncyclopediaTags.tagWord(word)
                            ? EncyclopediaTags.filter(BuiltInRegistries.ENTITY_TYPE, word)
                            : null);
        return entries.stream()
                .filter(entry -> kind == null || entry.kind() == kind)
                .filter(
                        entry -> {
                            String text = entry.searchText();
                            for (int i = 0; i < words.length; i++) {
                                var tag = tags.get(i);
                                // An unfinished #word filters nothing until it names a tag.
                                boolean passes =
                                        EncyclopediaTags.tagWord(words[i])
                                                ? tag == null
                                                        || tag.test(
                                                                BuiltInRegistries.ENTITY_TYPE
                                                                        .wrapAsHolder(entry.type()))
                                                : text.contains(words[i]);
                                if (!passes) return false;
                            }
                            return true;
                        })
                .toList();
    }

    /**
     * Sorted copy; with a metric, entries without a value go last and names break ties. Exact name
     * matches for the query come first when sorting by name.
     */
    public static List<Entry> sorted(
            List<Entry> entries, EntityMetric metric, boolean descending, String query) {
        Comparator<Entry> order =
                metric == null
                        ? Comparator.comparing(
                                (Entry entry) -> entry.name().toLowerCase(Locale.ROOT))
                        : Comparator.comparingDouble(entry -> entry.value(metric).min());
        if (descending) order = order.reversed();
        if (metric != null)
            order =
                    Comparator.<Entry, Boolean>comparing(entry -> !entry.value(metric).available())
                            .thenComparing(order);
        String exact = query.trim().toLowerCase(Locale.ROOT);
        if (metric == null && !exact.isEmpty())
            order =
                    Comparator.<Entry, Boolean>comparing(
                                    entry ->
                                            !entry.name().toLowerCase(Locale.ROOT).equals(exact)
                                                    && !entry.id().endsWith(":" + exact))
                            .thenComparing(order);
        return entries.stream()
                .sorted(
                        order.thenComparing(entry -> entry.name().toLowerCase(Locale.ROOT))
                                .thenComparing(Entry::id))
                .toList();
    }
}
