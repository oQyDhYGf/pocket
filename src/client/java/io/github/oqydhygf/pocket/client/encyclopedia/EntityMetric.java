package io.github.oqydhygf.pocket.client.encyclopedia;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;

/** Sortable entity facts; sizes are in blocks. */
public enum EntityMetric implements EncyclopediaProperty<EntityEncyclopedia.Entry> {
    KIND(
            Group.SPAWNING,
            UiText.mark("Kind"),
            UiText.mark(
                    "Hostile mobs, animals, water and ambient mobs, other living entities, or objects."),
            entry -> choice(entry.kind().ordinal(), entry.kind().label),
            List.of(
                    EntityEncyclopedia.Kind.HOSTILE.label,
                    EntityEncyclopedia.Kind.ANIMAL.label,
                    EntityEncyclopedia.Kind.WATER.label,
                    EntityEncyclopedia.Kind.AMBIENT.label,
                    EntityEncyclopedia.Kind.OTHER_LIVING.label,
                    EntityEncyclopedia.Kind.NON_LIVING.label)),
    CATEGORY(
            Group.SPAWNING,
            UiText.mark("Mob category"),
            UiText.mark("The spawning category whose mob cap and despawn distance it uses."),
            entry -> choice(entry.category().ordinal(), categoryName(entry.category())),
            java.util.Arrays.stream(MobCategory.values()).map(EntityMetric::categoryName).toList()),
    WIDTH(Group.SIZE, UiText.mark("Width"), "", entry -> size(entry.width())),
    LENGTH(
            Group.SIZE,
            UiText.mark("Length"),
            UiText.mark("Hitboxes are square, so this equals the width."),
            entry -> size(entry.width())),
    HEIGHT(Group.SIZE, UiText.mark("Height"), "", entry -> size(entry.height())),
    EYE_HEIGHT(Group.SIZE, UiText.mark("Eye height"), "", entry -> size(entry.eyeHeight())),
    VOLUME(
            Group.SIZE,
            UiText.mark("Volume"),
            "",
            entry -> size(entry.width() * entry.width() * entry.height())),
    SPAWN_WIDTH(
            Group.SIZE,
            UiText.mark("Spawn space width"),
            UiText.mark("Free space a natural spawn needs; larger than the hitbox for some mobs."),
            entry -> size(entry.spawnBox().getXsize())),
    SPAWN_HEIGHT(
            Group.SIZE,
            UiText.mark("Spawn space height"),
            "",
            entry -> size(entry.spawnBox().getYsize())),
    BABY_WIDTH(Group.SIZE, UiText.mark("Baby width"), "", entry -> baby(entry, false)),
    BABY_HEIGHT(Group.SIZE, UiText.mark("Baby height"), "", entry -> baby(entry, true)),
    SCALABLE(
            Group.SIZE,
            UiText.mark("Scales with size"),
            UiText.mark(
                    "The Scale attribute resizes its hitbox, and so does being a baby for types that have babies."),
            // Only living entities have the Scale attribute or babies.
            entry -> MetricValue.flag(entry.living() && !entry.type().getDimensions().fixed()),
            true),
    RIDER_HEIGHT(
            Group.SIZE,
            UiText.mark("Rider seat height"),
            UiText.mark("Where a single rider sits, above its feet. Camels are measured standing."),
            EntityMetric::seatHeight),
    RIDING_OFFSET(
            Group.SIZE,
            UiText.mark("Riding offset"),
            UiText.mark("Where its feet sit relative to a vehicle's seat; negative is lower."),
            // The vehicle attachment is subtracted from the seat, so it is the opposite offset.
            entry -> {
                MetricValue point = attachmentHeight(entry, EntityAttachment.VEHICLE);
                return point.available() ? MetricValue.number(0 - point.min()) : point;
            }),
    NAME_TAG_HEIGHT(
            Group.SIZE,
            UiText.mark("Name tag height"),
            UiText.mark("Where its name tag is drawn, above its feet."),
            // The renderer lifts the tag half a block above the attachment point.
            entry -> {
                MetricValue point = attachmentHeight(entry, EntityAttachment.NAME_TAG);
                return point.available() ? size(point.min() + 0.5) : point;
            }),
    UNDEAD(
            Group.TRAITS,
            UiText.mark("Undead"),
            UiText.mark(
                    "Smite hurts it more, healing and harming are swapped, and poison and regeneration do nothing."),
            entry -> tagged(entry, EntityTypeTags.UNDEAD),
            true),
    ARTHROPOD(
            Group.TRAITS,
            UiText.mark("Arthropod"),
            UiText.mark("Bane of Arthropods hurts it more."),
            entry -> tagged(entry, EntityTypeTags.SENSITIVE_TO_BANE_OF_ARTHROPODS),
            true),
    AQUATIC(
            Group.TRAITS,
            UiText.mark("Aquatic"),
            UiText.mark("Impaling hurts it more."),
            entry -> tagged(entry, EntityTypeTags.SENSITIVE_TO_IMPALING),
            true),
    FIRE_IMMUNE(
            Group.TRAITS,
            UiText.mark("Fire immune"),
            UiText.mark("Fire and lava do not hurt it."),
            entry -> MetricValue.flag(entry.type().fireImmune()),
            true),
    BREATHES_UNDERWATER(
            Group.TRAITS,
            UiText.mark("Breathes underwater"),
            UiText.mark("Never runs out of air underwater."),
            entry -> {
                var facts = living(entry);
                return facts == null
                        ? MetricValue.unavailable()
                        : MetricValue.flag(facts.breathesUnderwater());
            },
            true),
    FREEZE_IMMUNE(
            Group.TRAITS,
            UiText.mark("Immune to freezing"),
            UiText.mark("Powder snow does not hurt it."),
            entry -> {
                var facts = living(entry);
                return facts == null
                        ? MetricValue.unavailable()
                        : MetricValue.flag(!facts.freezes());
            },
            true),
    FALL_IMMUNE(
            Group.TRAITS,
            UiText.mark("No fall damage"),
            UiText.mark("Falling never hurts it."),
            // Vanilla skips fall damage for the tag, and scales it by this attribute.
            entry -> {
                if (!entry.living() || Minecraft.getInstance().level == null)
                    return MetricValue.unavailable();
                return MetricValue.flag(
                        BuiltInRegistries.ENTITY_TYPE
                                        .wrapAsHolder(entry.type())
                                        .is(EntityTypeTags.FALL_DAMAGE_IMMUNE)
                                || entry.attribute(Attributes.FALL_DAMAGE_MULTIPLIER) == 0);
            },
            true),
    HURT_BY_WATER(
            Group.TRAITS,
            UiText.mark("Hurt by water"),
            UiText.mark("Water, rain and splash water bottles hurt it."),
            entry -> livingFact(entry, EntitySamples.Facts::hurtByWater),
            true),
    LEASHABLE(
            Group.TRAITS,
            UiText.mark("Leashable"),
            UiText.mark(
                    "A lead can be tied to a newly spawned one. Most monsters refuse leads; some mobs change once tamed or angered."),
            entry -> {
                var facts = EntitySamples.of(entry.type());
                return facts == null
                        ? MetricValue.unavailable()
                        : MetricValue.flag(facts.leashable());
            },
            true),
    BUCKETABLE(
            Group.TRAITS,
            UiText.mark("Bucketable"),
            UiText.mark("A water bucket can scoop it up, like fish, axolotls and tadpoles."),
            entry -> livingFact(entry, EntitySamples.Facts::bucketable),
            true),
    SHEARABLE(
            Group.TRAITS,
            UiText.mark("Shearable"),
            UiText.mark(
                    "Shears take something off it when it has something to give, like a sheep's wool or a snow golem's pumpkin. Saddles, harnesses and llama carpets also come off with shears."),
            entry -> livingFact(entry, EntitySamples.Facts::shearable),
            true),
    SADDLEABLE(
            Group.TRAITS,
            UiText.mark("Saddleable"),
            UiText.mark("Can wear a saddle; horses and the like must be tamed and grown first."),
            entry -> tagged(entry, EntityTypeTags.CAN_EQUIP_SADDLE),
            true),
    MAX_HEALTH(
            Group.ATTRIBUTES,
            UiText.mark("Max health"),
            "",
            entry -> size(entry.attribute(Attributes.MAX_HEALTH))),
    ARMOR(
            Group.ATTRIBUTES,
            UiText.mark("Armor"),
            "",
            entry -> size(entry.attribute(Attributes.ARMOR))),
    ATTACK_DAMAGE(
            Group.ATTRIBUTES,
            UiText.mark("Attack damage"),
            "",
            entry -> size(entry.attribute(Attributes.ATTACK_DAMAGE))),
    MOVEMENT_SPEED(
            Group.ATTRIBUTES,
            UiText.mark("Movement speed"),
            "",
            entry -> size(entry.attribute(Attributes.MOVEMENT_SPEED))),
    FOLLOW_RANGE(
            Group.ATTRIBUTES,
            UiText.mark("Follow range"),
            "",
            entry -> size(entry.attribute(Attributes.FOLLOW_RANGE))),
    KNOCKBACK_RESISTANCE(
            Group.ATTRIBUTES,
            UiText.mark("Knockback resistance"),
            "",
            entry -> size(entry.attribute(Attributes.KNOCKBACK_RESISTANCE))),
    MOB_CAP(
            Group.SPAWNING,
            UiText.mark("Mob cap"),
            UiText.mark("Per 289 spawnable chunks: one player's worth."),
            entry -> {
                int max = entry.category().getMaxInstancesPerChunk();
                return max < 0 ? MetricValue.unavailable() : MetricValue.number(max);
            }),
    DESPAWN_DISTANCE(
            Group.SPAWNING,
            UiText.mark("Despawn distance"),
            UiText.mark(
                    "Despawns at once beyond this distance from every player who is not a spectator, and randomly beyond 32, unless persistent."),
            entry ->
                    entry.despawnsFarAway()
                            ? MetricValue.number(entry.category().getDespawnDistance())
                            : MetricValue.unavailable()),
    TRACKING_RANGE(
            Group.SPAWNING,
            UiText.mark("Tracking range"),
            UiText.mark(
                    "How far away players receive it, in blocks, measured horizontally. The server's view distance caps it."),
            // Markers exist only on the server.
            entry ->
                    entry.type() == EntityTypes.MARKER
                            ? new MetricValue(Double.NaN, Double.NaN, UiText.text("Never sent"))
                            : MetricValue.number(entry.type().clientTrackingRange() * 16)),
    UPDATE_INTERVAL(
            Group.SPAWNING,
            UiText.mark("Update interval"),
            UiText.mark("Ticks between position updates."),
            // Hanging and static entities send updates only when something changes.
            entry ->
                    entry.type().updateInterval() == Integer.MAX_VALUE
                            ? new MetricValue(
                                    Double.NaN, Double.NaN, UiText.text("Only when changed"))
                            : MetricValue.number(entry.type().updateInterval())),
    FRIENDLY(
            Group.SPAWNING,
            UiText.mark("Spawns in Peaceful"),
            UiText.mark(
                    "Natural spawning can place it when the difficulty is Peaceful. Monsters also need the spawn_monsters game rule."),
            // Misc types (villagers, golems, objects) are outside natural mob spawning. Peaceful
            // stops only the types marked for it, not the whole monster category.
            entry ->
                    entry.category() == MobCategory.MISC
                            ? MetricValue.unavailable()
                            : MetricValue.flag(entry.type().isAllowedInPeaceful()),
            true),
    PEACEFUL(
            Group.SPAWNING,
            UiText.mark("Stays in Peaceful"),
            UiText.mark("Not removed when the difficulty is Peaceful."),
            // Shulker bullets remove themselves on Peaceful although their type allows it.
            entry ->
                    MetricValue.flag(
                            entry.type().isAllowedInPeaceful()
                                    && entry.type() != EntityTypes.SHULKER_BULLET),
            true),
    SPAWNS_FAR(
            Group.SPAWNING,
            UiText.mark("Spawns far from players"),
            UiText.mark(
                    "Natural spawning can place it beyond its despawn distance: 128 blocks, or 64 for water ambient mobs."),
            // Misc types never spawn naturally, and a mob that would despawn out there is
            // turned away even when its type allows far spawns.
            entry ->
                    entry.category() == MobCategory.MISC
                            ? MetricValue.unavailable()
                            : MetricValue.flag(
                                    entry.type().canSpawnFarFromPlayer()
                                            && !entry.despawnsFarAway()),
            true),
    SUMMONABLE(
            Group.SPAWNING,
            UiText.mark("Summonable"),
            "",
            entry -> MetricValue.flag(entry.type().canSummon()),
            true),
    SAVED(
            Group.SPAWNING,
            UiText.mark("Saved with chunks"),
            UiText.mark("Stored in the chunk it is in. Players are saved separately."),
            entry -> MetricValue.flag(entry.type().canSerialize()),
            true);

