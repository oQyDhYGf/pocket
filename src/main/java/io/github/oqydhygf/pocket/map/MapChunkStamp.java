package io.github.oqydhygf.pocket.map;

/**
 * Per-{@code LevelChunk} map modification stamp, implemented by {@code LevelChunkMapStampMixin}.
 *
 * <p>Block and biome changes only clear the stamp (a single field write; biomes through {@code
 * ChunkAccessMapStampMixin}). The map server lazily assigns a fresh monotonic live stamp the next
 * time it serves the chunk, so the stamp stays stable for as long as the in-memory chunk is
 * unchanged.
 */
public interface MapChunkStamp {
    long pocket$mapStamp();

    void pocket$setMapStamp(long stamp);
}
