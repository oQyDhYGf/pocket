package io.github.oqydhygf.pocket.client.gametest;

import io.github.oqydhygf.pocket.map.MapPayloads;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/** What game tests observe or switch through their mixins, so the mod itself needs no hooks. */
public final class TestProbe {
    /** Chunk NBT tags the server parsed from storage. */
    public static final AtomicLong storageReads = new AtomicLong();

    /** Region files vanilla opened (absolute and normalized), in order. */
    public static final List<Path> regionFileOpens = new CopyOnWriteArrayList<>();

    /** Surface answers the client received, in order. */
    public static final List<MapPayloads.SurfaceResponse> responses = new CopyOnWriteArrayList<>();

    /** Makes the client behave as on a server without this mod. */
    public static volatile boolean vanillaServer;

    /** Makes the 3D view stream every chunk from the server, even those the client has loaded. */
    public static volatile boolean noLocalBuilds;

    /** Off treats the singleplayer host like a LAN guest, who is no operator. */
    public static volatile boolean hostIsOperator = true;

    private TestProbe() {}
}