    public enum Group {
        SIZE(UiText.mark("Size")),
        ATTRIBUTES(UiText.mark("Attributes")),
        TRAITS(UiText.mark("Traits")),
        SPAWNING(UiText.mark("Spawning and tracking"));

        public final String label;

        Group(String label) {
            this.label = label;
        }
    }

    private final Group group;
    private final String label;
    private final String description;
    private final Function<EntityEncyclopedia.Entry, MetricValue> value;
    private final boolean binary;
    private final List<String> options;

    EntityMetric(
            Group group,
            String label,
            String description,
            Function<EntityEncyclopedia.Entry, MetricValue> value) {
        this(group, label, description, value, false);
    }

    EntityMetric(
            Group group,
            String label,
            String description,
            Function<EntityEncyclopedia.Entry, MetricValue> value,
            List<String> options) {
        this.group = group;
        this.label = label;
        this.description = description;
        this.value = value;
        this.binary = false;
        this.options = options;
    }

    EntityMetric(
            Group group,
            String label,
            String description,
            Function<EntityEncyclopedia.Entry, MetricValue> value,
            boolean binary) {
        this.group = group;
        this.label = label;
        this.description = description;
        this.value = value;
        this.binary = binary;
        this.options = List.of();
    }

    public Group section() {
        return group;
    }

