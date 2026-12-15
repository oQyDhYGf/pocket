package io.github.oqydhygf.pocket.sync;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.data.EntityOwnerData;
import io.netty.buffer.ByteBuf;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Server-side entity state at the end of a server tick; details only for inspected entities. */
public record EntitySnapshot(UUID uuid, AABB box, @Nullable Details details) {
    private static final int MAX_OWNER_NAME_LENGTH = 256;

    /**
     * Health, maximum health and follow range are NaN when the entity does not have them. The owner
     * is null when the server does not share owners with this player; NONE means no owner.
     */
    public record Details(
            Vec3 position,
            Vec3 motion,
            float yRot,
            float xRot,
            boolean onGround,
            int tickCount,
            float health,
            float maxHealth,
            double followRange,
            @Nullable EntityOwnerData owner) {
        public boolean living() {
            return !Float.isNaN(health);
        }

        /** These details {@code ticks} game ticks later, if nothing but the tick count changed. */
        public Details advancedBy(long ticks) {
            if (ticks == 0) return this;
            return new Details(
                    position,
                    motion,
                    yRot,
                    xRot,
                    onGround,
                    (int) (tickCount + ticks),
                    health,
                    maxHealth,
                    followRange,
                    owner);
        }

        static Details read(Entity entity, boolean owners) {
            float health = Float.NaN, maxHealth = Float.NaN;
            double followRange = Double.NaN;
            if (entity instanceof LivingEntity living) {
                health = living.getHealth();
                maxHealth = living.getMaxHealth();
                if (living.getAttributes().hasAttribute(Attributes.FOLLOW_RANGE))
                    followRange = living.getAttributeValue(Attributes.FOLLOW_RANGE);
            }
            EntityOwnerData owner = null;
            if (owners) {
                try {
                    owner = EntityOwnerData.read(entity);
                } catch (RuntimeException exception) {
                    Pocket.LOGGER.debug("Owner reader failed for {}", entity, exception);
                    owner = EntityOwnerData.NONE;
                }
            }
            return new Details(
                    entity.position(),
                    entity.getDeltaMovement(),
                    entity.getYRot(),
                    entity.getXRot(),
                    entity.onGround(),
                    entity.tickCount,
                    health,
                    maxHealth,
                    followRange,
                    owner);
        }
    }

    /** This snapshot {@code ticks} game ticks later, if nothing but the tick count changed. */
    public EntitySnapshot advancedBy(long ticks) {
        return details == null || ticks == 0
                ? this
                : new EntitySnapshot(uuid, box, details.advancedBy(ticks));
    }

    static EntitySnapshot of(Entity entity, boolean detailed, boolean owners) {
        return new EntitySnapshot(
                entity.getUUID(),
                entity.getBoundingBox(),
                detailed ? Details.read(entity, owners) : null);
    }

    static final StreamCodec<ByteBuf, AABB> BOX_CODEC =
            StreamCodec.of(
                    (buffer, box) -> {
                        buffer.writeDouble(box.minX);
                        buffer.writeDouble(box.minY);
                        buffer.writeDouble(box.minZ);
                        buffer.writeDouble(box.maxX);
                        buffer.writeDouble(box.maxY);
                        buffer.writeDouble(box.maxZ);
                    },
                    buffer ->
                            new AABB(
                                    buffer.readDouble(),
                                    buffer.readDouble(),
                                    buffer.readDouble(),
                                    buffer.readDouble(),
                                    buffer.readDouble(),
                                    buffer.readDouble()));

    private static final StreamCodec<FriendlyByteBuf, EntityOwnerData> OWNER_CODEC =
            StreamCodec.of(
                    (buffer, owner) -> {
                        buffer.writeNullable(owner.id(), (out, id) -> out.writeUUID(id));
                        buffer.writeNullable(
                                owner.name(),
                                (out, name) ->
                                        out.writeUtf(packetOwnerName(name), MAX_OWNER_NAME_LENGTH));
                    },
                    buffer ->
                            new EntityOwnerData(
                                    buffer.readNullable(in -> in.readUUID()),
                                    buffer.readNullable(in -> in.readUtf(MAX_OWNER_NAME_LENGTH))));

    private static final StreamCodec<FriendlyByteBuf, Details> DETAILS_CODEC =
            StreamCodec.of(
                    (buffer, details) -> {
                        Vec3.STREAM_CODEC.encode(buffer, details.position());
                        Vec3.STREAM_CODEC.encode(buffer, details.motion());
                        buffer.writeFloat(details.yRot());
                        buffer.writeFloat(details.xRot());
                        buffer.writeBoolean(details.onGround());
                        buffer.writeVarInt(details.tickCount());
                        buffer.writeFloat(details.health());
                        buffer.writeFloat(details.maxHealth());
                        buffer.writeDouble(details.followRange());
                        buffer.writeNullable(details.owner(), OWNER_CODEC);
                    },
                    buffer ->
                            new Details(
                                    Vec3.STREAM_CODEC.decode(buffer),
                                    Vec3.STREAM_CODEC.decode(buffer),
                                    buffer.readFloat(),
                                    buffer.readFloat(),
                                    buffer.readBoolean(),
                                    buffer.readVarInt(),
                                    buffer.readFloat(),
                                    buffer.readFloat(),
                                    buffer.readDouble(),
                                    buffer.readNullable(OWNER_CODEC)));

    private static String packetOwnerName(String name) {
        if (name.length() <= MAX_OWNER_NAME_LENGTH) return name;
        int end = MAX_OWNER_NAME_LENGTH;
        // The wire limit counts UTF-16 units; do not split a supplementary character.
        if (Character.isHighSurrogate(name.charAt(end - 1))
                && Character.isLowSurrogate(name.charAt(end))) end--;
        return name.substring(0, end);
    }

    static final StreamCodec<FriendlyByteBuf, EntitySnapshot> CODEC =
            StreamCodec.of(
                    (buffer, snapshot) -> {
                        buffer.writeUUID(snapshot.uuid());
                        BOX_CODEC.encode(buffer, snapshot.box());
                        buffer.writeNullable(snapshot.details(), DETAILS_CODEC);
                    },
                    buffer ->
                            new EntitySnapshot(
                                    buffer.readUUID(),
                                    BOX_CODEC.decode(buffer),
                                    buffer.readNullable(DETAILS_CODEC)));
}
