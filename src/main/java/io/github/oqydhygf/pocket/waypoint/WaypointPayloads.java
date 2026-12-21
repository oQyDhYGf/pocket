package io.github.oqydhygf.pocket.waypoint;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.map.MapServerConfig;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Dedicated optional custom payload channels for server-authoritative shared waypoints, under
 * {@code pocket:v1/waypoints_...}. Separate from {@link io.github.oqydhygf.pocket.map.MapPayloads}
 * so existing v1 channels remain wire-compatible.
 */
public final class WaypointPayloads {
    /** Max name length accepted on the wire before server-side sanitization trims to 48 chars. */
    public static final int MAX_NAME_WIRE_LENGTH = 128;

    public static final int MAX_ERROR_MESSAGE_LENGTH = 160;
    public static final int MAX_SNAPSHOT_WAYPOINTS = MapServerConfig.MAX_SHARED_WAYPOINTS;

    public static final byte ERROR_DISABLED = 1;
    public static final byte ERROR_OPS_ONLY = 2;
    public static final byte ERROR_PERMISSION = 3;
    public static final byte ERROR_INVALID = 4;
    public static final byte ERROR_LIMIT = 5;
    public static final byte ERROR_RATE_LIMITED = 6;
    public static final byte ERROR_NOT_FOUND = 7;
    public static final byte ERROR_DUPLICATE = 8;

    private WaypointPayloads() {}

    private static Identifier channel(String name) {
        return Pocket.id("v" + SyncPayloads.PROTOCOL + "/waypoints_" + name);
    }

    private static String clampLength(String text, int maxLength) {
        if (text == null) return "";
        if (text.length() <= maxLength) return text;
        int cut = Character.isHighSurrogate(text.charAt(maxLength - 1)) ? maxLength - 1 : maxLength;
        return text.substring(0, cut);
    }

    private static void writeShared(FriendlyByteBuf buf, SharedWaypoint wp) {
        UUIDUtil.STREAM_CODEC.encode(buf, wp.id());
        buf.writeUtf(
                clampLength(wp.name(), SharedWaypoint.MAX_NAME_LENGTH),
                SharedWaypoint.MAX_NAME_LENGTH);
        buf.writeUtf(
                clampLength(wp.dimension(), SharedWaypoint.MAX_SYNC_DIMENSION_LENGTH),
                SharedWaypoint.MAX_SYNC_DIMENSION_LENGTH);
        buf.writeVarInt(wp.x());
        buf.writeVarInt(wp.y());
        buf.writeVarInt(wp.z());
        buf.writeInt(wp.color());
        buf.writeVarLong(wp.createdAt());
        UUIDUtil.STREAM_CODEC.encode(buf, wp.ownerId());
        buf.writeUtf(
                clampLength(wp.ownerName(), SharedWaypoint.MAX_OWNER_NAME_LENGTH),
                SharedWaypoint.MAX_OWNER_NAME_LENGTH);
        buf.writeVarLong(wp.revision());
    }

    private static SharedWaypoint readShared(FriendlyByteBuf buf) {
        UUID id = UUIDUtil.STREAM_CODEC.decode(buf);
        String name = buf.readUtf(SharedWaypoint.MAX_NAME_LENGTH);
        String rawDim = buf.readUtf(SharedWaypoint.MAX_SYNC_DIMENSION_LENGTH);
        String dimension = SharedWaypoint.syncDimensionId(rawDim);
        if (dimension == null) {
            throw new DecoderException("Invalid shared waypoint dimension: " + rawDim);
        }
        int x = buf.readVarInt();
        int y = buf.readVarInt();
        int z = buf.readVarInt();
        if (!SharedWaypoint.inWorld(x, y, z)) {
            throw new DecoderException("Shared waypoint position out of bounds");
        }
        int color = buf.readInt();
        long createdAt = buf.readVarLong();
        UUID ownerId = UUIDUtil.STREAM_CODEC.decode(buf);
        String ownerName = buf.readUtf(SharedWaypoint.MAX_OWNER_NAME_LENGTH);
        long revision = buf.readVarLong();
        if (revision < 0L) {
            throw new DecoderException("Shared waypoint revision must not be negative");
        }
        return new SharedWaypoint(
                id, name, dimension, x, y, z, color, createdAt, ownerId, ownerName, revision);
    }