    @Override
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    @Override
    public String group() {
        return group.label;
    }

    @Override
    public String pickerGroup() {
        return switch (this) {
            case MAX_HEALTH,
                    ARMOR,
                    ATTACK_DAMAGE,
                    MOVEMENT_SPEED,
                    FOLLOW_RANGE,
                    KNOCKBACK_RESISTANCE ->
                    UiText.mark("Attributes");
            case WIDTH, LENGTH, HEIGHT, EYE_HEIGHT, VOLUME, BABY_WIDTH, BABY_HEIGHT, SCALABLE ->
                    UiText.mark("Size");
            case SPAWN_WIDTH, SPAWN_HEIGHT, RIDER_HEIGHT, RIDING_OFFSET, NAME_TAG_HEIGHT ->
                    UiText.mark("Seats & space");
            case UNDEAD,
                    ARTHROPOD,
                    AQUATIC,
                    FIRE_IMMUNE,
                    BREATHES_UNDERWATER,
                    FREEZE_IMMUNE,
                    FALL_IMMUNE,
                    HURT_BY_WATER,
                    LEASHABLE,
                    BUCKETABLE,
                    SHEARABLE,
                    SADDLEABLE ->
                    UiText.mark("Traits");
            case KIND, CATEGORY, MOB_CAP, DESPAWN_DISTANCE, FRIENDLY, PEACEFUL, SPAWNS_FAR ->
                    UiText.mark("Spawning");
            case TRACKING_RANGE, UPDATE_INTERVAL, SUMMONABLE, SAVED -> UiText.mark("Technical");
        };
    }

