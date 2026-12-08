package io.github.oqydhygf.pocket.client.map;

import org.jspecify.annotations.Nullable;

/**
 * A stand-in for the client's block models in unit tests: every non-air state is a full cube whose
 * faces hide against any non-air neighbor. {@link #WATER} is a water source, {@link #FLOWING} to
 * {@link #FLOWING} + 7 are flowing water of levels 1 to 7 (as {@code LiquidBlock} levels), {@link
 * #FALLING} is falling water, {@link #GLASS} a translucent cube and {@link #WATERLOGGED} a cube
 * holding water. With ambient occlusion on, every cube but glass shades the faces around it.
 */
final class TestAppearance implements VoxelMeshBuilder.Appearance {
    static final int WATER = 3;
    static final int GLASS = 6;
    static final int WATERLOGGED = 7;
    static final int FALLING = 8;
    static final int FLOWING = 10; // 10..16 = levels 1..7
    static final float[] STILL = {0, 0, 1, 1};
    static final float[] FLOW = {0, 0, 0.5f, 0.5f};
    private static final float[] UV = {0, 0, 0, 1, 1, 1, 1, 0};
    private static final VoxelMeshBuilder.Quad[] CUBE = cube(VoxelMeshBuilder.LAYER_SOLID);
    private static final VoxelMeshBuilder.Quad[] GLASS_CUBE =
            cube(VoxelMeshBuilder.LAYER_TRANSLUCENT);
    private static final VoxelMeshBuilder.Fluid SOURCE = water(8);
    private static final VoxelMeshBuilder.Fluid FALLING_WATER = water(8);

    private final boolean ambientOcclusion;

    TestAppearance() {
        this(false);
    }

    TestAppearance(boolean ambientOcclusion) {
        this.ambientOcclusion = ambientOcclusion;
    }

    private static VoxelMeshBuilder.Fluid water(int amount) {
        return new VoxelMeshBuilder.Fluid(
                1, amount / 9.0f, STILL, FLOW, null, VoxelMeshBuilder.LAYER_TRANSLUCENT);
    }

    private static VoxelMeshBuilder.Quad[] cube(int layer) {
        return new VoxelMeshBuilder.Quad[] {
            quad(new float[] {0, 0, 1, 0, 0, 0, 1, 0, 0, 1, 0, 1}, VoxelMeshBuilder.DOWN, layer),
            quad(new float[] {0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0}, VoxelMeshBuilder.UP, layer),
            quad(new float[] {1, 1, 0, 1, 0, 0, 0, 0, 0, 0, 1, 0}, VoxelMeshBuilder.NORTH, layer),
            quad(new float[] {0, 1, 1, 0, 0, 1, 1, 0, 1, 1, 1, 1}, VoxelMeshBuilder.SOUTH, layer),
            quad(new float[] {0, 1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1}, VoxelMeshBuilder.WEST, layer),
            quad(new float[] {1, 1, 1, 1, 0, 1, 1, 0, 0, 1, 1, 0}, VoxelMeshBuilder.EAST, layer)
        };
    }

    private static VoxelMeshBuilder.Quad quad(float[] pos, int face, int layer) {
        return new VoxelMeshBuilder.Quad(pos, UV, -1, true, face, face, layer, 0, -1);
    }

    static boolean isWater(int stateId) {
        return stateId == WATER
                || stateId == FALLING
                || (stateId >= FLOWING && stateId < FLOWING + 7);
    }

    @Override
    public VoxelMeshBuilder.Quad[] quads(int stateId) {
        if (stateId <= 0 || isWater(stateId)) return VoxelMeshBuilder.NO_QUADS;
        return stateId == GLASS ? GLASS_CUBE : CUBE;
    }

    @Override
    public VoxelMeshBuilder.@Nullable Fluid fluid(int stateId) {
        if (stateId == WATER || stateId == WATERLOGGED) return SOURCE;
        if (stateId == FALLING) return FALLING_WATER;
        if (stateId >= FLOWING && stateId < FLOWING + 7) return water(8 - (stateId - FLOWING + 1));
        return null;
    }

    @Override
    public boolean faceVisible(int stateId, int neighborId, int face) {
        if (neighborId <= 0 || isWater(neighborId)) return true;
        // Glass hides faces against glass, and shows through to anything else.
        if (stateId == GLASS) return neighborId != GLASS;
        return neighborId == GLASS;
    }

    @Override
    public boolean ambientOccluder(int stateId) {
        return ambientOcclusion && stateId > 0 && !isWater(stateId) && stateId != GLASS;
    }

    @Override
    public boolean fluidFaceOccluded(int stateId, int face, float height) {
        if (stateId <= 0 || isWater(stateId) || stateId == GLASS) return false;
        return face != VoxelMeshBuilder.UP || height >= 1.0f;
    }

    @Override
    public int tint(int stateId, int tintIndex, int biomeId, int x, int y, int z) {
        return 0xFFFFFFFF;
    }

    @Override
    public float @Nullable [] faceUv(int stateId, int face) {
        return stateId > 0 ? STILL : null;
    }

    @Override
    public int faceTintIndex(int stateId, int face) {
        return -1;
    }

    @Override
    public float[] plainUv() {
        return STILL;
    }
}
