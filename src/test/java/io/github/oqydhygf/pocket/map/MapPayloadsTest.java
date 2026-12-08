package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.Unpooled;
import java.util.BitSet;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

final class MapPayloadsTest {
    @Test
    void surfaceRequestCodecRoundTripsAndIsCompact() {
        long[] chunks = {
            ChunkPos.pack(10, -3), ChunkPos.pack(11, -3), ChunkPos.pack(-40000, 1_000_000)
        };
        long[] hashes = {0x1234_5678_9ABC_DEF0L, -1L, 0L};
        // A stamped chunk, an unstamped one, and one the client has never seen.
        long[] stamps = {(1L << 62) | (7L << 32) | 1_700_000_000L, 0L, 0L};
        MapPayloads.SurfaceRequest request =
                new MapPayloads.SurfaceRequest(
                        Identifier.parse("minecraft:overworld"), 42, chunks, hashes, stamps, true);
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        MapPayloads.SurfaceRequest.CODEC.encode(buf, request);
        int bytes = buf.readableBytes();
        MapPayloads.SurfaceRequest decoded = MapPayloads.SurfaceRequest.CODEC.decode(buf);

        assertEquals(42, decoded.requestId());
        assertTrue(decoded.underRoof());
        assertArrayEquals(chunks, decoded.chunks());
        assertArrayEquals(stamps, decoded.stamps());
        assertArrayEquals(hashes, decoded.hashes());
        // Flat encoding was 24 bytes per chunk; stamped ~19, unstamped ~11, unseen ~3-9.
        assertTrue(bytes < 3 * 24, "Surface request not compact: " + bytes + " bytes");
    }

    @Test
    void surfaceResponsePreservesUnavailableBitsDistinctFromUnchanged() {
        BitSet unchanged = new BitSet(4);
        unchanged.set(0);
        unchanged.set(2);
        BitSet unavailable = new BitSet(4);
        unavailable.set(1);
        MapPayloads.SurfaceResponse response =
                new MapPayloads.SurfaceResponse(
                        Identifier.parse("minecraft:overworld"),
                        7,
                        4,
                        unchanged,
                        unavailable,
                        new short[] {0},
                        new long[] {(1L << 62) | 42L},
                        new byte[0]);
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        MapPayloads.SurfaceResponse.CODEC.encode(buf, response);
        MapPayloads.SurfaceResponse decoded = MapPayloads.SurfaceResponse.CODEC.decode(buf);

        assertEquals(4, decoded.checkedCount());
        assertTrue(decoded.unchangedBits().get(0));
        assertFalse(decoded.unchangedBits().get(1));
        assertTrue(decoded.unavailableBits().get(1));
        assertFalse(decoded.unavailableBits().get(0));
    }
}
