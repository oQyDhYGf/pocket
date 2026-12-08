package io.github.oqydhygf.pocket.client.render;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;

/** Immutable native primitives for immutable mod geometry. Original commands remain a fallback. */
public final class PreparedGizmo implements Gizmo {
    public interface Sink {
        void pocket$appendPrepared(Data data);

        default void pocket$reserveLines(int color, int count) {}
    }

    public record Data(
            DrawableGizmoPrimitives.Group opaque, DrawableGizmoPrimitives.Group translucent) {
        public void appendTo(
                DrawableGizmoPrimitives.Group opaqueTarget,
                DrawableGizmoPrimitives.Group translucentTarget) {
            append(opaqueTarget, opaque);
            append(translucentTarget, translucent);
        }

        public boolean isEmpty() {
            return empty(opaque) && empty(translucent);
        }

        private static boolean empty(DrawableGizmoPrimitives.Group group) {
            return group.lines().isEmpty()
                    && group.points().isEmpty()
                    && group.texts().isEmpty()
                    && group.quads().isEmpty()
                    && group.triangleFans().isEmpty();
        }

        private static void append(
                DrawableGizmoPrimitives.Group to, DrawableGizmoPrimitives.Group from) {
            append(to.lines(), from.lines());
            append(to.points(), from.points());
            append(to.texts(), from.texts());
            append(to.quads(), from.quads());
            append(to.triangleFans(), from.triangleFans());
        }

        private static <T> void append(List<T> to, List<T> from) {
            // addAll on immutable lists allocates a temporary array for every append.
            for (int i = 0; i < from.size(); i++) to.add(from.get(i));
        }
    }

    private record Faded(float alpha, Data data) {}

    private final List<Gizmo> originals;
    private final Data data;
    private volatile Faded faded;

    public PreparedGizmo(List<? extends Gizmo> originals) {
        this.originals = List.copyOf(originals);
        data = prepare(1);
    }

    public List<Gizmo> originals() {
        return originals;
    }

    @Override
    public void emit(GizmoPrimitives primitives, float alphaMultiplier) {
        if (!(primitives instanceof Sink sink)) {
            for (Gizmo original : originals) original.emit(primitives, alphaMultiplier);
            return;
        }
        Data emitted = data;
        if (alphaMultiplier != 1) {
            Faded previous = faded;
            if (previous == null || previous.alpha() != alphaMultiplier)
                faded = previous = new Faded(alphaMultiplier, prepare(alphaMultiplier));
            emitted = previous.data();
        }
        sink.pocket$appendPrepared(emitted);
    }

    private Data prepare(float alpha) {
        var capture = new Capture();
        for (Gizmo original : originals) original.emit(capture, alpha);
        return new Data(capture.opaque.freeze(), capture.translucent.freeze());
    }

    private static final class Group {
        final boolean opaque;
        final List<DrawableGizmoPrimitives.Line> lines = new ArrayList<>();
        final List<DrawableGizmoPrimitives.Point> points = new ArrayList<>();
        final List<DrawableGizmoPrimitives.Text> texts = new ArrayList<>();
        final List<DrawableGizmoPrimitives.Quad> quads = new ArrayList<>();
        final List<DrawableGizmoPrimitives.TriangleFan> fans = new ArrayList<>();

        Group(boolean opaque) {
            this.opaque = opaque;
        }

        DrawableGizmoPrimitives.Group freeze() {
            return new DrawableGizmoPrimitives.Group(
                    opaque,
                    List.copyOf(lines),
                    List.copyOf(quads),
                    List.copyOf(fans),
                    List.copyOf(texts),
                    List.copyOf(points));
        }
    }

    private static final class Capture implements GizmoPrimitives {
        final Group opaque = new Group(true), translucent = new Group(false);

        Group group(int color) {
            return ARGB.alpha(color) < 255 ? translucent : opaque;
        }

        @Override
        public void addLine(Vec3 start, Vec3 end, int color, float width) {
            group(color).lines.add(new DrawableGizmoPrimitives.Line(start, end, color, width));
        }

        @Override
        public void addPoint(Vec3 pos, int color, float size) {
            group(color).points.add(new DrawableGizmoPrimitives.Point(pos, color, size));
        }

        @Override
        public void addText(Vec3 pos, String text, TextGizmo.Style style) {
            group(style.color()).texts.add(new DrawableGizmoPrimitives.Text(pos, text, style));
        }

        @Override
        public void addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int color) {
            group(color).quads.add(new DrawableGizmoPrimitives.Quad(a, b, c, d, color));
        }

        @Override
        public void addTriangleFan(Vec3[] vertices, int color) {
            group(color).fans.add(new DrawableGizmoPrimitives.TriangleFan(vertices.clone(), color));
        }
    }
}
