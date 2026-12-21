package io.github.oqydhygf.pocket.waypoint;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.map.MapServerConfig;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

final class WaypointPayloadsTest {
    @Test
    void allPayloadsRoundTripWithinDedicatedChannels() {
        UUID id = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        Identifier overworld = Identifier.parse("minecraft:overworld");
        SharedWaypoint wp =
                new SharedWaypoint(
                        id,
                        "Base",
                        "minecraft:overworld",
                        123,
                        64,
                        -456,
                        0xFF5AB0F0,
                        1700000000000L,
                        owner,
                        "Steve",
                        12L);

        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        WaypointPayloads.Create.CODEC.encode(
                buf, new WaypointPayloads.Create(id, "Base", overworld, 123, 64, -456, 0x5AB0F0));
        var create = WaypointPayloads.Create.CODEC.decode(buf);
        assertEquals(id, create.id());
        assertEquals("Base", create.name());
        assertEquals(overworld, create.dimension());
        assertEquals(-456, create.z());

        WaypointPayloads.Update.CODEC.encode(
                buf, new WaypointPayloads.Update(id, "Outpost", overworld, 1, 2, 3, 0xFFE5686B));
        var update = WaypointPayloads.Update.CODEC.decode(buf);
        assertEquals("Outpost", update.name());
        assertEquals(2, update.y());

        WaypointPayloads.Delete.CODEC.encode(buf, new WaypointPayloads.Delete(id));
        assertEquals(id, WaypointPayloads.Delete.CODEC.decode(buf).id());

        WaypointPayloads.Access.CODEC.encode(buf, new WaypointPayloads.Access(true, 128, true));
        assertEquals(
                new WaypointPayloads.Access(true, 128, true),
                WaypointPayloads.Access.CODEC.decode(buf));

        WaypointPayloads.Snapshot.CODEC.encode(
                buf, new WaypointPayloads.Snapshot(12L, List.of(wp)));
        var snapshot = WaypointPayloads.Snapshot.CODEC.decode(buf);
        assertEquals(12L, snapshot.revision());
        assertEquals(List.of(wp), snapshot.waypoints());

        WaypointPayloads.Upsert.CODEC.encode(buf, new WaypointPayloads.Upsert(wp));
        assertEquals(wp, WaypointPayloads.Upsert.CODEC.decode(buf).waypoint());

        WaypointPayloads.Remove.CODEC.encode(buf, new WaypointPayloads.Remove(13L, id));
        var remove = WaypointPayloads.Remove.CODEC.decode(buf);
        assertEquals(13L, remove.revision());
        assertEquals(id, remove.id());

        WaypointPayloads.Error.CODEC.encode(
                buf, new WaypointPayloads.Error(id, WaypointPayloads.ERROR_LIMIT, "Limit reached"));
        var error = WaypointPayloads.Error.CODEC.decode(buf);
        assertEquals(WaypointPayloads.ERROR_LIMIT, error.reason());
        assertEquals("Limit reached", error.message());

        assertTrue(WaypointPayloads.Create.TYPE.id().getPath().startsWith("v1/waypoints_"));
        assertTrue(WaypointPayloads.Snapshot.TYPE.id().getPath().startsWith("v1/waypoints_"));
    }

