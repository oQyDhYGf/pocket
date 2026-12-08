package io.github.oqydhygf.pocket.visualization;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.AABB;

/** One shared frame budget for nearby section outlines, including overlapping search boxes. */
public final class SectionMarkers {
    public static final int MAX_MARKERS = 1024;
    public static final int MAX_VISITS = 4096;
    public static final int DISTANCE = 64;
    private final Set<Long> drawn = new HashSet<>();
    private AABB clip;
    private Predicate<AABB> visible;
    private int visits;

    public void reset(AABB clip, Predicate<AABB> visible) {
        this.clip = clip;
        this.visible = visible;
        visits = 0;
        drawn.clear();
    }

    public void emit(AABB expanded, Consumer<AABB> draw) {
        if (clip == null) return;
        var sections = ExpandedSearchBounds.sections(expanded, clip).iterator();
        while (visits < MAX_VISITS && drawn.size() < MAX_MARKERS && sections.hasNext()) {
            AABB section = sections.next();
            visits++;
            long key =
                    SectionPos.asLong(
                            (int) section.minX >> 4,
                            (int) section.minY >> 4,
                            (int) section.minZ >> 4);
            if (!drawn.contains(key) && visible.test(section)) {
                drawn.add(key);
                draw.accept(section);
            }
        }
    }
}
