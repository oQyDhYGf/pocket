package io.github.oqydhygf.pocket.sync;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.visualization.ExplosionKind;
import io.netty.buffer.Unpooled;
import java.util.BitSet;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Optional server data. Clients only use it when the server registered this mod's channels, and
 * servers only send it to clients that registered them; everyone else sees vanilla packets.
 */
public final class SyncPayloads {
    public static final int MAX_WATCHED = 1024;

    /** Most snapshots in a report, and so the most a client holds: one per entity of each list. */
    public static final int MAX_SNAPSHOTS = MAX_WATCHED * 2;

    private static final int MAX_EXPOSED = 256;

    /** The Looting levels a loot report covers, in order: none and the highest, III. */
    public static final int[] LOOTING = {0, 3};

    public static final int LOOTING_LEVELS = LOOTING.length;

    private static final int MAX_DROPS = 256;
    private static final int MAX_CONDITIONS = 16;
    private static final int MAX_CONDITION_TEXT = 256;

    /** Under the 1 MiB a clientbound custom payload may hold, leaving room for its header. */
    private static final int MAX_REPORT_BYTES = 1_000_000;

    /**
     * Part of every channel ID. Bump it whenever a payload layout changes: mismatched client and
     * server versions then share no channels and fall back to estimates instead of failing to
     * decode each other's packets.
     */
    public static final int PROTOCOL = 1;

    private SyncPayloads() {}

    private static Identifier channel(String name) {
        return Pocket.id("v" + PROTOCOL + "/" + name);
    }

    /**
     * What the server's settings let this player get, sent when they join and whenever it changes.
     * A client that never gets one may assume everything: servers from before these settings send
     * it all.
     */
    public record Access(boolean entities, boolean explosions, boolean loot)
            implements CustomPacketPayload {
        public static final Access ALL = new Access(true, true, true);
        public static final Type<Access> TYPE = new Type<>(channel("access"));
        static final StreamCodec<FriendlyByteBuf, Access> CODEC =
                StreamCodec.of(
                        (buffer, access) -> {
                            buffer.writeBoolean(access.entities());
                            buffer.writeBoolean(access.explosions());
                            buffer.writeBoolean(access.loot());
                        },
                        buffer ->
                                new Access(
                                        buffer.readBoolean(),
                                        buffer.readBoolean(),
                                        buffer.readBoolean()));

        @Override
        public Type<Access> type() {
            return TYPE;
        }
    }

    /**
     * The client's display needs: whether to sample exposure, and which entities to report, each
     * list in priority order (the server may report only the first ones). {@code fresh} when the
     * client forgot every report it had, so the server must send all of them again.
     */
    public record Watch(boolean exposure, int[] tracked, int[] inspected, boolean fresh)
            implements CustomPacketPayload {
        // Renamed with the switch to reports of changes only: a client and server from either
        // side of it share no entity channels and fall back to estimates.
        public static final Type<Watch> TYPE = new Type<>(channel("watch_entities"));
        static final StreamCodec<FriendlyByteBuf, Watch> CODEC =
                StreamCodec.of(
                        (buffer, watch) -> {
                            buffer.writeBoolean(watch.exposure());
                            buffer.writeVarIntArray(watch.tracked());
                            buffer.writeVarIntArray(watch.inspected());
                            buffer.writeBoolean(watch.fresh());
                        },
                        buffer ->
                                new Watch(
                                        buffer.readBoolean(),
                                        buffer.readVarIntArray(MAX_WATCHED),
                                        buffer.readVarIntArray(MAX_WATCHED),
                                        buffer.readBoolean()));

        @Override
        public Type<Watch> type() {
            return TYPE;
        }
    }

