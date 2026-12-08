package io.github.oqydhygf.pocket.client.render;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.LineGizmo;
import net.minecraft.gizmos.PointGizmo;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class PreparedGizmoTest {
    @Test
    void exposureBatchPreservesSampleOrderStylesAndAlphaInNativeAndFallbackPaths() {
        var a = new Vec3(1, 2, 3);
        var b = new Vec3(4, 5, 6);
        var label =
                new TextGizmo(
                        b,
                        "Exposure",
                        TextGizmo.Style.forColorAndCentered(0x80123456).withScale(0.4F));
        var batch =
                new ExposureGizmo(
                        Vec3.ZERO,
                        List.of(
                                new ExplosionExposure.Sample(a, true),
                                new ExplosionExposure.Sample(b, false)),
                        0xFF123456,
                        0x80123456,
                        2.5F,
                        4.5F,
                        label);
        var expected = new Calls();
        for (var original :
                List.of(
                        new LineGizmo(Vec3.ZERO, a, 0xFF123456, 2.5F),
                        new PointGizmo(a, 0xFF123456, 4.5F),
                        new LineGizmo(Vec3.ZERO, b, 0x80123456, 2.5F),
                        new PointGizmo(b, 0x80123456, 4.5F),
                        label)) original.emit(expected, 0.5F);
        var fallback = new Calls();
        var prepared = new PreparedGizmo(List.of(batch));
        prepared.emit(fallback, 0.5F);
        assertEquals(expected.calls, fallback.calls);
        var sink = new Probe();
        prepared.emit(sink, 0.5F);
        assertEquals(2, sink.data.translucent().lines().size());
        assertEquals(2, sink.data.translucent().points().size());
        assertEquals(1, sink.data.translucent().texts().size());
        assertEquals(127, sink.data.translucent().lines().getFirst().color() >>> 24);
        assertEquals(64, sink.data.translucent().points().getLast().color() >>> 24);
        assertEquals(
                label.style().scale(), sink.data.translucent().texts().getFirst().style().scale());
    }

    @Test
    void historyBatchPreservesEveryDuplicateAndFiltersOnlyByHistoricalDistance() {
        var box = new HistoryGizmo.Box(new AABB(0, 0, 0, 1, 1, 1));
        var distant = new HistoryGizmo.Box(new AABB(100, 0, 0, 101, 1, 1));
        var batch =
                new HistoryGizmo(List.of(box, box, box, distant), Vec3.ZERO, 25, 0x80123456, 2.5F);
        var sink = new Probe();
        batch.emit(sink, 0.5F);
        assertEquals(3, sink.received.size());
        for (var data : sink.received) {
            assertEquals(12, data.translucent().lines().size());
            assertEquals(64, data.translucent().lines().getFirst().color() >>> 24);
            assertEquals(2.5F, data.translucent().lines().getFirst().width());
            assertSame(sink.received.getFirst(), data);
        }
        var fallback = new Calls();
        batch.emit(fallback, 0.5F);
        assertEquals(36, fallback.calls.size());
    }

    @Test
    void stationaryHistoryDrawsEveryOutlineButItsFacesOnlyOnce() {
        var still = new HistoryGizmo.Box(new AABB(0, 0, 0, 1, 1, 1));
        var moved = new HistoryGizmo.Box(new AABB(1, 0, 0, 2, 1, 1));
        var batch =
                new HistoryGizmo(
                        List.of(still, still, still, moved),
                        Vec3.ZERO,
                        25,
                        0xFF123456,
                        2,
                        0x30123456);
        var sink = new Probe();
        batch.emit(sink, 1);
        assertEquals(4, sink.received.size());
        assertEquals(
                List.of(6, 0, 0, 6),
                sink.received.stream().map(data -> data.translucent().quads().size()).toList());
        assertTrue(sink.received.stream().allMatch(data -> data.opaque().lines().size() == 12));
    }

    @Test
    void nativeBuffersAreReusedWhileFallbackPreservesCommandOrderAndAlpha() {
        var from = new Vec3(1, 2, 3);
        var to = new Vec3(-2, 0, 4);
        var originals =
                List.of(
                        new LineGizmo(from, to, 0xFFABCDEF, 3.25F),
                        new PointGizmo(to, 0x80123456, 4.5F));
        var prepared = new PreparedGizmo(originals);
        var nativeSink = new Probe();
        prepared.emit(nativeSink, 1);
        var data = nativeSink.data;
        prepared.emit(nativeSink, 1);
        assertSame(data, nativeSink.data);
        assertEquals(1, data.opaque().lines().size());
        assertEquals(1, data.translucent().points().size());
        prepared.emit(nativeSink, 0.5F);
        assertEquals(0, nativeSink.data.opaque().lines().size());
        assertEquals(127, nativeSink.data.translucent().lines().getFirst().color() >>> 24);
        assertEquals(64, nativeSink.data.translucent().points().getFirst().color() >>> 24);
        var fallback = new Calls();
        prepared.emit(fallback, 0.5F);
        var expected = new Calls();
        for (var original : originals) original.emit(expected, 0.5F);
        assertEquals(expected.calls, fallback.calls);
        prepared.emit(nativeSink, 1);
        assertSame(data, nativeSink.data);
    }

    private static final class Probe extends Calls implements PreparedGizmo.Sink {
        PreparedGizmo.Data data;
        final List<PreparedGizmo.Data> received = new ArrayList<>();

        @Override
        public void pocket$appendPrepared(PreparedGizmo.Data data) {
            this.data = data;
            received.add(data);
        }
    }

    private static class Calls implements GizmoPrimitives {
        final List<Object> calls = new ArrayList<>();

        @Override
        public void addLine(Vec3 from, Vec3 to, int color, float width) {
            calls.add(new LineGizmo(from, to, color, width));
        }

        @Override
        public void addPoint(Vec3 position, int color, float size) {
            calls.add(new PointGizmo(position, color, size));
        }

        @Override
        public void addText(Vec3 position, String text, TextGizmo.Style style) {
            calls.add(new TextGizmo(position, text, style));
        }

        @Override
        public void addTriangleFan(Vec3[] vertices, int color) {
            fail("Unexpected fan");
        }

        @Override
        public void addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int color) {
            fail("Unexpected quad");
        }
    }
}
