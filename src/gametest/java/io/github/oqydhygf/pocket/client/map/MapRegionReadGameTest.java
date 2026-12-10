package io.github.oqydhygf.pocket.client.map;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.client.gametest.TestProbe;
import io.github.oqydhygf.pocket.client.gametest.mixin.IOWorkerStorageAccessor;
import io.github.oqydhygf.pocket.map.MapRegions;
import io.github.oqydhygf.pocket.map.MapStorageAccess;
import io.github.oqydhygf.pocket.mixin.SimpleRegionStorageAccessor;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;

/**
 * Map reads of a region saved before the server started, which vanilla has not opened: they come
 * straight from the file, never through vanilla's region cache, and stop as soon as vanilla opens
 * the region itself, so they never read a header vanilla has since rewritten.
 */
@SuppressWarnings("UnstableApiUsage")
public final class MapRegionReadGameTest implements FabricClientGameTest {
    private static final int CHUNK_X = 40; // In region r.1.0.mca, far from spawn.
    private static final ChunkPos CHUNK = new ChunkPos(CHUNK_X, 0);
    private static final BlockPos MARK = new BlockPos(CHUNK_X * 16 + 8, 10, 8);

    @Override
    public void runTest(ClientGameTestContext context) {
        TestWorldSave save;
        try (TestSingleplayerContext game = createWorld(context)) {
            game.getServer()
                    .runOnServer(
                            server -> {
                                ServerLevel level = server.overworld();
                                level.getChunk(CHUNK_X, 0);
                                level.setBlock(MARK, Blocks.DIAMOND_BLOCK.defaultBlockState(), 2);
                            });
            save = game.getWorldSave();
        }

        // Reopened, the server has no region file open: the map reads r.1.0.mca itself.
        TestProbe.regionFileOpens.clear();
        try (TestSingleplayerContext game = save.open()) {
            game.getConnection().waitForChunksDownload();
            IOWorker worker =
                    game.getServer()
                            .computeOnServer(
                                    server ->
                                            ((SimpleRegionStorageAccessor)
                                                            (Object)
                                                                    server.overworld()
                                                                            .getChunkSource()
                                                                            .chunkMap)
                                                    .pocket$worker());
            MapStorageAccess storage = (MapStorageAccess) (Object) worker;
            Path regionFile =
                    storage.pocket$regionFolder().resolve("r.1.0.mca").toAbsolutePath().normalize();
            check(Files.isRegularFile(regionFile), "Precondition: chunk (40, 0) saved");
            check(
                    !TestProbe.regionFileOpens.contains(regionFile),
                    "Precondition: vanilla has not opened r.1.0.mca since the world was reopened");

            MapStorageAccess.RawChunk stored =
                    storage.pocket$readChunkBackground(CHUNK, null).join();
            check(stored.present() && stored.diskStream() != null, "The saved chunk must be read");
            CompoundTag tag = parse(stored);
            check(
                    tag.getIntOr("xPos", 0) == CHUNK_X && tag.getIntOr("zPos", -1) == 0,
                    "The map must read chunk (40, 0) itself, got " + tag.keySet());
            check(
                    !TestProbe.regionFileOpens.contains(regionFile),
                    "Map reads must not open region files through vanilla's region cache");
            check(readOnlyRegionOpen(worker), "The region stays open for the next map read");

            MapStorageAccess.RawChunk same =
                    storage.pocket$readChunkBackground(CHUNK, s -> s == stored.stamp()).join();
            check(
                    same.isStampOnly() && same.stamp() == stored.stamp(),
                    "An unchanged chunk must be answered from its header stamp alone");
            long[][] headers =
                    storage.pocket$readRegionStampsBackground(new long[] {ChunkPos.pack(1, 0)})
                            .join();
            int local = CHUNK.getRegionLocalX() + CHUNK.getRegionLocalZ() * 32;
            check(
                    headers[0] != null
                            && headers[0].length == MapRegions.CHUNKS
                            && headers[0][local] == stored.stamp(),
                    "The region's header must give the chunk the stamp its read gave");

            // Vanilla loads, changes and saves the chunk: opening the region must first close the
            // map's copy, whose header would otherwise go stale once vanilla closes it again.
            game.getServer()
                    .runOnServer(
                            server -> {
                                ServerLevel level = server.overworld();
                                level.getChunk(CHUNK_X, 0);
                                level.setBlock(MARK, Blocks.GOLD_BLOCK.defaultBlockState(), 2);
                                server.saveEverything(false, true, true);
                                level.getChunkSource().chunkMap.synchronize(true).join();
                            });
            check(
                    TestProbe.regionFileOpens.contains(regionFile),
                    "Precondition: vanilla opened r.1.0.mca to load and save chunk (40, 0)");
            check(
                    !readOnlyRegionOpen(worker),
                    "Vanilla opening a region must close the map's read-only copy of it");
            MapStorageAccess.RawChunk resaved =
                    storage.pocket$readChunkBackground(CHUNK, null).join();
            check(
                    resaved.present() && resaved.stamp() != stored.stamp(),
                    "A chunk saved again must be read with its new stamp");
            parse(resaved);
        }
    }

    private static CompoundTag parse(MapStorageAccess.RawChunk raw) {
        if (raw.diskStream() == null) throw new AssertionError("Expected a chunk read from disk");
        try (DataInputStream in = raw.diskStream()) {
            return NbtIo.read(in);
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
    }

    /**
     * Whether the storage keeps a region file open for map reads. The field is the mod's own (added
     * by its mixin), so it is looked up by name; its last write happened before the read or save
     * the caller already waited for.
     */
    private static boolean readOnlyRegionOpen(IOWorker worker) {
        RegionFileStorage regions =
                ((IOWorkerStorageAccessor) (Object) worker).pocketTest$storage();
        try {
            Field field = RegionFileStorage.class.getDeclaredField("pocket$readOnly");
            field.setAccessible(true);
            return field.get(regions) != null;
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError(exception);
        }
    }
}
