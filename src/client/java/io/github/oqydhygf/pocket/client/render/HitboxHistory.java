package io.github.oqydhygf.pocket.client.render;

import java.util.AbstractList;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.world.phys.AABB;

/** Tick-stamped, immutable past hitboxes with an optional separately supplied current hitbox. */
final class HitboxHistory {
    private record Sample(long tick, HistoryGizmo.Box box) {}

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private HistoryGizmo.Box live;

    void record(long tick, AABB box, int pastTicks) {
        // Paused client updates must not add duplicate positions or consume the history window.
        if (!samples.isEmpty() && samples.getLast().tick() == tick) return;
        HistoryGizmo.Box prepared =
                !samples.isEmpty() && samples.getLast().box().bounds.equals(box)
                        ? samples.getLast().box()
                        : new HistoryGizmo.Box(box);
        samples.addLast(new Sample(tick, prepared));
        trim(tick, pastTicks);
    }

    List<AABB> positions(long tick, int pastTicks) {
        return bounds(boxes(tick, pastTicks));
    }

    List<HistoryGizmo.Box> boxes(long tick, int pastTicks) {
        return boxes(tick, pastTicks, null);
    }

    List<HistoryGizmo.Box> boxes(long tick, int pastTicks, AABB current) {
        trim(tick, pastTicks);
        var past = new ArrayList<HistoryGizmo.Box>(samples.size() + (current == null ? 0 : 1));
        for (Sample sample : samples) if (sample.tick() < tick) past.add(sample.box());
        if (current != null) {
            // Reuse history geometry for stationary entities, including its face deduplication.
            HistoryGizmo.Box latest = samples.isEmpty() ? null : samples.getLast().box();
            if (latest != null && latest.bounds.equals(current)) live = latest;
            else if (live == null || !live.bounds.equals(current))
                live = new HistoryGizmo.Box(current);
            past.add(live);
        }
        return Collections.unmodifiableList(past);
    }

    static List<AABB> bounds(List<HistoryGizmo.Box> boxes) {
        return new AbstractList<>() {
            @Override
            public AABB get(int index) {
                return boxes.get(index).bounds;
            }

            @Override
            public int size() {
                return boxes.size();
            }
        };
    }

    private void trim(long tick, int pastTicks) {
        while (!samples.isEmpty() && tick - samples.getFirst().tick() > pastTicks)
            samples.removeFirst();
    }
}
