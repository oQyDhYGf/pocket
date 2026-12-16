package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.Unpooled;
import java.util.BitSet;
import net.minecraft.SharedConstants;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

final class MapPayloadsTest {
    @BeforeAll
    static void bootstrap() {
        // Dimension heights are checked against the dimension type's limits.
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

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

    @Test
    void syncRegionsRoundTripCompactly() {
        long[] regions = {ChunkPos.pack(0, 0), ChunkPos.pack(-1, 0), ChunkPos.pack(-1, -1)};
        MapPayloads.SyncRegions sent =
                new MapPayloads.SyncRegions(
                        Identifier.parse("minecraft:the_nether"),
                        9,
                        MapPayloads.DENY_NONE,
                        regions,
                        new int[] {3, 1026, 0});
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        MapPayloads.SyncRegions.CODEC.encode(buf, sent);
        int bytes = buf.readableBytes();
        MapPayloads.SyncRegions decoded = MapPayloads.SyncRegions.CODEC.decode(buf);

        assertEquals(9, decoded.requestId());
        assertEquals(MapPayloads.DENY_NONE, decoded.deny());
        assertArrayEquals(regions, decoded.regions());
        assertArrayEquals(new int[] {3, 1026, 0}, decoded.sectors());
        // Neighbouring regions take two bytes each, and their sizes one or two, not eight.
        assertTrue(bytes < 40, "Region list not compact: " + bytes + " bytes");
    }

    @Test
    void syncHeadersKeepSavedPendingAndUnreadableRegionsApart() {
        long[] saved = new long[MapRegions.CHUNKS];
        saved[0] = MapStorageAccess.diskStamp((2 << 8) | 1, 1_700_000_000);
        saved[33] = MapStorageAccess.STAMP_PENDING;
        saved[1023] = MapStorageAccess.diskStamp((9 << 8) | 3, 1_700_000_500);
        long[] regions = {ChunkPos.pack(3, -4), ChunkPos.pack(4, -4)};
        MapPayloads.SyncHeaders sent =
                new MapPayloads.SyncHeaders(
                        Identifier.parse("minecraft:overworld"),
                        11,
                        regions,
                        new long[][] {saved, null});
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        MapPayloads.SyncHeaders.CODEC.encode(buf, sent);
        MapPayloads.SyncHeaders decoded = MapPayloads.SyncHeaders.CODEC.decode(buf);

        assertEquals(11, decoded.requestId());
        assertArrayEquals(regions, decoded.regions());
        assertArrayEquals(saved, decoded.stamps()[0]);
        assertNull(decoded.stamps()[1], "An unreadable region stays unreadable");
    }

    @Test
    void syncHeaderRequestsAreCapped() {
        long[] regions = new long[MapPayloads.MAX_SYNC_HEADER_REGIONS + 5];
        for (int i = 0; i < regions.length; i++) regions[i] = ChunkPos.pack(i, -i);
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        MapPayloads.SyncHeadersRequest.CODEC.encode(
                buf,
                new MapPayloads.SyncHeadersRequest(
                        Identifier.parse("minecraft:overworld"), 3, regions, true));
        MapPayloads.SyncHeadersRequest decoded = MapPayloads.SyncHeadersRequest.CODEC.decode(buf);
        assertEquals(MapPayloads.MAX_SYNC_HEADER_REGIONS, decoded.regions().length);
        assertEquals(ChunkPos.pack(15, -15), decoded.regions()[15]);
        assertTrue(decoded.fast());
    }

    @Test
    void syncSurfaceRequestsCarryASurfaceRequest() {
        MapPayloads.SurfaceRequest request =
                new MapPayloads.SurfaceRequest(
                        Identifier.parse("minecraft:overworld"),
                        5,
                        new long[] {ChunkPos.pack(1, 2)},
                        new long[] {77L},
                        new long[] {(1L << 62) | 4L},
                        false);
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        MapPayloads.SyncSurfaceRequest.CODEC.encode(
                buf, new MapPayloads.SyncSurfaceRequest(request, true));
        MapPayloads.SyncSurfaceRequest sync = MapPayloads.SyncSurfaceRequest.CODEC.decode(buf);
        assertTrue(sync.fast(), "Whether it asks to go fast");
        MapPayloads.SurfaceRequest decoded = sync.request();
        assertEquals(5, decoded.requestId());
        assertArrayEquals(request.chunks(), decoded.chunks());
        assertArrayEquals(request.hashes(), decoded.hashes());
        assertArrayEquals(request.stamps(), decoded.stamps());
        assertNotEquals(
                MapPayloads.SurfaceRequest.TYPE.id(),
                MapPayloads.SyncSurfaceRequest.TYPE.id(),
                "The server tells sync requests apart by their channel");
    }

    @Test
    void capabilitiesSayWhetherSyncMayGoFast() {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        MapPayloads.Capabilities.CODEC.encode(
                buf,
                new MapPayloads.Capabilities(
                        true,
                        false,
                        MapPayloads.DENY_DISABLED,
                        64,
                        java.util.List.of(
                                new MapPayloads.Dimension(
                                        Identifier.parse("minecraft:overworld"), -64, 384),
                                new MapPayloads.Dimension(
                                        Identifier.parse("example:deep"), -2032, 4064),
                                new MapPayloads.Dimension(
                                        Identifier.parse("example:broken"), 2000, 384)),
                        MapPayloads.DENY_OPS_ONLY));
        MapPayloads.Capabilities decoded = MapPayloads.Capabilities.CODEC.decode(buf);
        assertEquals(MapPayloads.DENY_OPS_ONLY, decoded.denyFastSync());
        assertEquals(64, decoded.max3DAreaChunks());
        assertEquals(3, decoded.dimensions().size());
        MapPayloads.Dimension overworld = decoded.dimensions().getFirst();
        assertEquals(Identifier.parse("minecraft:overworld"), overworld.id());
        assertEquals(-64, overworld.minY());
        assertEquals(319, overworld.maxY());
        assertEquals(2031, decoded.dimensions().get(1).maxY(), "The tallest a world can be");
        assertEquals(0, decoded.dimensions().get(2).height(), "Past the top of any world");
    }

    @Test
    void capabilitiesNeverAllowA3DAreaBeyondWhatServersMayConfigure() {
        for (int sent : new int[] {Integer.MAX_VALUE, -5, 0}) {
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            MapPayloads.Capabilities.CODEC.encode(
                    buf,
                    new MapPayloads.Capabilities(
                            true,
                            true,
                            (byte) 0,
                            sent,
                            java.util.List.of(),
                            MapPayloads.DENY_OPS_ONLY));
            int area = MapPayloads.Capabilities.CODEC.decode(buf).max3DAreaChunks();
            assertEquals(
                    sent > 0 ? MapServerConfig.MAX_3D_AREA_CHUNKS : 1,
                    area,
                    "Area sent as " + sent);
        }
    }
}
