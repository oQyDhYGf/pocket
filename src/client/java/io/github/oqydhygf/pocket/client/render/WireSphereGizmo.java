package io.github.oqydhygf.pocket.client.render;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;

/** A wire sphere; a nonzero {@code fill} also draws a translucent latitude/longitude shell. */
public record WireSphereGizmo(
        Vec3 center,
        double radius,
        int color,
        int segments,
        int density,
        float lineThickness,
        int fill)
        implements Gizmo {
    private record MeshKey(int segments, int density) {}

    private static final Map<MeshKey, List<Vec3[]>> UNIT_RINGS = new ConcurrentHashMap<>();
    private static final Map<Integer, List<Vec3[]>> UNIT_FACES = new ConcurrentHashMap<>();

    private record WorldKey(Vec3 center, double radius, int segments, int density, boolean faces) {}

    // Interpolated mob spheres get a new center every frame, so bound the retained vertices
    // (and the prepared lines built from them) rather than only the number of spheres.
    static final int MAX_CACHED_SPHERES = 1_024;
    static final int MAX_CACHED_VERTICES = 131_072;
    private static final Map<WorldKey, Geometry> WORLD_MESHES =
            new LinkedHashMap<>(128, 0.75F, true);
    private static int cachedVertices;

    private static final class Geometry {
        final List<Vec3[]> rings;
        final List<Vec3[]> faces;
        final int vertices;
        private int color;
        private float width;
        private int fill;
        private PreparedGizmo prepared;

        Geometry(WorldKey key) {
            var world = new ArrayList<Vec3[]>();
            for (Vec3[] ring :
                    UNIT_RINGS.computeIfAbsent(
                            new MeshKey(key.segments(), key.density()), WireSphereGizmo::rings)) {
                var moved = new Vec3[ring.length];
                for (int i = 0; i < ring.length; i++)
                    moved[i] = key.center().add(ring[i].scale(key.radius()));
                world.add(moved);
            }
            rings = List.copyOf(world);
            var shell = new ArrayList<Vec3[]>();
            if (key.faces())
                for (Vec3[] quad :
                        UNIT_FACES.computeIfAbsent(key.segments(), WireSphereGizmo::faces)) {
                    var moved = new Vec3[4];
                    for (int i = 0; i < 4; i++)
                        moved[i] = key.center().add(quad[i].scale(key.radius()));
                    shell.add(moved);
                }
            faces = List.copyOf(shell);
            vertices = rings.stream().mapToInt(ring -> ring.length).sum() + faces.size() * 4;
        }

        synchronized PreparedGizmo prepare(int color, float width, int fill) {
            if (prepared != null && this.color == color && this.width == width && this.fill == fill)
                return prepared;
            this.color = color;
            this.width = width;
            this.fill = fill;
            return prepared =
                    new PreparedGizmo(
                            List.of(
                                    (primitives, alpha) -> {
                                        if (fill != 0) {
                                            int shade = ARGB.multiplyAlpha(fill, alpha);
                                            for (Vec3[] quad : faces)
                                                primitives.addQuad(
                                                        quad[0], quad[1], quad[2], quad[3], shade);
                                        }
                                        int tint = ARGB.multiplyAlpha(color, alpha);
                                        for (Vec3[] ring : rings) {
                                            Vec3 previous = ring[ring.length - 1];
                                            for (Vec3 current : ring) {
                                                primitives.addLine(previous, current, tint, width);
                                                previous = current;
                                            }
                                        }
                                    }));
        }
    }

    static synchronized void clearGeometryCache() {
        WORLD_MESHES.clear();
        cachedVertices = 0;
    }

    static synchronized int cachedSpheres() {
        return WORLD_MESHES.size();
    }

    static synchronized int cachedVertices() {
        return cachedVertices;
    }

    private static synchronized Geometry geometry(WorldKey key) {
        Geometry geometry = WORLD_MESHES.get(key);
        if (geometry != null) return geometry;
        geometry = new Geometry(key);
        WORLD_MESHES.put(key, geometry);
        cachedVertices += geometry.vertices;
        // Access order puts the new sphere last, so eviction never removes the one returned.
        var eldest = WORLD_MESHES.values().iterator();
        while (WORLD_MESHES.size() > 1
                && (WORLD_MESHES.size() > MAX_CACHED_SPHERES
                        || cachedVertices > MAX_CACHED_VERTICES)) {
            cachedVertices -= eldest.next().vertices;
            eldest.remove();
        }
        return geometry;
    }

    public WireSphereGizmo(Vec3 center, double radius, int color, int segments, int density) {
        this(center, radius, color, segments, density, 1.5F);
    }

    public WireSphereGizmo(
            Vec3 center, double radius, int color, int segments, int density, float lineThickness) {
        this(center, radius, color, segments, density, lineThickness, 0);
    }

    @Override
    public void emit(GizmoPrimitives primitives, float alphaMultiplier) {
        geometry(new WorldKey(center, radius, segments, density, fill != 0))
                .prepare(color, lineThickness, fill)
                .emit(primitives, alphaMultiplier);
    }

    /** Latitude bands from pole to pole; quads touching a pole collapse to triangles. */
    private static List<Vec3[]> faces(int segments) {
        int bands = Math.max(4, segments / 2);
        Vec3[][] grid = new Vec3[bands + 1][segments];
        for (int band = 0; band <= bands; band++) {
            double latitude = -Math.PI / 2 + Math.PI * band / bands;
            for (int i = 0; i < segments; i++) {
                double t = 2 * Math.PI * i / segments;
                grid[band][i] =
                        new Vec3(
                                Math.cos(latitude) * Math.cos(t),
                                Math.sin(latitude),
                                Math.cos(latitude) * Math.sin(t));
            }
        }
        List<Vec3[]> quads = new ArrayList<>(bands * segments);
        for (int band = 0; band < bands; band++)
            for (int i = 0; i < segments; i++) {
                int next = (i + 1) % segments;
                quads.add(
                        new Vec3[] {
                            grid[band][i], grid[band][next], grid[band + 1][next], grid[band + 1][i]
                        });
            }
        return List.copyOf(quads);
    }

    private static List<Vec3[]> rings(MeshKey key) {
        int segments = key.segments;
        int density = key.density;
        List<Vec3[]> rings = new ArrayList<>();
        for (int meridian = 0; meridian < density; meridian++) {
            double angle = Math.PI * meridian / density;
            Vec3[] ring = new Vec3[segments];
            for (int i = 0; i < segments; i++) {
                double t = 2 * Math.PI * i / segments;
                ring[i] =
                        new Vec3(
                                Math.cos(t) * Math.cos(angle),
                                Math.sin(t),
                                Math.cos(t) * Math.sin(angle));
            }
            rings.add(ring);
        }
        for (int latitude = 1; latitude < density; latitude++) {
            double angle = -Math.PI / 2 + latitude * Math.PI / density;
            Vec3[] ring = new Vec3[segments];
            for (int i = 0; i < segments; i++) {
                double t = 2 * Math.PI * i / segments;
                ring[i] =
                        new Vec3(
                                Math.cos(angle) * Math.cos(t),
                                Math.sin(angle),
                                Math.cos(angle) * Math.sin(t));
            }
            rings.add(ring);
        }
        return List.copyOf(rings);
    }
}
