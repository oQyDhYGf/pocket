package io.github.oqydhygf.pocket.map;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * Compact binary custom payloads for server-assisted 2D map surfaces and 3D voxel streaming.
 *
 * <p>Minecraft 26.2 enforces 32,767 bytes max for serverbound custom payloads and 1,048,576 bytes
 * max for clientbound custom payloads; every codec below enforces strict bounds well below those
 * limits.
 */
public final class MapPayloads {
    public static final int MAX_SURFACE_CHUNKS = 128;
    public static final int MAX_VOXEL_CHUNKS = 64;
    public static final int MAX_CLIENTBOUND_BLOB = 512 * 1024;
    public static final int MAX_DIMENSIONS = 64;

    /** Most regions one sync lists, nearest to the player first. */
    public static final int MAX_SYNC_REGIONS = 65_536;

    /** Most region headers one sync request asks for. */
    public static final int MAX_SYNC_HEADER_REGIONS = 16;

    public static final byte DENY_NONE = 0;
    public static final byte DENY_DISABLED = 1;
    public static final byte DENY_OPS_ONLY = 2;

    /** Cancel kinds; each request kind has its own request ID sequence. */
    public static final byte CANCEL_SURFACE = 1;

    public static final byte CANCEL_VOXEL = 2;

    /** Cancels a map sync: its queued surface batches and the regions or headers it awaits. */
    public static final byte CANCEL_SYNC = 3;

    private MapPayloads() {}

    private static Identifier channel(String name) {
        // Surface data sampled differently would never hash alike: such versions share no channels.
        return Pocket.id("v" + SyncPayloads.PROTOCOL + "/map" + SurfaceData.FORMAT + "_" + name);
    }

