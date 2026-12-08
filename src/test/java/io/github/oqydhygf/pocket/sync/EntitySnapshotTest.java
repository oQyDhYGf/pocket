package io.github.oqydhygf.pocket.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.oqydhygf.pocket.data.EntityOwnerData;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class EntitySnapshotTest {
    private static final UUID ENTITY_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID OWNER_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void absentOwnersAndNamesWithinTheWireLimitRoundTripUnchanged() {
        for (var owner :
                List.of(
                        EntityOwnerData.NONE,
                        new EntityOwnerData(OWNER_ID, null),
                        new EntityOwnerData(OWNER_ID, ""),
                        new EntityOwnerData(OWNER_ID, "x".repeat(256)),
                        new EntityOwnerData(OWNER_ID, "漢".repeat(256)),
                        new EntityOwnerData(OWNER_ID, "x".repeat(254) + "😺"))) {
            var original = snapshot(owner);
            assertEquals(original, roundTrip(original));
        }
    }

    @Test
    void ownersWithheldFromNonOperatorsStayDistinctFromNoOwner() {
        var withheld = snapshot(null);
        assertEquals(withheld, roundTrip(withheld));
        org.junit.jupiter.api.Assertions.assertNull(roundTrip(withheld).details().owner());
        assertEquals(
                EntityOwnerData.NONE,
                roundTrip(snapshot(EntityOwnerData.NONE)).details().owner(),
                "No owner must not read back as withheld");
    }

    @Test
    void oversizedOwnerNamesPreserveTheUuidAndFollowingSnapshot() {
        var original = snapshot(new EntityOwnerData(OWNER_ID, "x".repeat(257)));
        var following = new EntitySnapshot(UUID.randomUUID(), new AABB(4, 5, 6, 7, 8, 9), null);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            EntitySnapshot.CODEC.encode(buffer, original);
            EntitySnapshot.CODEC.encode(buffer, following);
            assertEquals(
                    snapshot(new EntityOwnerData(OWNER_ID, "x".repeat(256))),
                    EntitySnapshot.CODEC.decode(buffer));
            assertEquals(following, EntitySnapshot.CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
            assertEquals(257, original.details().owner().name().length());
        } finally {
            buffer.release();
        }
    }

    @Test
    void truncationKeepsSupplementaryCharactersWholeAtTheBoundary() {
        for (int prefix : new int[] {254, 255}) {
            var original = snapshot(new EntityOwnerData(OWNER_ID, "x".repeat(prefix) + "😺tail"));
            String expected = "x".repeat(prefix) + (prefix == 254 ? "😺" : "");
            assertEquals(snapshot(new EntityOwnerData(OWNER_ID, expected)), roundTrip(original));
        }
    }

    private static EntitySnapshot roundTrip(EntitySnapshot snapshot) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            EntitySnapshot.CODEC.encode(buffer, snapshot);
            var result = EntitySnapshot.CODEC.decode(buffer);
            assertEquals(0, buffer.readableBytes());
            return result;
        } finally {
            buffer.release();
        }
    }

    private static EntitySnapshot snapshot(EntityOwnerData owner) {
        return new EntitySnapshot(
                ENTITY_ID,
                new AABB(1, 2, 3, 4, 5, 6),
                new EntitySnapshot.Details(
                        new Vec3(1, 2, 3),
                        new Vec3(0.1, 0.2, 0.3),
                        45,
                        15,
                        true,
                        7,
                        10,
                        20,
                        32,
                        owner));
    }
}