    @Test
    void enforcesCodecBoundsAndClampsAccessAndNames() {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        WaypointPayloads.Access.CODEC.encode(buf, new WaypointPayloads.Access(true, 99999, false));
        assertEquals(
                MapServerConfig.MAX_SHARED_WAYPOINTS,
                WaypointPayloads.Access.CODEC.decode(buf).maxCount());

        WaypointPayloads.Access.CODEC.encode(buf, new WaypointPayloads.Access(true, -5, false));
        assertEquals(0, WaypointPayloads.Access.CODEC.decode(buf).maxCount());

        var longCreate =
                new WaypointPayloads.Create(
                        UUID.randomUUID(),
                        "x".repeat(500),
                        Identifier.parse("minecraft:overworld"),
                        0,
                        64,
                        0,
                        0);
        assertEquals(WaypointPayloads.MAX_NAME_WIRE_LENGTH, longCreate.name().length());

        buf.clear();
        net.minecraft.core.UUIDUtil.STREAM_CODEC.encode(buf, UUID.randomUUID());
        buf.writeUtf("Base");
        buf.writeUtf("mod:" + "x".repeat(SharedWaypoint.MAX_SYNC_DIMENSION_LENGTH - 3));
        buf.writeVarInt(0).writeVarInt(64).writeVarInt(0).writeInt(0);
        assertThrows(DecoderException.class, () -> WaypointPayloads.Create.CODEC.decode(buf));
        buf.readerIndex(0);
        assertThrows(DecoderException.class, () -> WaypointPayloads.Update.CODEC.decode(buf));

        // Hostile snapshot count over the max is rejected.
        buf.clear();
        buf.writeVarLong(1L);
        buf.writeVarInt(WaypointPayloads.MAX_SNAPSHOT_WAYPOINTS + 1);
        assertThrows(DecoderException.class, () -> WaypointPayloads.Snapshot.CODEC.decode(buf));

        // Negative revision is rejected.
        buf.clear();
        buf.writeVarLong(-1L);
        buf.writeVarInt(0);
        assertThrows(DecoderException.class, () -> WaypointPayloads.Snapshot.CODEC.decode(buf));

        // Invalid dimension on clientbound upsert is rejected.
        buf.clear();
        net.minecraft.core.UUIDUtil.STREAM_CODEC.encode(buf, UUID.randomUUID());
        buf.writeUtf("Bad", SharedWaypoint.MAX_NAME_LENGTH);
        buf.writeUtf("minecraft:../escape", SharedWaypoint.MAX_SYNC_DIMENSION_LENGTH);
        buf.writeVarInt(0);
        buf.writeVarInt(64);
        buf.writeVarInt(0);
        buf.writeInt(0xFFFFFFFF);
        buf.writeVarLong(0L);
        net.minecraft.core.UUIDUtil.STREAM_CODEC.encode(buf, UUID.randomUUID());
        buf.writeUtf("Alex", SharedWaypoint.MAX_OWNER_NAME_LENGTH);
        buf.writeVarLong(1L);
        assertThrows(DecoderException.class, () -> WaypointPayloads.Upsert.CODEC.decode(buf));
    }

    @Test
    void worstCaseMaxSnapshotFitsClientboundPayloadLimit() {
        int max = MapServerConfig.MAX_SHARED_WAYPOINTS;
        List<SharedWaypoint> entries = new ArrayList<>(max);
        String name = "\u4E16".repeat(SharedWaypoint.MAX_NAME_LENGTH); // 3 UTF-8 bytes/char
        String owner = "\u4E16".repeat(SharedWaypoint.MAX_OWNER_NAME_LENGTH);
        String dim = "mod:" + "a".repeat(SharedWaypoint.MAX_SYNC_DIMENSION_LENGTH - 4);
        UUID ownerId = UUID.randomUUID();
        for (int i = 0; i < max; i++) {
            entries.add(
                    new SharedWaypoint(
                            UUID.randomUUID(),
                            name,
                            dim,
                            SharedWaypoint.MAX_HORIZONTAL,
                            SharedWaypoint.MAX_VERTICAL,
                            -SharedWaypoint.MAX_HORIZONTAL,
                            0xFFFFFFFF,
                            Long.MAX_VALUE,
                            ownerId,
                            owner,
                            i + 1L));
        }
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        WaypointPayloads.Snapshot.CODEC.encode(buf, new WaypointPayloads.Snapshot(max, entries));
        assertTrue(
                buf.readableBytes() < 1_048_576,
                "Worst-case snapshot exceeds 1 MiB limit: " + buf.readableBytes());
        assertEquals(max, WaypointPayloads.Snapshot.CODEC.decode(buf).waypoints().size());
    }
}
