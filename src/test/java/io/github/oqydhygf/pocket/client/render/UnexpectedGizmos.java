package io.github.oqydhygf.pocket.client.render;

import static org.junit.jupiter.api.Assertions.fail;

import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.Vec3;

/** Fails on every primitive. A test overrides the ones it expects. */
public abstract class UnexpectedGizmos implements GizmoPrimitives {
    @Override
    public void addPoint(Vec3 position, int color, float size) {
        fail("Unexpected point");
    }

    @Override
    public void addLine(Vec3 from, Vec3 to, int color, float width) {
        fail("Unexpected line");
    }

    @Override
    public void addTriangleFan(Vec3[] vertices, int color) {
        fail("Unexpected fan");
    }

    @Override
    public void addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int color) {
        fail("Unexpected quad");
    }

    @Override
    public void addText(Vec3 position, String text, TextGizmo.Style style) {
        fail("Unexpected text");
    }
}
