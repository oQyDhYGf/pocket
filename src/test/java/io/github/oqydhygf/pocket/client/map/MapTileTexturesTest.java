package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

final class MapTileTexturesTest {
    private static final long MIB = 1024L * 1024L;

    @Test
    void baseCapFollowsTheCacheSizeBetween16And48Textures() {
        MapTileTextures textures = new MapTileTextures();
        assertEquals(48, textures.capacity());
        textures.setTargetBudgetBytes(4 * MIB);
        assertEquals(16, textures.capacity());
        textures.setTargetBudgetBytes(32 * MIB);
        assertEquals(32, textures.capacity());
        textures.setTargetBudgetBytes(64 * MIB);
        assertEquals(48, textures.capacity());
        textures.setTargetBudgetBytes(512 * MIB);
        assertEquals(48, textures.capacity());
    }
}
