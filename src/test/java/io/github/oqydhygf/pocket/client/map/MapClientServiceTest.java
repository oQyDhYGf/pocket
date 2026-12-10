package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.map.MapPayloads;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.BitSet;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MapClientServiceTest {
    private static final String OVERWORLD = "minecraft:overworld";

    @TempDir Path tempDir;

    @Test
    void answersApplyOnlyToTheAwaitedRequestsChunksAndDimension() throws IOException {
        Path root = tempDir.resolve("maps");
        MapClientService map =
                new MapClientService(
                        root,
                        new PocketSettings(
                                new ConfigStore(tempDir.resolve("settings.json"), ignored -> {})));
        try (MapTileStore store =
                new MapTileStore(root, "test-world", 4L * 1024 * 1024, ignored -> {})) {
            map.useStoreForTest(store);
            long c0 = ChunkPos.pack(0, 0);
            long c2 = ChunkPos.pack(2, 0);
            Identifier other = Identifier.parse("example:elsewhere");

            map.onSurfaceResponse(notGenerated(other, 5, 0));
            assertFalse(map.reportedNotGenerated(OVERWORLD, 0, 0), "Nothing was requested");

            int reqId = map.track(OVERWORLD, new long[] {c0, c2}, true);
            assertTrue(map.filling());
            // The answer names another dimension; the request decides where it applies.
            map.onSurfaceResponse(notGenerated(other, reqId, 0));
            assertEquals(0, map.inFlightCount());
            assertTrue(map.reportedNotGenerated(OVERWORLD, 0, 0));
            assertFalse(map.reportedNotGenerated("example:elsewhere", 0, 0));
            assertFalse(map.reportedNotGenerated(OVERWORLD, 2, 0), "Not answered");
            assertFalse(
                    store.knownDimensions().contains(OVERWORLD),
                    "Chunks that are not generated are not saved");

            map.onSurfaceResponse(notGenerated(other, reqId, 1));
            assertFalse(
                    map.reportedNotGenerated(OVERWORLD, 2, 0),
                    "An answered request takes nothing more");
        } finally {
            map.close();
        }
    }

    @Test
    void forgettingChunksDeletesThemFromTheTopAndTheCaverns() {
        Path root = tempDir.resolve("maps");
        MapClientService map =
                new MapClientService(
                        root,
                        new PocketSettings(
                                new ConfigStore(tempDir.resolve("settings.json"), ignored -> {})));
        String nether = "minecraft:the_nether";
        String caves = MapTileStore.cavesKey(nether);
        try (MapTileStore store =
                new MapTileStore(root, "test-world", 4L * 1024 * 1024, ignored -> {})) {
            map.useStoreForTest(store);
            byte[] colors = new byte[SurfaceData.COLUMNS];
            java.util.Arrays.fill(colors, (byte) 5);
            short[] heights = new short[SurfaceData.COLUMNS];
            java.util.Arrays.fill(heights, (short) 64);
            for (String key : new String[] {nether, caves, OVERWORLD}) {
                store.putChunk(key, 1, 2, colors, 0, heights, 0, null, null, 0, null, 1L);
            }
            store.flush();
            int idx = io.github.oqydhygf.pocket.map.MapTile.localIndex(1, 2);

            assertTrue(
                    map.forgetChunks(
                            nether, it.unimi.dsi.fastutil.longs.LongList.of(ChunkPos.pack(1, 2))));
            store.flush();
            for (String key : new String[] {nether, caves}) {
                assertNotEquals(
                        SurfaceData.STATUS_PRESENT,
                        store.getLoadedTile(key, 0, 0).status(idx),
                        key + " forgot it");
            }
            assertEquals(
                    SurfaceData.STATUS_PRESENT,
                    store.getLoadedTile(OVERWORLD, 0, 0).status(idx),
                    "Another dimension keeps it");

            map.forgetChunks(
                    OVERWORLD, it.unimi.dsi.fastutil.longs.LongList.of(ChunkPos.pack(1, 2)));
            assertFalse(
                    store.knownDimensions().contains(MapTileStore.cavesKey(OVERWORLD)),
                    "No caverns map is made for a dimension without one");
        } finally {
            map.close();
        }
    }

    /** An answer reporting the request's chunks at {@code indices} as not generated. */
    private static MapPayloads.SurfaceResponse notGenerated(
            Identifier dimension, int requestId, int... indices) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(raw)) {
            out.writeInt(indices.length);
            for (int index : indices) {
                out.writeShort(index);
                out.writeByte(SurfaceData.STATUS_NOT_GENERATED);
            }
        }
        return new MapPayloads.SurfaceResponse(
                dimension,
                requestId,
                2,
                new BitSet(),
                new BitSet(),
                new short[0],
                new long[0],
                SurfaceData.deflate(raw.toByteArray(), raw.size()));
    }
}