    /** Client request to create (or publish) a shared waypoint. */
    public record Create(UUID id, String name, Identifier dimension, int x, int y, int z, int color)
            implements CustomPacketPayload {
        public Create {
            name = clampLength(name, MAX_NAME_WIRE_LENGTH);
        }

        public static final Type<Create> TYPE = new Type<>(channel("create"));
        public static final StreamCodec<FriendlyByteBuf, Create> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            UUIDUtil.STREAM_CODEC.encode(buf, p.id);
                            buf.writeUtf(p.name, MAX_NAME_WIRE_LENGTH);
                            buf.writeUtf(
                                    p.dimension.toString(),
                                    SharedWaypoint.MAX_SYNC_DIMENSION_LENGTH);
                            buf.writeVarInt(p.x);
                            buf.writeVarInt(p.y);
                            buf.writeVarInt(p.z);
                            buf.writeInt(p.color);
                        },
                        buf ->
                                new Create(
                                        UUIDUtil.STREAM_CODEC.decode(buf),
                                        buf.readUtf(MAX_NAME_WIRE_LENGTH),
                                        Identifier.parse(
                                                buf.readUtf(
                                                        SharedWaypoint.MAX_SYNC_DIMENSION_LENGTH)),
                                        buf.readVarInt(),
                                        buf.readVarInt(),
                                        buf.readVarInt(),
                                        buf.readInt()));

        @Override
        public Type<Create> type() {
            return TYPE;
        }
    }

    /** Client request to update an existing shared waypoint (owner or operator only). */
    public record Update(UUID id, String name, Identifier dimension, int x, int y, int z, int color)
            implements CustomPacketPayload {
        public Update {
            name = clampLength(name, MAX_NAME_WIRE_LENGTH);
        }

        public static final Type<Update> TYPE = new Type<>(channel("update"));
        public static final StreamCodec<FriendlyByteBuf, Update> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            UUIDUtil.STREAM_CODEC.encode(buf, p.id);
                            buf.writeUtf(p.name, MAX_NAME_WIRE_LENGTH);
                            buf.writeUtf(
                                    p.dimension.toString(),
                                    SharedWaypoint.MAX_SYNC_DIMENSION_LENGTH);
                            buf.writeVarInt(p.x);
                            buf.writeVarInt(p.y);
                            buf.writeVarInt(p.z);
                            buf.writeInt(p.color);
                        },
                        buf ->
                                new Update(
                                        UUIDUtil.STREAM_CODEC.decode(buf),
                                        buf.readUtf(MAX_NAME_WIRE_LENGTH),
                                        Identifier.parse(
                                                buf.readUtf(
                                                        SharedWaypoint.MAX_SYNC_DIMENSION_LENGTH)),
                                        buf.readVarInt(),
                                        buf.readVarInt(),
                                        buf.readVarInt(),
                                        buf.readInt()));

        @Override
        public Type<Update> type() {
            return TYPE;
        }
    }

    /** Client request to delete a shared waypoint (owner or operator only). */
    public record Delete(UUID id) implements CustomPacketPayload {
        public static final Type<Delete> TYPE = new Type<>(channel("delete"));
        public static final StreamCodec<FriendlyByteBuf, Delete> CODEC =
                StreamCodec.of(
                        (buf, p) -> UUIDUtil.STREAM_CODEC.encode(buf, p.id),
                        buf -> new Delete(UUIDUtil.STREAM_CODEC.decode(buf)));

        @Override
        public Type<Delete> type() {
            return TYPE;
        }
    }

    /** Server notice of whether this player may use shared waypoints and their limits. */
    public record Access(boolean allowed, int maxCount, boolean canEditOthers)
            implements CustomPacketPayload {
        public static final Access NONE = new Access(false, 0, false);
        public static final Type<Access> TYPE = new Type<>(channel("access"));
        public static final StreamCodec<FriendlyByteBuf, Access> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            buf.writeBoolean(p.allowed);
                            buf.writeVarInt(Math.clamp(p.maxCount, 0, MAX_SNAPSHOT_WAYPOINTS));
                            buf.writeBoolean(p.canEditOthers);
                        },
                        buf ->
                                new Access(
                                        buf.readBoolean(),
                                        Math.clamp(buf.readVarInt(), 0, MAX_SNAPSHOT_WAYPOINTS),
                                        buf.readBoolean()));

        @Override
        public Type<Access> type() {
            return TYPE;
        }
    }

    /** Full shared waypoint list sent on join or when access is granted. */
    public record Snapshot(long revision, List<SharedWaypoint> waypoints)
            implements CustomPacketPayload {
        public Snapshot {
            if (revision < 0L) throw new IllegalArgumentException("revision must not be negative");
            waypoints =
                    waypoints.size() > MAX_SNAPSHOT_WAYPOINTS
                            ? List.copyOf(waypoints.subList(0, MAX_SNAPSHOT_WAYPOINTS))
                            : List.copyOf(waypoints);
        }

        public static final Type<Snapshot> TYPE = new Type<>(channel("snapshot"));
        public static final StreamCodec<FriendlyByteBuf, Snapshot> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            buf.writeVarLong(p.revision);
                            int count = Math.min(p.waypoints.size(), MAX_SNAPSHOT_WAYPOINTS);
                            buf.writeVarInt(count);
                            for (int i = 0; i < count; i++) writeShared(buf, p.waypoints.get(i));
                        },
                        buf -> {
                            long revision = buf.readVarLong();
                            if (revision < 0L) {
                                throw new DecoderException(
                                        "Snapshot revision must not be negative");
                            }
                            int rawCount = buf.readVarInt();
                            if (rawCount < 0 || rawCount > MAX_SNAPSHOT_WAYPOINTS) {
                                throw new DecoderException(
                                        "Invalid shared waypoint snapshot count: " + rawCount);
                            }
                            List<SharedWaypoint> list = new ArrayList<>(rawCount);
                            for (int i = 0; i < rawCount; i++) list.add(readShared(buf));
                            return new Snapshot(revision, list);
                        });

        @Override
        public Type<Snapshot> type() {
            return TYPE;
        }
    }

    /** Incremental broadcast for a created or updated shared waypoint. */
    public record Upsert(SharedWaypoint waypoint) implements CustomPacketPayload {
        public static final Type<Upsert> TYPE = new Type<>(channel("upsert"));
        public static final StreamCodec<FriendlyByteBuf, Upsert> CODEC =
                StreamCodec.of(
                        (buf, p) -> writeShared(buf, p.waypoint),
                        buf -> new Upsert(readShared(buf)));

        @Override
        public Type<Upsert> type() {
            return TYPE;
        }
    }

    /** Incremental broadcast for a deleted shared waypoint. */
    public record Remove(long revision, UUID id) implements CustomPacketPayload {
        public Remove {
            if (revision < 0L) throw new IllegalArgumentException("revision must not be negative");
        }

        public static final Type<Remove> TYPE = new Type<>(channel("remove"));
        public static final StreamCodec<FriendlyByteBuf, Remove> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            buf.writeVarLong(p.revision);
                            UUIDUtil.STREAM_CODEC.encode(buf, p.id);
                        },
                        buf -> {
                            long revision = buf.readVarLong();
                            if (revision < 0L) {
                                throw new DecoderException("Remove revision must not be negative");
                            }
                            return new Remove(revision, UUIDUtil.STREAM_CODEC.decode(buf));
                        });

        @Override
        public Type<Remove> type() {
            return TYPE;
        }
    }

    /** Rejection notice sent only to the requesting player when a mutation is refused. */
    public record Error(UUID waypointId, byte reason, String message)
            implements CustomPacketPayload {
        public Error {
            message = clampLength(message, MAX_ERROR_MESSAGE_LENGTH);
        }

        public static final Type<Error> TYPE = new Type<>(channel("error"));
        public static final StreamCodec<FriendlyByteBuf, Error> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            UUIDUtil.STREAM_CODEC.encode(buf, p.waypointId);
                            buf.writeByte(p.reason);
                            buf.writeUtf(p.message, MAX_ERROR_MESSAGE_LENGTH);
                        },
                        buf ->
                                new Error(
                                        UUIDUtil.STREAM_CODEC.decode(buf),
                                        buf.readByte(),
                                        buf.readUtf(MAX_ERROR_MESSAGE_LENGTH)));

        @Override
        public Type<Error> type() {
            return TYPE;
        }
    }

    public static void register() {
        PayloadTypeRegistry.serverboundPlay().register(Create.TYPE, Create.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(Update.TYPE, Update.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(Delete.TYPE, Delete.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Access.TYPE, Access.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Snapshot.TYPE, Snapshot.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Upsert.TYPE, Upsert.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Remove.TYPE, Remove.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Error.TYPE, Error.CODEC);
    }
}