    /**
     * Watched entities after one server tick, stamped with that level's game time, sent every tick
     * while a client watches entities. Only snapshots that changed since the client last got them
     * are included, and {@code removed} lists the ones it should forget; when {@code full}, it
     * forgets every other one too. A detailed snapshot whose tick count only advanced with the game
     * time counts as unchanged: the client adds the game time since it was sent.
     */
    public record Entities(
            long gameTime, boolean full, List<EntitySnapshot> changed, List<UUID> removed)
            implements CustomPacketPayload {
        public static final Type<Entities> TYPE = new Type<>(channel("entity_changes"));
        static final StreamCodec<FriendlyByteBuf, Entities> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.VAR_LONG,
                        Entities::gameTime,
                        ByteBufCodecs.BOOL,
                        Entities::full,
                        EntitySnapshot.CODEC.apply(ByteBufCodecs.list(MAX_SNAPSHOTS)),
                        Entities::changed,
                        UUIDUtil.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_SNAPSHOTS)),
                        Entities::removed,
                        Entities::new);

        @Override
        public Type<Entities> type() {
            return TYPE;
        }
    }

    /** Moving blocks queried by the hitbox overlay, scoped to the client's current dimension. */
    public record WatchPistons(Identifier dimension, List<BlockPos> positions)
            implements CustomPacketPayload {
        public static final Type<WatchPistons> TYPE = new Type<>(channel("watch_pistons"));
        static final StreamCodec<FriendlyByteBuf, WatchPistons> CODEC =
                StreamCodec.composite(
                        Identifier.STREAM_CODEC,
                        WatchPistons::dimension,
                        BlockPos.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_WATCHED)),
                        WatchPistons::positions,
                        WatchPistons::new);

        @Override
        public Type<WatchPistons> type() {
            return TYPE;
        }
    }

    public record Piston(BlockPos position, CompoundTag data) {
        static final StreamCodec<FriendlyByteBuf, Piston> CODEC =
                StreamCodec.composite(
                        BlockPos.STREAM_CODEC,
                        Piston::position,
                        ByteBufCodecs.COMPOUND_TAG,
                        Piston::data,
                        Piston::new);
    }

    /**
     * Native piston data after block entity ticking, including current rather than saved progress.
     */
    public record Pistons(Identifier dimension, List<Piston> pistons)
            implements CustomPacketPayload {
        public static final Type<Pistons> TYPE = new Type<>(channel("pistons"));
        static final StreamCodec<FriendlyByteBuf, Pistons> CODEC =
                StreamCodec.composite(
                        Identifier.STREAM_CODEC,
                        Pistons::dimension,
                        Piston.CODEC.apply(ByteBufCodecs.list(MAX_WATCHED)),
                        Pistons::pistons,
                        Pistons::new);

        @Override
        public Type<Pistons> type() {
            return TYPE;
        }
    }

    /** Shulker-box collision bounds depend on animation progress, which vanilla does not sync. */
    public record WatchShulkers(Identifier dimension, List<BlockPos> positions)
            implements CustomPacketPayload {
        public static final Type<WatchShulkers> TYPE = new Type<>(channel("watch_shulkers"));
        static final StreamCodec<FriendlyByteBuf, WatchShulkers> CODEC =
                StreamCodec.composite(
                        Identifier.STREAM_CODEC,
                        WatchShulkers::dimension,
                        BlockPos.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_WATCHED)),
                        WatchShulkers::positions,
                        WatchShulkers::new);

        @Override
        public Type<WatchShulkers> type() {
            return TYPE;
        }
    }

    public record Shulker(BlockPos position, BlockState state, AABB box) {
        static final StreamCodec<FriendlyByteBuf, Shulker> CODEC =
                StreamCodec.composite(
                        BlockPos.STREAM_CODEC,
                        Shulker::position,
                        ByteBufCodecs.idMapper(Block.BLOCK_STATE_REGISTRY),
                        Shulker::state,
                        EntitySnapshot.BOX_CODEC,
                        Shulker::box,
                        Shulker::new);
    }

    public record Shulkers(Identifier dimension, List<Shulker> shulkers)
            implements CustomPacketPayload {
        public static final Type<Shulkers> TYPE = new Type<>(channel("shulkers"));
        static final StreamCodec<FriendlyByteBuf, Shulkers> CODEC =
                StreamCodec.composite(
                        Identifier.STREAM_CODEC,
                        Shulkers::dimension,
                        Shulker.CODEC.apply(ByteBufCodecs.list(MAX_WATCHED)),
                        Shulkers::shulkers,
                        Shulkers::new);

        @Override
        public Type<Shulkers> type() {
            return TYPE;
        }
    }

    /** One entity's exposure grid, sampled by the server before the explosion broke blocks. */
    public record Exposed(
            int id, EntityType<?> type, Vec3 position, AABB box, int samples, BitSet exposed) {
        static final StreamCodec<RegistryFriendlyByteBuf, Exposed> CODEC =
                StreamCodec.of(
                        (buffer, exposed) -> {
                            buffer.writeVarInt(exposed.id());
                            ByteBufCodecs.registry(Registries.ENTITY_TYPE)
                                    .encode(buffer, exposed.type());
                            Vec3.STREAM_CODEC.encode(buffer, exposed.position());
                            EntitySnapshot.BOX_CODEC.encode(buffer, exposed.box());
                            buffer.writeVarInt(exposed.samples());
                            buffer.writeBitSet(exposed.exposed());
                        },
                        buffer ->
                                new Exposed(
                                        buffer.readVarInt(),
                                        ByteBufCodecs.registry(Registries.ENTITY_TYPE)
                                                .decode(buffer),
                                        Vec3.STREAM_CODEC.decode(buffer),
                                        EntitySnapshot.BOX_CODEC.decode(buffer),
                                        buffer.readVarInt(),
                                        buffer.readBitSet()));
    }

    /**
     * Sent immediately before the matching vanilla explosion packet. The kind and source box come
     * from the entity that caused the explosion, so the client never has to search for it.
     */
    public record Explosion(
            Vec3 center,
            float radius,
            ExplosionKind kind,
            @Nullable AABB source,
            List<Exposed> exposure)
            implements CustomPacketPayload {
        public static final Type<Explosion> TYPE = new Type<>(channel("explosion"));
        static final StreamCodec<RegistryFriendlyByteBuf, Explosion> CODEC =
                StreamCodec.of(
                        (buffer, explosion) -> {
                            Vec3.STREAM_CODEC.encode(buffer, explosion.center());
                            buffer.writeFloat(explosion.radius());
                            buffer.writeEnum(explosion.kind());
                            buffer.writeNullable(explosion.source(), EntitySnapshot.BOX_CODEC);
                            Exposed.CODEC
                                    .apply(ByteBufCodecs.list(MAX_EXPOSED))
                                    .encode(buffer, explosion.exposure());
                        },
                        buffer ->
                                new Explosion(
                                        Vec3.STREAM_CODEC.decode(buffer),
                                        buffer.readFloat(),
                                        buffer.readEnum(ExplosionKind.class),
                                        buffer.readNullable(EntitySnapshot.BOX_CODEC),
                                        Exposed.CODEC
                                                .apply(ByteBufCodecs.list(MAX_EXPOSED))
                                                .decode(buffer)));

        @Override
        public Type<Explosion> type() {
            return TYPE;
        }
    }

    /** Asks the server for the drops of one entity type, read from its loot table. */
    public record LootRequest(EntityType<?> entityType) implements CustomPacketPayload {
        public static final Type<LootRequest> TYPE = new Type<>(channel("loot_request"));
        static final StreamCodec<RegistryFriendlyByteBuf, LootRequest> CODEC =
                ByteBufCodecs.registry(Registries.ENTITY_TYPE)
                        .map(LootRequest::new, LootRequest::entityType);

        @Override
        public Type<LootRequest> type() {
            return TYPE;
        }
    }

    /** One item at one looting level: the chance of at least one, the mean and the count range. */
    public record LootOdds(float chance, float average, int min, int max) {
        static final StreamCodec<FriendlyByteBuf, LootOdds> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.FLOAT,
                        LootOdds::chance,
                        ByteBufCodecs.FLOAT,
                        LootOdds::average,
                        ByteBufCodecs.VAR_INT,
                        LootOdds::min,
                        ByteBufCodecs.VAR_INT,
                        LootOdds::max,
                        LootOdds::new);
    }

    /**
     * One part of what must be true for a drop, such as a player kill or a frog as the killer.
     * {@code value} is an entity type ID (or {@code #tag}), a size, a dye color or a condition
     * type, depending on the kind; {@code detail} is a variant such as a frog's.
     */
    public record LootCondition(Kind kind, String value, String detail) {
        public LootCondition {
            value = truncated(value);
            detail = truncated(detail);
        }

        private static String truncated(String text) {
            return text.length() <= MAX_CONDITION_TEXT
                    ? text
                    : text.substring(0, MAX_CONDITION_TEXT);
        }

        public enum Kind {
            PLAYER_KILL,
            KILLED_BY,
            LIGHTNING,
            ON_FIRE,
            FIRE_WEAPON,
            RIDING,
            BABY,
            SIZE,
            CAPTAIN,
            COLOR,
            NOT_SHEARED,
            OTHER
        }

        static final StreamCodec<FriendlyByteBuf, LootCondition> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.VAR_INT.map(
                                i ->
                                        i >= 0 && i < Kind.values().length
                                                ? Kind.values()[i]
                                                : Kind.OTHER,
                                Kind::ordinal),
                        LootCondition::kind,
                        ByteBufCodecs.stringUtf8(MAX_CONDITION_TEXT),
                        LootCondition::value,
                        ByteBufCodecs.stringUtf8(MAX_CONDITION_TEXT),
                        LootCondition::detail,
                        LootCondition::new);

        public static LootCondition of(Kind kind) {
            return new LootCondition(kind, "", "");
        }
    }

    /**
     * An item the loot table can drop, with its odds at each of {@link #LOOTING}. When it needs
     * conditions, {@code requirements} lists the ways it can happen (any one is enough), each a set
     * of conditions that must all hold; the odds assume one of them does.
     */
    public record LootDrop(
            ItemStack item, List<LootOdds> odds, List<List<LootCondition>> requirements) {
        /** Keeps to what the codec can send: an unusual modded table may need more. */
        public LootDrop {
            requirements =
                    requirements.stream()
                            .limit(MAX_CONDITIONS)
                            .map(way -> way.stream().limit(MAX_CONDITIONS).toList())
                            .toList();
        }

        static final StreamCodec<RegistryFriendlyByteBuf, LootDrop> CODEC =
                StreamCodec.composite(
                        ItemStack.STREAM_CODEC,
                        LootDrop::item,
                        LootOdds.CODEC.apply(ByteBufCodecs.list(LOOTING_LEVELS)),
                        LootDrop::odds,
                        LootCondition.CODEC
                                .apply(ByteBufCodecs.list(MAX_CONDITIONS))
                                .apply(ByteBufCodecs.list(MAX_CONDITIONS)),
                        LootDrop::requirements,
                        LootDrop::new);
    }

    /**
     * An entity type's drops when a player kills it. Estimated reports come from simulated kills,
     * for tables the exact calculation cannot read; they list no conditions.
     */
    public record LootReport(
            EntityType<?> entityType, boolean hasTable, boolean estimated, List<LootDrop> drops)
            implements CustomPacketPayload {
        /** Keeps to what the codec can send: an empty stack cannot be, nor over 256 drops. */
        public LootReport {
            drops = drops.stream().filter(drop -> !drop.item().isEmpty()).limit(MAX_DROPS).toList();
        }

        public static final Type<LootReport> TYPE = new Type<>(channel("loot_report"));
        static final StreamCodec<RegistryFriendlyByteBuf, LootReport> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.registry(Registries.ENTITY_TYPE),
                        LootReport::entityType,
                        ByteBufCodecs.BOOL,
                        LootReport::hasTable,
                        ByteBufCodecs.BOOL,
                        LootReport::estimated,
                        LootDrop.CODEC.apply(ByteBufCodecs.list(MAX_DROPS)),
                        LootReport::drops,
                        LootReport::new);

        public static LootReport none(EntityType<?> type) {
            return new LootReport(type, false, false, List.of());
        }

        /**
         * Whether this encodes within a custom payload's limit. An item a mod gives odd components
         * could still fail to, and a report that cannot be sent would disconnect the player.
         */
        public boolean sendable(RegistryAccess registries) {
            var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
            try {
                CODEC.encode(buffer, this);
                return buffer.readableBytes() <= MAX_REPORT_BYTES;
            } catch (RuntimeException exception) {
                return false;
            } finally {
                buffer.release();
            }
        }

        @Override
        public Type<LootReport> type() {
            return TYPE;
        }
    }

    /** Drop reports from before a data-pack reload are out of date. */
    public record LootReset() implements CustomPacketPayload {
        public static final LootReset INSTANCE = new LootReset();
        public static final Type<LootReset> TYPE = new Type<>(channel("loot_reset"));
        static final StreamCodec<FriendlyByteBuf, LootReset> CODEC = StreamCodec.unit(INSTANCE);

        @Override
        public Type<LootReset> type() {
            return TYPE;
        }
    }

    static void register() {
        PayloadTypeRegistry.serverboundPlay().register(Watch.TYPE, Watch.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Entities.TYPE, Entities.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Explosion.TYPE, Explosion.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(WatchPistons.TYPE, WatchPistons.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Pistons.TYPE, Pistons.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(WatchShulkers.TYPE, WatchShulkers.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Shulkers.TYPE, Shulkers.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(LootRequest.TYPE, LootRequest.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(LootReport.TYPE, LootReport.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(LootReset.TYPE, LootReset.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Access.TYPE, Access.CODEC);
    }
}
