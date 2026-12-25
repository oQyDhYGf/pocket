package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.map.MapPayloads;
import io.github.oqydhygf.pocket.map.SurfaceData;
import io.github.oqydhygf.pocket.map.VoxelChunkData;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import net.minecraft.SharedConstants;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

final class Map3DStreamTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final Identifier OW = Identifier.parse(OVERWORLD);

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** No loaded chunks and no 2D surfaces: nothing but voxel responses feeds the stream. */
    private static final Map3DStream.LocalSource NO_SOURCE =
            new Map3DStream.LocalSource() {
                @Override
                public LevelChunk loadedChunk(String dimension, int chunkX, int chunkZ) {
                    return null;
                }

                @Override
                public boolean copySurface(
                        String dimension,
                        int chunkX,
                        int chunkZ,
                        byte[] colors,
                        short[] heights,
                        int[] blocks) {
                    return false;
                }
            };

    @Test
    void splitVoxelResponseKeepsRemainingChunksInFlightAndTracksUsedBytes() {
        Map3DStream stream = new Map3DStream();
        try {
            long c0 = ChunkPos.pack(0, 0);
            long c1 = ChunkPos.pack(1, 0);
            Identifier ow = Identifier.parse("minecraft:overworld");
            int reqId = stream.registerInFlight("minecraft:overworld", new long[] {c0, c1}, 1L);
            assertEquals(1, stream.inFlightCount());
            assertEquals(2, stream.inFlightChunkCount());

            // First split packet arrives with only c0.
            stream.onVoxelResponse(
                    new MapPayloads.VoxelResponse(
                            ow,
                            reqId,
                            List.of(
                                    new MapPayloads.VoxelEntry(
                                            c0, SurfaceData.STATUS_NOT_GENERATED, new byte[0]))));
            assertEquals(1, stream.inFlightCount(), "Split packet must not drop pending request");
            assertEquals(1, stream.inFlightChunkCount(), "c1 must remain tracked as in-flight");
            assertTrue(stream.usedBytes() >= 96, "usedBytes must account for created entry");

            // Second split packet arrives with c1.
            stream.onVoxelResponse(
                    new MapPayloads.VoxelResponse(
                            ow,
                            reqId,
                            List.of(
                                    new MapPayloads.VoxelEntry(
                                            c1, SurfaceData.STATUS_UNAVAILABLE, new byte[0]))));
            assertEquals(0, stream.inFlightCount());
            assertEquals(0, stream.inFlightChunkCount());
            assertTrue(stream.usedBytes() >= 192, "usedBytes must account for both entries");
        } finally {
            stream.close();
        }
    }

    /**
     * A server answers a request once all of it is done, and may send as little as one chunk a
     * second: the second of two requests of 16 chunks then takes half a minute, and is awaited.
     */
    @Test
    void requestsAreAwaitedAsLongAsTheSlowestServerTakesToAnswerThem() {
        Map3DStream stream = new Map3DStream();
        try {
            long second = 1_000_000_000L;
            long[] first = new long[16];
            long[] next = new long[16];
            List<MapPayloads.VoxelEntry> answer = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                first[i] = ChunkPos.pack(i, 0);
                next[i] = ChunkPos.pack(i, 1);
                answer.add(
                        new MapPayloads.VoxelEntry(
                                first[i], SurfaceData.STATUS_NOT_GENERATED, new byte[0]));
            }
            int firstId = stream.registerInFlight(OVERWORLD, first, 0L);
            stream.registerInFlight(OVERWORLD, next, 0L);
            stream.tick(16 * second);
            stream.onVoxelResponse(new MapPayloads.VoxelResponse(OW, firstId, answer));
            stream.tick(31 * second);
            assertEquals(1, stream.inFlightCount(), "The second request is still awaited");
            stream.tick(60 * second);
            assertEquals(0, stream.inFlightCount(), "A request never answered is given up");
        } finally {
            stream.close();
        }
    }

    @Test
    void unsolicitedVoxelResponsesAreIgnored() {
        Map3DStream stream = new Map3DStream();
        try {
            long c0 = ChunkPos.pack(0, 0);
            long c1 = ChunkPos.pack(1, 0);
            stream.onVoxelResponse(response(OW, 7, notGenerated(c0)));
            assertEquals(0, stream.cachedChunkCount(), "Nothing was requested");

            int reqId = stream.registerInFlight(OVERWORLD, new long[] {c0}, System.nanoTime());
            stream.onVoxelResponse(
                    response(Identifier.parse("minecraft:the_nether"), reqId, notGenerated(c0)));
            stream.onVoxelResponse(response(OW, reqId, notGenerated(c1)));
            assertEquals(0, stream.cachedChunkCount(), "Wrong dimension or chunk never asked for");
            assertEquals(1, stream.inFlightCount());

            stream.onVoxelResponse(response(OW, reqId, notGenerated(c0), notGenerated(c1)));
            assertEquals(1, stream.cachedChunkCount(), "Only the requested chunk is taken");
            assertEquals(0, stream.inFlightCount());

            long used = stream.usedBytes();
            stream.onVoxelResponse(response(OW, reqId, notGenerated(c1)));
            assertEquals(1, stream.cachedChunkCount(), "A finished request takes nothing more");
            assertEquals(used, stream.usedBytes());
        } finally {
            stream.close();
        }
    }

    @Test
    void chunksTheServerCouldNotAnswerAreAskedForAgain() throws Exception {
        Map3DStream stream = new Map3DStream();
        try {
            long changed = ChunkPos.pack(0, 0);
            long unexplored = ChunkPos.pack(1, 0);
            int first =
                    stream.registerInFlight(
                            OVERWORLD, new long[] {changed, unexplored}, System.nanoTime());
            stream.onVoxelResponse(
                    response(
                            OW,
                            first,
                            present(changed, singleBlock().encodeDeflated()),
                            notGenerated(unexplored)));
            awaitTrue(
                    () -> {
                        stream.prepareFrame(OVERWORLD, 0, 1, 0, 0, 1.0, 0.5, false, NO_SOURCE);
                        return stream.stateAt(OVERWORLD, 0, 0, 0) == 1;
                    });

            // The first chunk changes out of view, and the server cannot read it just now.
            stream.markStale(OVERWORLD, 0, 0);
            int second = stream.registerInFlight(OVERWORLD, new long[] {changed}, 0L);
            stream.onVoxelResponse(
                    response(
                            OW,
                            second,
                            new MapPayloads.VoxelEntry(
                                    changed, SurfaceData.STATUS_UNAVAILABLE, new byte[0])));
            stream.prepareFrame(OVERWORLD, 8, 8, 8, 8, 8.5, 8.5, false, NO_SOURCE);
            stream.prepareFrame(OVERWORLD, 8, 8, 8, 8, 8.5, 8.5, false, NO_SOURCE);
            stream.prepareFrame(OVERWORLD, 0, 1, 0, 0, 1.0, 0.5, true, NO_SOURCE);
            assertEquals(0, stream.pendingVisibleCount(), "Neither is asked for yet");

            // Reopening the map asks again; awaited already, so nothing is sent outside a game.
            stream.forgetBackoffs();
            stream.registerInFlight(OVERWORLD, new long[] {changed, unexplored}, System.nanoTime());
            stream.prepareFrame(OVERWORLD, 0, 1, 0, 0, 1.0, 0.5, true, NO_SOURCE);
            assertEquals(2, stream.pendingVisibleCount(), "Each chunk counts once");
        } finally {
            stream.close();
        }
    }

    @Test
    void failingDecodesAndMeshBuildsDoNotLeaveChunksBusy() throws Exception {
        Map3DStream stream = new Map3DStream();
        try {
            // A mod's block that throws whenever it is meshed.
            stream.setAppearance(
                    new CubeAppearance() {
                        @Override
                        public VoxelMeshBuilder.Quad[] quads(int stateId) {
                            throw new IllegalStateException("broken block model");
                        }
                    });
            long c0 = ChunkPos.pack(0, 0);
            long c1 = ChunkPos.pack(1, 0);
            int reqId = stream.registerInFlight(OVERWORLD, new long[] {c0, c1}, System.nanoTime());
            stream.onVoxelResponse(
                    response(
                            OW,
                            reqId,
                            present(c0, singleBlock().encodeDeflated()),
                            present(c1, new byte[] {1, 2, 3})));

            awaitTrue(
                    () -> {
                        stream.prepareFrame(OVERWORLD, 0, 1, 0, 0, 1.0, 0.5, false, NO_SOURCE);
                        return stream.isSettled();
                    });
            assertEquals(1, stream.stateAt(OVERWORLD, 0, 0, 0), "c0's voxels were applied");
            assertEquals(-1, stream.stateAt(OVERWORLD, 16, 0, 0), "c1 could not be decoded");
            assertEquals(0, stream.meshesBuilt());
            assertFalse(stream.hasMesh(OVERWORLD, 0, 0));
        } finally {
            stream.close();
        }
    }

    @Test
    void closedViewTrimsTheCacheToItsBudget() throws Exception {
        Map3DStream stream = new Map3DStream();
        try {
            stream.setMaxBytes(0); // the smallest budget (8 MiB)
            byte[] heavy = heavyChunk().encodeDeflated();

            // 20 drawn chunks of about half a MiB each may exceed the budget while visible...
            receive(stream, 0, 4, heavy);
            awaitTrue(
                    () -> {
                        stream.prepareFrame(OVERWORLD, 0, 4, 0, 3, 2.5, 2.0, false, NO_SOURCE);
                        return countWithVoxels(stream, 0, 4) == 20;
                    });
            assertTrue(stream.usedBytes() > stream.maxBytes(), "Visible chunks stay resident");

            // ...but once the view is closed they are trimmed back to it.
            long closed = System.nanoTime() + 2_000_000_000L;
            stream.tick(closed);
            assertTrue(stream.usedBytes() <= stream.maxBytes());

            // Chunks arriving while it is closed are applied and trimmed too.
            receive(stream, 5, 9, heavy);
            awaitTrue(
                    () -> {
                        stream.tick(closed);
                        return stream.isSettled();
                    });
            assertTrue(stream.usedBytes() <= stream.maxBytes());
            assertTrue(countWithVoxels(stream, 5, 9) > 0, "Newer chunks are kept first");
        } finally {
            stream.close();
        }
    }

    @Test
    void chunksInViewThatFillTheBudgetKeepMoreFromBeingFetched() throws Exception {
        Map3DStream stream = new Map3DStream();
        try {
            stream.setMaxBytes(0); // the smallest budget (8 MiB)
            byte[] heavy = heavyChunk().encodeDeflated();
            receive(stream, 0, 4, heavy);
            awaitTrue(
                    () -> {
                        stream.prepareFrame(OVERWORLD, 0, 4, 0, 3, 2.5, 2.0, false, NO_SOURCE);
                        return countWithVoxels(stream, 0, 4) == 20;
                    });
            assertTrue(stream.usedBytes() > stream.maxBytes());
            assertFalse(stream.leftOut());

            // Widening the view asks for nothing more (a request would fail outside a game).
            stream.prepareFrame(OVERWORLD, 0, 9, 0, 3, 2.5, 2.0, true, NO_SOURCE);
            assertTrue(stream.leftOut(), "The chunks left out are reported");
            assertEquals(0, stream.pendingVisibleCount(), "Nothing is waiting to load");
            assertEquals(0, countWithVoxels(stream, 5, 9));
        } finally {
            stream.close();
        }
    }

    @Test
    void pathologicalChunksStopAtTheQuadCap() {
        // A 3D checkerboard shows all six faces of every block: 12,288 quads per section.
        int perSection = 2048 * 6;
        int sections = VoxelMeshBuilder.MAX_QUADS / perSection + 1;
        int[] states = new int[VoxelChunkData.SECTION_BLOCKS];
        for (int i = 0; i < states.length; i++) {
            states[i] = ((i + (i >> 4) + (i >> 8)) & 1) == 0 ? 1 : 0;
        }
        VoxelChunkData.Section[] all = new VoxelChunkData.Section[sections];
        for (int s = 0; s < sections; s++) all[s] = VoxelChunkData.packSection(s, states, null);
        CubeAppearance look = new CubeAppearance();

        VoxelChunkData tooLarge = new VoxelChunkData(0, sections, all);
        assertSame(
                VoxelMeshBuilder.BuiltMesh.TOO_LARGE,
                VoxelMeshBuilder.build(tooLarge, null, 0, 0, look));

        VoxelChunkData fits = new VoxelChunkData(0, sections - 1, Arrays.copyOf(all, sections - 1));
        VoxelMeshBuilder.BuiltMesh mesh = VoxelMeshBuilder.build(fits, null, 0, 0, look);
        assertEquals((sections - 1) * perSection, mesh.quadCount());
    }

    @Test
    void editedChunksRebuildOnceQuietAndAtMostEveryFewSeconds() {
        long s = 1_000_000_000L;
        // Still being edited (last edit 0.2 s ago, stale for half a second): wait.
        assertFalse(Map3DStream.staleDue(10 * s, 10 * s - s / 2, 10 * s - s / 5, 0L));
        // The first change in a while shows within a second even if edits go on.
        assertTrue(Map3DStream.staleDue(10 * s, 9 * s, 10 * s - s / 5, 0L));
        // Rebuilt 4 s ago and still changing: wait for the longer interval...
        assertFalse(Map3DStream.staleDue(10 * s, 8 * s, 10 * s, 6 * s));
        // ...which a chunk last rebuilt long ago does not have to.
        assertTrue(Map3DStream.staleDue(10 * s, 9 * s, 10 * s, 2 * s));
        // Quiet for a second: rebuild.
        assertTrue(Map3DStream.staleDue(10 * s, 9 * s, 9 * s, 0L));
        // A redstone clock edits it constantly: rebuild once it has been stale 5 s...
        assertTrue(Map3DStream.staleDue(10 * s, 5 * s, 10 * s, 0L));
        // ...but never within 3 s of the previous rebuild.
        assertFalse(Map3DStream.staleDue(10 * s, 5 * s, 9 * s, 8 * s));
        assertTrue(Map3DStream.staleDue(12 * s, 5 * s, 10 * s, 8 * s));
    }

    private static MapPayloads.VoxelResponse response(
            Identifier dimension, int requestId, MapPayloads.VoxelEntry... entries) {
        return new MapPayloads.VoxelResponse(dimension, requestId, List.of(entries));
    }

    private static MapPayloads.VoxelEntry notGenerated(long chunk) {
        return new MapPayloads.VoxelEntry(chunk, SurfaceData.STATUS_NOT_GENERATED, new byte[0]);
    }

    private static MapPayloads.VoxelEntry present(long chunk, byte[] compressed) {
        return new MapPayloads.VoxelEntry(chunk, SurfaceData.STATUS_PRESENT, compressed);
    }

    /** Requests and answers chunks x = minX..maxX, z = 0..3 with the same voxels. */
    private static void receive(Map3DStream stream, int minX, int maxX, byte[] compressed) {
        List<MapPayloads.VoxelEntry> entries = new ArrayList<>();
        for (int z = 0; z <= 3; z++) {
            for (int x = minX; x <= maxX; x++)
                entries.add(present(ChunkPos.pack(x, z), compressed));
        }
        long[] chunks = entries.stream().mapToLong(MapPayloads.VoxelEntry::chunkPos).toArray();
        int reqId = stream.registerInFlight(OVERWORLD, chunks, System.nanoTime());
        stream.onVoxelResponse(new MapPayloads.VoxelResponse(OW, reqId, entries));
    }

    private static int countWithVoxels(Map3DStream stream, int minX, int maxX) {
        int count = 0;
        for (int z = 0; z <= 3; z++) {
            for (int x = minX; x <= maxX; x++) {
                if (stream.stateAt(OVERWORLD, x << 4, 0, z << 4) >= 0) count++;
            }
        }
        return count;
    }

    /** One block (state 1) at the chunk's origin. */
    private static VoxelChunkData singleBlock() {
        int[] states = new int[VoxelChunkData.SECTION_BLOCKS];
        states[0] = 1;
        return new VoxelChunkData(
                0, 1, new VoxelChunkData.Section[] {VoxelChunkData.packSection(0, states, null)});
    }

    /** 24 sections of 4096 different states: about half a MiB in memory. */
    private static VoxelChunkData heavyChunk() {
        int[] states = new int[VoxelChunkData.SECTION_BLOCKS];
        for (int i = 0; i < states.length; i++) states[i] = i + 1;
        VoxelChunkData.Section[] sections = new VoxelChunkData.Section[24];
        for (int s = 0; s < sections.length; s++) {
            sections[s] = VoxelChunkData.packSection(s, states, null);
        }
        return new VoxelChunkData(0, sections.length, sections);
    }

    private static void awaitTrue(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "Timed out");
            Thread.sleep(5);
        }
    }

    /** Every non-air state is a full cube whose faces hide against any non-air neighbor. */
    private static class CubeAppearance implements VoxelMeshBuilder.Appearance {
        private static final float[] UV = {0, 0, 0, 1, 1, 1, 1, 0};
        private static final VoxelMeshBuilder.Quad[] CUBE = {
            quad(new float[] {0, 0, 1, 0, 0, 0, 1, 0, 0, 1, 0, 1}, VoxelMeshBuilder.DOWN),
            quad(new float[] {0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0}, VoxelMeshBuilder.UP),
            quad(new float[] {1, 1, 0, 1, 0, 0, 0, 0, 0, 0, 1, 0}, VoxelMeshBuilder.NORTH),
            quad(new float[] {0, 1, 1, 0, 0, 1, 1, 0, 1, 1, 1, 1}, VoxelMeshBuilder.SOUTH),
            quad(new float[] {0, 1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1}, VoxelMeshBuilder.WEST),
            quad(new float[] {1, 1, 1, 1, 0, 1, 1, 0, 0, 1, 1, 0}, VoxelMeshBuilder.EAST)
        };

        private static VoxelMeshBuilder.Quad quad(float[] pos, int face) {
            return new VoxelMeshBuilder.Quad(pos, UV, -1, true, face, face);
        }

        @Override
        public VoxelMeshBuilder.Quad[] quads(int stateId) {
            return stateId <= 0 ? VoxelMeshBuilder.NO_QUADS : CUBE;
        }

        @Override
        public VoxelMeshBuilder.Fluid fluid(int stateId) {
            return null;
        }

        @Override
        public boolean faceVisible(int stateId, int neighborId, int face) {
            return neighborId <= 0;
        }

        @Override
        public int tint(int stateId, int tintIndex, int biomeId, int x, int y, int z) {
            return -1;
        }

        @Override
        public float[] faceUv(int stateId, int face) {
            return null;
        }

        @Override
        public int faceTintIndex(int stateId, int face) {
            return -1;
        }

        @Override
        public float[] plainUv() {
            return UV;
        }
    }
}
