package io.github.oqydhygf.pocket.visualization;

import java.util.Iterator;
import java.util.NoSuchElementException;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.phys.AABB;

/**
 * Padding used by EntitySectionStorage before converting an entity query to section coordinates.
 */
public final class ExpandedSearchBounds {
    private ExpandedSearchBounds() {}

    public static AABB of(AABB query) {
        double horizontal = EntitySectionStorage.CHONKY_ENTITY_SEARCH_GRACE;
        double below = EntitySectionStorage.MAX_NON_CHONKY_ENTITY_SIZE;
        return new AABB(
                query.minX - horizontal,
                query.minY - below,
                query.minZ - horizontal,
                query.maxX + horizontal,
                query.maxY,
                query.maxZ + horizontal);
    }

    /** Full 16-block sections covered by expanded bounds, including vanilla's maximum section. */
    public static Iterable<AABB> sections(AABB expanded) {
        return sections(expanded, expanded);
    }

    /**
     * Clip coordinates before enumeration; no list proportional to the query volume is allocated.
     */
    public static Iterable<AABB> sections(AABB expanded, AABB clip) {
        int minX =
                Math.max(
                        SectionPos.posToSectionCoord(expanded.minX),
                        SectionPos.posToSectionCoord(clip.minX));
        int minY =
                Math.max(
                        SectionPos.posToSectionCoord(expanded.minY),
                        SectionPos.posToSectionCoord(clip.minY));
        int minZ =
                Math.max(
                        SectionPos.posToSectionCoord(expanded.minZ),
                        SectionPos.posToSectionCoord(clip.minZ));
        int maxX =
                Math.min(
                        SectionPos.posToSectionCoord(expanded.maxX),
                        SectionPos.posToSectionCoord(clip.maxX));
        int maxY =
                Math.min(
                        SectionPos.posToSectionCoord(expanded.maxY),
                        SectionPos.posToSectionCoord(clip.maxY));
        int maxZ =
                Math.min(
                        SectionPos.posToSectionCoord(expanded.maxZ),
                        SectionPos.posToSectionCoord(clip.maxZ));
        return () ->
                new Iterator<>() {
                    int x = minX, y = minY, z = minZ;
                    boolean complete = minX > maxX || minY > maxY || minZ > maxZ;

                    public boolean hasNext() {
                        return !complete;
                    }

                    public AABB next() {
                        if (complete) throw new NoSuchElementException();
                        int blockX = SectionPos.sectionToBlockCoord(x);
                        int blockY = SectionPos.sectionToBlockCoord(y);
                        int blockZ = SectionPos.sectionToBlockCoord(z);
                        AABB box =
                                new AABB(
                                        blockX,
                                        blockY,
                                        blockZ,
                                        blockX + 16,
                                        blockY + 16,
                                        blockZ + 16);
                        if (z < maxZ) z++;
                        else {
                            z = minZ;
                            if (y < maxY) y++;
                            else {
                                y = minY;
                                if (x < maxX) x++;
                                else complete = true;
                            }
                        }
                        return box;
                    }
                };
    }
}
