package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

final class MapTileTexturesTest {
    private static final long MIB = 1024L * 1024L;

    @Test
    void capacityFollowsTheCacheSizeSplitBetweenCloseAndCoarseLevels() {
        MapTileTextures textures = new MapTileTextures();
        // By default, as the default 64 MiB cache: 40 close-up textures and 24 coarser ones.
        assertEquals(40, textures.capacity(0));
        assertEquals(24, textures.capacity(3));
        assertEquals(64, textures.capacity());
        // One texture (1 MiB) per MiB of cache, with no cap on big caches...
        textures.setTargetBudgetBytes(512 * MIB);
        assertEquals(320, textures.capacity(0));
        assertEquals(192, textures.capacity(1));
        assertEquals(192, textures.capacity(5), "every coarser level shares one pool");
        // ...and at least a few of each on small ones.
        textures.setTargetBudgetBytes(4 * MIB);
        assertEquals(8, textures.capacity(0));
        assertEquals(8, textures.capacity(2));
        textures.setTargetBudgetBytes(32 * MIB);
        assertEquals(20, textures.capacity(0));
        assertEquals(12, textures.capacity(1));
    }
}