    @Override
    public String label() {
        return UiText.text(label);
    }

    /** The English label, which menus translate when shown. */
    public String fallbackLabel() {
        return label;
    }

    @Override
    public String description() {
        return description.isEmpty() ? "" : UiText.text(description);
    }

    @Override
    public Kind kind() {
        return !options.isEmpty() ? Kind.CHOICE : binary ? Kind.FLAG : Kind.NUMBER;
    }

    @Override
    public List<String> options() {
        return options;
    }

    private static MetricValue choice(int index, String label) {
        return new MetricValue(index, index, UiText.text(label));
    }

    /** The spawning category whose mob cap and despawn distance a type uses. */
    public static String categoryName(MobCategory category) {
        return switch (category) {
            case MONSTER -> UiText.mark("Monster");
            case CREATURE -> UiText.mark("Creature");
            case AMBIENT -> UiText.mark("Ambient");
            case AXOLOTLS -> UiText.mark("Axolotls");
            case UNDERGROUND_WATER_CREATURE -> UiText.mark("Underground water creature");
            case WATER_CREATURE -> UiText.mark("Water creature");
            case WATER_AMBIENT -> UiText.mark("Water ambient");
            case MISC -> UiText.mark("Misc");
        };
    }

    @Override
    public Unit unit() {
        if (length()) return Unit.BLOCKS;
        return this == UPDATE_INTERVAL ? Unit.TICKS : Unit.NONE;
    }

    public boolean binary() {
        return binary;
    }

    /** Why a spawned entity can show a different value than its type, or an empty string. */
    public String note(EntityEncyclopedia.Entry entry) {
        Holder<Attribute> attribute =
                switch (this) {
                    case MAX_HEALTH -> Attributes.MAX_HEALTH;
                    case ARMOR -> Attributes.ARMOR;
                    case ATTACK_DAMAGE -> Attributes.ATTACK_DAMAGE;
                    case MOVEMENT_SPEED -> Attributes.MOVEMENT_SPEED;
                    case FOLLOW_RANGE -> Attributes.FOLLOW_RANGE;
                    case KNOCKBACK_RESISTANCE -> Attributes.KNOCKBACK_RESISTANCE;
                    default -> null;
                };
        if (attribute != null) return EntityNotes.attribute(entry.type(), attribute);
        if (needsWorld() && Minecraft.getInstance().level == null)
            return UiText.text("Join a world to see this.");
        return switch (this) {
            case WIDTH, LENGTH, HEIGHT, EYE_HEIGHT, VOLUME, RIDER_HEIGHT, NAME_TAG_HEIGHT ->
                    EntityNotes.size(entry.type());
            default -> "";
        };
    }