    /**
     * Sent on join (and on config/permission changes) so the client knows what the server allows.
     * {@code denyFastSync} is why the player may not sync fast ({@link SyncSurfaceRequest#fast}),
     * or {@link #DENY_NONE}.
     */
    public record Capabilities(
            boolean canFill,
            boolean can3D,
            byte deny3DReason,
            int max3DAreaChunks,
            List<Dimension> dimensions,
            byte denyFastSync)
            implements CustomPacketPayload {
        public static final Type<Capabilities> TYPE = new Type<>(channel("caps"));
        static final StreamCodec<FriendlyByteBuf, Capabilities> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            buf.writeBoolean(p.canFill);
                            buf.writeBoolean(p.can3D);
                            buf.writeByte(p.deny3DReason);
                            buf.writeVarInt(p.max3DAreaChunks);
                            int dimCount = Math.min(p.dimensions.size(), MAX_DIMENSIONS);
                            buf.writeVarInt(dimCount);
                            for (int i = 0; i < dimCount; i++) {
                                Dimension dim = p.dimensions.get(i);
                                Identifier.STREAM_CODEC.encode(buf, dim.id());
                                buf.writeVarInt(dim.minY());
                                buf.writeVarInt(dim.height());
                            }
                            buf.writeByte(p.denyFastSync);
                        },
                        buf -> {
                            boolean canFill = buf.readBoolean();
                            boolean can3D = buf.readBoolean();
                            byte deny3D = buf.readByte();
                            // A server could ask for any area; each chunk in it is held in memory.
                            int max3D =
                                    Math.clamp(
                                            buf.readVarInt(),
                                            1,
                                            MapServerConfig.MAX_3D_AREA_CHUNKS);
                            int dimCount = Math.clamp(buf.readVarInt(), 0, MAX_DIMENSIONS);
                            List<Dimension> dims = new ArrayList<>(dimCount);
                            for (int i = 0; i < dimCount; i++) {
                                Identifier id = Identifier.STREAM_CODEC.decode(buf);
                                int minY = buf.readVarInt();
                                int height = buf.readVarInt();
                                dims.add(Dimension.checked(id, minY, height));
                            }
                            byte denyFast = buf.readByte();
                            return new Capabilities(
                                    canFill, can3D, deny3D, max3D, List.copyOf(dims), denyFast);
                        });

        @Override
        public Type<Capabilities> type() {
            return TYPE;
        }
    }

    /**
     * A dimension of the server, with its lowest block Y and how many blocks high it is: the client
     * cannot tell for one it is not in, as it is not told which dimension type each one has. {@code
     * height} is 0 when unknown.
     */
    public record Dimension(Identifier id, int minY, int height) {
        /** As sent, or with height 0 when the server sent heights no world can have. */
        static Dimension checked(Identifier id, int minY, int height) {
            boolean valid =
                    height >= DimensionType.MIN_HEIGHT
                            && height <= DimensionType.Y_SIZE
                            && minY >= DimensionType.MIN_Y
                            && minY <= DimensionType.MAX_Y + 1 - height;
            return valid ? new Dimension(id, minY, height) : new Dimension(id, 0, 0);
        }

        /** The highest block Y. */
        public int maxY() {
            return minY + height - 1;
        }
    }

    /**
     * Client request for chunk surfaces, closest to the view center first. A chunk the client has
     * never seen has hash {@code 0} and is always answered with its surface; a known chunk carries
     * its 64-bit canonical surface hash and last server stamp ({@code 0} if unstamped) and is
     * answered "unchanged" while it matches. {@code underRoof} asks for a ceiling dimension's
     * caverns instead of its top.
     *
     * <p>Wire format per chunk: a flag byte, zigzag-varint X/Z deltas from the previous chunk, then
     * the hash and stamp only when known — about 19 bytes for a stamped chunk and 3 for an unseen
     * one instead of a flat 24.
     */
    public record SurfaceRequest(
            Identifier dimension,
            int requestId,
            long[] chunks,
            long[] hashes,
            long[] stamps,
            boolean underRoof)
            implements CustomPacketPayload {
        private static final int FLAG_HASH = 1;
        private static final int FLAG_STAMP = 2;

        public static final Type<SurfaceRequest> TYPE = new Type<>(channel("surface_req"));
        static final StreamCodec<FriendlyByteBuf, SurfaceRequest> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            Identifier.STREAM_CODEC.encode(buf, p.dimension);
                            buf.writeVarInt(p.requestId);
                            buf.writeBoolean(p.underRoof);
                            int n = Math.min(p.chunks.length, MAX_SURFACE_CHUNKS);
                            buf.writeVarInt(n);
                            int prevX = 0;
                            int prevZ = 0;
                            for (int i = 0; i < n; i++) {
                                long hash = p.hashes[i];
                                long stamp = p.stamps[i];
                                int x = ChunkPos.getX(p.chunks[i]);
                                int z = ChunkPos.getZ(p.chunks[i]);
                                buf.writeByte(
                                        (hash != 0L ? FLAG_HASH : 0)
                                                | (stamp != 0L ? FLAG_STAMP : 0));
                                buf.writeVarInt(zigzag(x - prevX));
                                buf.writeVarInt(zigzag(z - prevZ));
                                prevX = x;
                                prevZ = z;
                                if (hash != 0L) buf.writeLong(hash);
                                if (stamp != 0L) buf.writeLong(stamp);
                            }
                        },
                        buf -> {
                            Identifier dim = Identifier.STREAM_CODEC.decode(buf);
                            int reqId = buf.readVarInt();
                            boolean underRoof = buf.readBoolean();
                            int n = Math.clamp(buf.readVarInt(), 0, MAX_SURFACE_CHUNKS);
                            long[] chunks = new long[n];
                            long[] hashes = new long[n];
                            long[] stamps = new long[n];
                            int x = 0;
                            int z = 0;
                            for (int i = 0; i < n; i++) {
                                int flags = buf.readUnsignedByte();
                                x += unzigzag(buf.readVarInt());
                                z += unzigzag(buf.readVarInt());
                                chunks[i] = ChunkPos.pack(x, z);
                                if ((flags & FLAG_HASH) != 0) hashes[i] = buf.readLong();
                                if ((flags & FLAG_STAMP) != 0) stamps[i] = buf.readLong();
                            }
                            return new SurfaceRequest(
                                    dim, reqId, chunks, hashes, stamps, underRoof);
                        });

        @Override
        public Type<SurfaceRequest> type() {
            return TYPE;
        }
    }

    private static int zigzag(int value) {
        return (value << 1) ^ (value >> 31);
    }

    private static int unzigzag(int value) {
        return (value >>> 1) ^ -(value & 1);
    }

    /**
     * Compact surface reply: unchanged chunks are marked in {@code unchangedBits} (1 bit/chunk),
     * failed/unavailable chunks in {@code unavailableBits} (so the client backs off instead of
     * treating them as unchanged), newly assigned server stamps are sent only for unchanged chunks
     * whose stamp changed, and compressed surface data only for chunks that are new or changed.
     */
    public record SurfaceResponse(
            Identifier dimension,
            int requestId,
            int checkedCount,
            BitSet unchangedBits,
            BitSet unavailableBits,
            short[] stampedIndices,
            long[] stampedValues,
            byte[] changedCompressedBatch)
            implements CustomPacketPayload {
        public static final Type<SurfaceResponse> TYPE = new Type<>(channel("surface_res"));
        static final StreamCodec<FriendlyByteBuf, SurfaceResponse> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            Identifier.STREAM_CODEC.encode(buf, p.dimension);
                            buf.writeVarInt(p.requestId);
                            int checked = Math.clamp(p.checkedCount, 0, MAX_SURFACE_CHUNKS);
                            buf.writeVarInt(checked);
                            buf.writeFixedBitSet(p.unchangedBits, checked);
                            buf.writeFixedBitSet(p.unavailableBits, checked);
                            int stamped = Math.min(p.stampedIndices.length, MAX_SURFACE_CHUNKS);
                            buf.writeVarInt(stamped);
                            for (int i = 0; i < stamped; i++) {
                                buf.writeShort(p.stampedIndices[i]);
                                buf.writeLong(p.stampedValues[i]);
                            }
                            buf.writeByteArray(p.changedCompressedBatch);
                        },
                        buf -> {
                            Identifier dim = Identifier.STREAM_CODEC.decode(buf);
                            int reqId = buf.readVarInt();
                            int checked = Math.clamp(buf.readVarInt(), 0, MAX_SURFACE_CHUNKS);
                            BitSet unchanged = buf.readFixedBitSet(checked);
                            BitSet unavailable = buf.readFixedBitSet(checked);
                            int stamped = Math.clamp(buf.readVarInt(), 0, MAX_SURFACE_CHUNKS);
                            short[] indices = new short[stamped];
                            long[] values = new long[stamped];
                            for (int i = 0; i < stamped; i++) {
                                indices[i] = buf.readShort();
                                values[i] = buf.readLong();
                            }
                            byte[] changed = buf.readByteArray(MAX_CLIENTBOUND_BLOB);
                            return new SurfaceResponse(
                                    dim,
                                    reqId,
                                    checked,
                                    unchanged,
                                    unavailable,
                                    indices,
                                    values,
                                    changed);
                        });

        @Override
        public Type<SurfaceResponse> type() {
            return TYPE;
        }
    }

    /** Client request for simplified 3D voxel chunks within the allowed 3D area. */
    public record VoxelRequest(Identifier dimension, int requestId, long[] chunks)
            implements CustomPacketPayload {
        public static final Type<VoxelRequest> TYPE = new Type<>(channel("3d_req"));
        static final StreamCodec<FriendlyByteBuf, VoxelRequest> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            Identifier.STREAM_CODEC.encode(buf, p.dimension);
                            buf.writeVarInt(p.requestId);
                            int n = Math.min(p.chunks.length, MAX_VOXEL_CHUNKS);
                            buf.writeVarInt(n);
                            for (int i = 0; i < n; i++) buf.writeLong(p.chunks[i]);
                        },
                        buf -> {
                            Identifier dim = Identifier.STREAM_CODEC.decode(buf);
                            int reqId = buf.readVarInt();
                            int n = Math.clamp(buf.readVarInt(), 0, MAX_VOXEL_CHUNKS);
                            long[] chunks = new long[n];
                            for (int i = 0; i < n; i++) chunks[i] = buf.readLong();
                            return new VoxelRequest(dim, reqId, chunks);
                        });

        @Override
        public Type<VoxelRequest> type() {
            return TYPE;
        }
    }

    public record VoxelEntry(long chunkPos, byte status, byte[] compressedData) {}

    public record VoxelResponse(Identifier dimension, int requestId, List<VoxelEntry> entries)
            implements CustomPacketPayload {
        public static final Type<VoxelResponse> TYPE = new Type<>(channel("3d_res"));
        static final StreamCodec<FriendlyByteBuf, VoxelResponse> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            Identifier.STREAM_CODEC.encode(buf, p.dimension);
                            buf.writeVarInt(p.requestId);
                            int n = Math.min(p.entries.size(), MAX_VOXEL_CHUNKS);
                            buf.writeVarInt(n);
                            for (int i = 0; i < n; i++) {
                                VoxelEntry e = p.entries.get(i);
                                buf.writeLong(e.chunkPos);
                                buf.writeByte(e.status);
                                buf.writeByteArray(e.compressedData);
                            }
                        },
                        buf -> {
                            Identifier dim = Identifier.STREAM_CODEC.decode(buf);
                            int reqId = buf.readVarInt();
                            int n = Math.clamp(buf.readVarInt(), 0, MAX_VOXEL_CHUNKS);
                            List<VoxelEntry> list = new ArrayList<>(n);
                            for (int i = 0; i < n; i++) {
                                long pos = buf.readLong();
                                byte status = buf.readByte();
                                byte[] data = buf.readByteArray(MAX_CLIENTBOUND_BLOB);
                                list.add(new VoxelEntry(pos, status, data));
                            }
                            return new VoxelResponse(dim, reqId, List.copyOf(list));
                        });

        @Override
        public Type<VoxelResponse> type() {
            return TYPE;
        }
    }

    /** Cancels pending server-side work for requests older than {@code minKeepRequestId}. */
    public record CancelRequest(byte kind, int minKeepRequestId) implements CustomPacketPayload {
        public static final Type<CancelRequest> TYPE = new Type<>(channel("cancel"));
        static final StreamCodec<FriendlyByteBuf, CancelRequest> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            buf.writeByte(p.kind);
                            buf.writeVarInt(p.minKeepRequestId);
                        },
                        buf -> new CancelRequest(buf.readByte(), buf.readVarInt()));

        @Override
        public Type<CancelRequest> type() {
            return TYPE;
        }
    }

    /**
     * Starts a map sync: asks which regions the server has saved for a dimension. Sync requests
     * share the surface request ID sequence, but are cancelled on their own ({@link #CANCEL_SYNC}).
     */
    public record SyncRegionsRequest(Identifier dimension, int requestId)
            implements CustomPacketPayload {
        public static final Type<SyncRegionsRequest> TYPE = new Type<>(channel("sync_regions_req"));
        static final StreamCodec<FriendlyByteBuf, SyncRegionsRequest> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            Identifier.STREAM_CODEC.encode(buf, p.dimension);
                            buf.writeVarInt(p.requestId);
                        },
                        buf ->
                                new SyncRegionsRequest(
                                        Identifier.STREAM_CODEC.decode(buf), buf.readVarInt()));

        @Override
        public Type<SyncRegionsRequest> type() {
            return TYPE;
        }
    }

    /**
     * The regions saved for a dimension, nearest to the player first, and the size of each one's
     * file in 4 KiB sectors ({@code sectors[i]} for {@code regions[i]}); or, with {@code deny}
     * other than {@link #DENY_NONE}, why the player may not sync (also sent to stop a sync in
     * progress when the permission is lost, with no regions).
     */
    public record SyncRegions(
            Identifier dimension, int requestId, byte deny, long[] regions, int[] sectors)
            implements CustomPacketPayload {
        public SyncRegions(Identifier dimension, int requestId, byte deny) {
            this(dimension, requestId, deny, new long[0], new int[0]);
        }

        public static final Type<SyncRegions> TYPE = new Type<>(channel("sync_regions"));
        static final StreamCodec<FriendlyByteBuf, SyncRegions> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            Identifier.STREAM_CODEC.encode(buf, p.dimension);
                            buf.writeVarInt(p.requestId);
                            buf.writeByte(p.deny);
                            int n = Math.min(p.regions.length, MAX_SYNC_REGIONS);
                            buf.writeVarInt(n);
                            writeDeltas(buf, p.regions, n);
                            for (int i = 0; i < n; i++) {
                                buf.writeVarInt(
                                        i < p.sectors.length ? Math.max(0, p.sectors[i]) : 0);
                            }
                        },
                        buf -> {
                            Identifier dim = Identifier.STREAM_CODEC.decode(buf);
                            int reqId = buf.readVarInt();
                            byte deny = buf.readByte();
                            int n = Math.clamp(buf.readVarInt(), 0, MAX_SYNC_REGIONS);
                            long[] regions = readDeltas(buf, n);
                            int[] sectors = new int[n];
                            for (int i = 0; i < n; i++) sectors[i] = Math.max(0, buf.readVarInt());
                            return new SyncRegions(dim, reqId, deny, regions, sectors);
                        });

        @Override
        public Type<SyncRegions> type() {
            return TYPE;
        }
    }

    /**
     * Asks for the chunk stamps in the headers of some of a dimension's regions; {@code fast} as
     * for a {@link SyncSurfaceRequest}.
     */
    public record SyncHeadersRequest(
            Identifier dimension, int requestId, long[] regions, boolean fast)
            implements CustomPacketPayload {
        public static final Type<SyncHeadersRequest> TYPE = new Type<>(channel("sync_headers_req"));
        static final StreamCodec<FriendlyByteBuf, SyncHeadersRequest> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            Identifier.STREAM_CODEC.encode(buf, p.dimension);
                            buf.writeVarInt(p.requestId);
                            int n = Math.min(p.regions.length, MAX_SYNC_HEADER_REGIONS);
                            buf.writeVarInt(n);
                            writeDeltas(buf, p.regions, n);
                            buf.writeBoolean(p.fast);
                        },
                        buf -> {
                            Identifier dim = Identifier.STREAM_CODEC.decode(buf);
                            int reqId = buf.readVarInt();
                            int n = Math.clamp(buf.readVarInt(), 0, MAX_SYNC_HEADER_REGIONS);
                            long[] regions = readDeltas(buf, n);
                            return new SyncHeadersRequest(dim, reqId, regions, buf.readBoolean());
                        });

        @Override
        public Type<SyncHeadersRequest> type() {
            return TYPE;
        }
    }

    /**
     * The chunk stamps of the asked regions: {@code stamps[i]} holds {@link MapRegions#CHUNKS}
     * stamps for {@code regions[i]} in header order ({@link MapStorageAccess#STAMP_ABSENT} where
     * nothing is saved, {@link MapStorageAccess#STAMP_PENDING} for an unsaved write), or is {@code
     * null} when the region could not be read.
     *
     * <p>Wire format per region: its position, whether it was read, then two 1024-bit sets (saved,
     * pending) and the stamp of each saved chunk.
     */
    public record SyncHeaders(Identifier dimension, int requestId, long[] regions, long[][] stamps)
            implements CustomPacketPayload {
        public static final Type<SyncHeaders> TYPE = new Type<>(channel("sync_headers"));
        static final StreamCodec<FriendlyByteBuf, SyncHeaders> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            Identifier.STREAM_CODEC.encode(buf, p.dimension);
                            buf.writeVarInt(p.requestId);
                            int n = Math.min(p.regions.length, MAX_SYNC_HEADER_REGIONS);
                            buf.writeVarInt(n);
                            for (int i = 0; i < n; i++) {
                                buf.writeLong(p.regions[i]);
                                long[] stamps = p.stamps[i];
                                buf.writeBoolean(stamps != null);
                                if (stamps == null) continue;
                                BitSet saved = new BitSet(MapRegions.CHUNKS);
                                BitSet pending = new BitSet(MapRegions.CHUNKS);
                                for (int c = 0; c < MapRegions.CHUNKS; c++) {
                                    if (stamps[c] == MapStorageAccess.STAMP_PENDING) {
                                        pending.set(c);
                                    } else if (stamps[c] != MapStorageAccess.STAMP_ABSENT) {
                                        saved.set(c);
                                    }
                                }
                                buf.writeFixedBitSet(saved, MapRegions.CHUNKS);
                                buf.writeFixedBitSet(pending, MapRegions.CHUNKS);
                                for (int c = saved.nextSetBit(0);
                                        c >= 0;
                                        c = saved.nextSetBit(c + 1)) {
                                    buf.writeLong(stamps[c]);
                                }
                            }
                        },
                        buf -> {
                            Identifier dim = Identifier.STREAM_CODEC.decode(buf);
                            int reqId = buf.readVarInt();
                            int n = Math.clamp(buf.readVarInt(), 0, MAX_SYNC_HEADER_REGIONS);
                            long[] regions = new long[n];
                            long[][] stamps = new long[n][];
                            for (int i = 0; i < n; i++) {
                                regions[i] = buf.readLong();
                                if (!buf.readBoolean()) continue;
                                BitSet saved = buf.readFixedBitSet(MapRegions.CHUNKS);
                                BitSet pending = buf.readFixedBitSet(MapRegions.CHUNKS);
                                long[] out = new long[MapRegions.CHUNKS];
                                for (int c = pending.nextSetBit(0);
                                        c >= 0;
                                        c = pending.nextSetBit(c + 1)) {
                                    out[c] = MapStorageAccess.STAMP_PENDING;
                                }
                                for (int c = saved.nextSetBit(0);
                                        c >= 0;
                                        c = saved.nextSetBit(c + 1)) {
                                    long stamp = buf.readLong();
                                    // A stamp that collides with a marker still means "saved".
                                    out[c] =
                                            stamp == MapStorageAccess.STAMP_ABSENT
                                                    ? MapStorageAccess.STAMP_PENDING
                                                    : stamp;
                                }
                                stamps[i] = out;
                            }
                            return new SyncHeaders(dim, reqId, regions, stamps);
                        });

        @Override
        public Type<SyncHeaders> type() {
            return TYPE;
        }
    }

    /**
     * A {@link SurfaceRequest} made by a map sync: answered with a {@link SurfaceResponse} after
     * the player's map view requests, and only while the player may sync. A {@code fast} one asks
     * to be served as fast as the server can read its chunks, past the player's rate limit, which
     * the server grants only to players it allows ({@link Capabilities#denyFastSync}).
     */
    public record SyncSurfaceRequest(SurfaceRequest request, boolean fast)
            implements CustomPacketPayload {
        public static final Type<SyncSurfaceRequest> TYPE = new Type<>(channel("sync_surface_req"));
        static final StreamCodec<FriendlyByteBuf, SyncSurfaceRequest> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            SurfaceRequest.CODEC.encode(buf, p.request);
                            buf.writeBoolean(p.fast);
                        },
                        buf ->
                                new SyncSurfaceRequest(
                                        SurfaceRequest.CODEC.decode(buf), buf.readBoolean()));

        @Override
        public Type<SyncSurfaceRequest> type() {
            return TYPE;
        }
    }

    /** Writes {@code n} packed positions as zigzag deltas from the previous one. */
    private static void writeDeltas(FriendlyByteBuf buf, long[] positions, int n) {
        int prevX = 0;
        int prevZ = 0;
        for (int i = 0; i < n; i++) {
            int x = ChunkPos.getX(positions[i]);
            int z = ChunkPos.getZ(positions[i]);
            buf.writeVarInt(zigzag(x - prevX));
            buf.writeVarInt(zigzag(z - prevZ));
            prevX = x;
            prevZ = z;
        }
    }

    private static long[] readDeltas(FriendlyByteBuf buf, int n) {
        long[] positions = new long[n];
        int x = 0;
        int z = 0;
        for (int i = 0; i < n; i++) {
            x += unzigzag(buf.readVarInt());
            z += unzigzag(buf.readVarInt());
            positions[i] = ChunkPos.pack(x, z);
        }
        return positions;
    }

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(Capabilities.TYPE, Capabilities.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(SurfaceRequest.TYPE, SurfaceRequest.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SurfaceResponse.TYPE, SurfaceResponse.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(VoxelRequest.TYPE, VoxelRequest.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(VoxelResponse.TYPE, VoxelResponse.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(CancelRequest.TYPE, CancelRequest.CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(SyncRegionsRequest.TYPE, SyncRegionsRequest.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SyncRegions.TYPE, SyncRegions.CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(SyncHeadersRequest.TYPE, SyncHeadersRequest.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SyncHeaders.TYPE, SyncHeaders.CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(SyncSurfaceRequest.TYPE, SyncSurfaceRequest.CODEC);
    }
}