    /** Read from tags or a sample mob, which only a joined world has. */
    public boolean needsWorld() {
        return switch (this) {
            case BABY_WIDTH,
                    BABY_HEIGHT,
                    UNDEAD,
                    ARTHROPOD,
                    AQUATIC,
                    BREATHES_UNDERWATER,
                    FREEZE_IMMUNE,
                    FALL_IMMUNE,
                    HURT_BY_WATER,
                    LEASHABLE,
                    BUCKETABLE,
                    SHEARABLE,
                    SADDLEABLE ->
                    true;
            default -> false;
        };
    }

    /** A tag of living types; tags exist only in a joined world. */
    private static MetricValue tagged(EntityEncyclopedia.Entry entry, TagKey<EntityType<?>> tag) {
        return !entry.living() || Minecraft.getInstance().level == null
                ? MetricValue.unavailable()
                : MetricValue.flag(
                        BuiltInRegistries.ENTITY_TYPE.wrapAsHolder(entry.type()).is(tag));
    }

    /** A living type's sample facts, or null outside a world and for other entities. */
    private static EntitySamples.Facts living(EntityEncyclopedia.Entry entry) {
        var facts = EntitySamples.of(entry.type());
        return facts == null || !facts.living() ? null : facts;
    }

    /** A sample fact of a living type, or no value outside a world and for other entities. */
    private static MetricValue livingFact(
            EntityEncyclopedia.Entry entry,
            java.util.function.Predicate<EntitySamples.Facts> fact) {
        var facts = living(entry);
        return facts == null ? MetricValue.unavailable() : MetricValue.flag(fact.test(facts));
    }

    /** A baby's hitbox side, or no value for types without babies. */
    private static MetricValue baby(EntityEncyclopedia.Entry entry, boolean height) {
        var facts = living(entry);
        if (facts == null || facts.baby() == null) return MetricValue.unavailable();
        return size(height ? facts.baby().height() : facts.baby().width());
    }

    /** Lengths, in blocks; their tooltips add pixels. Volume is cubic, so it has none. */
    public boolean length() {
        return group == Group.SIZE && !binary && this != VOLUME;
    }

    @Override
    public MetricValue value(EntityEncyclopedia.Entry entry) {
        try {
            return value.apply(entry);
        } catch (RuntimeException exception) {
            // Modded types may compute dimensions or attachments lazily.
            return MetricValue.unavailable();
        }
    }

    /** Modded types can report sizes that are not numbers at all. */
    private static MetricValue size(double value) {
        return Double.isFinite(value)
                ? MetricValue.number(round(value))
                : MetricValue.unavailable();
    }

    /**
     * Vehicles that place riders in code rather than through their type's attachment: boats sit
     * riders a third of the way up and rafts near the top, camels lower the seat into their back,
     * and slimes sink a rider slightly per size. Types don't name their entity class, so these are
     * matched by type.
     */
    private static MetricValue seatHeight(EntityEncyclopedia.Entry entry) {
        double height = entry.height();
        EntityType<?> type = entry.type();
        if (entry.id().endsWith("_raft")) return size(height * 0.8888889F);
        if (entry.id().endsWith("_boat")) return size(height / 3.0F);
        if (type == EntityTypes.CAMEL || type == EntityTypes.CAMEL_HUSK)
            return size(height - 0.375);
        if (type == EntityTypes.SLIME
                || type == EntityTypes.MAGMA_CUBE
                || type == EntityTypes.SULFUR_CUBE) return size(height - 0.015625);
        return attachmentHeight(entry, EntityAttachment.PASSENGER);
    }

    private static MetricValue attachmentHeight(
            EntityEncyclopedia.Entry entry, EntityAttachment attachment) {
        Vec3 point = entry.attachment(attachment);
        return point == null ? MetricValue.unavailable() : size(point.y);
    }

    /** Floats such as 0.6F print as 0.6, not 0.6000000238. */
    public static double round(double value) {
        return Math.round(value * 10_000) / 10_000.0;
    }
}
