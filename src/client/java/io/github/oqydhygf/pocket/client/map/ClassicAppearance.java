package io.github.oqydhygf.pocket.client.map;

import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import org.jspecify.annotations.Nullable;

/**
 * The 3D map in the classic map palette: block shapes as usual, but every face drawn opaque in the
 * block's flat map color instead of its texture (used when block textures are turned off).
 */
final class ClassicAppearance implements VoxelMeshBuilder.Appearance {
    private static final int CLASSIC_TINT = 0;

    private final BlockAppearance shapes;
    private final AtomicReferenceArray<VoxelMeshBuilder.Quad[]> quads;
    private final AtomicReferenceArray<VoxelMeshBuilder.Fluid> fluids;

    ClassicAppearance(BlockAppearance shapes) {
        this.shapes = shapes;
        this.quads = new AtomicReferenceArray<>(Block.BLOCK_STATE_REGISTRY.size());
        this.fluids = new AtomicReferenceArray<>(Block.BLOCK_STATE_REGISTRY.size());
    }

    @Override
    public void prepare(int stateId) {
        shapes.prepare(stateId);
    }

    @Override
    public VoxelMeshBuilder.Quad[] quads(int stateId) {
        if (stateId <= 0 || stateId >= quads.length()) return VoxelMeshBuilder.NO_QUADS;
        VoxelMeshBuilder.Quad[] cached = quads.get(stateId);
        if (cached != null) return cached;
        VoxelMeshBuilder.Quad[] source = shapes.quads(stateId);
        VoxelMeshBuilder.Quad[] plain = new VoxelMeshBuilder.Quad[source.length];
        float[] uv = shapes.plainUv();
        float[] quadUv = {uv[0], uv[1], uv[0], uv[3], uv[2], uv[3], uv[2], uv[1]};
        for (int i = 0; i < source.length; i++) {
            VoxelMeshBuilder.Quad quad = source[i];
            plain[i] =
                    new VoxelMeshBuilder.Quad(
                            quad.pos(),
                            quadUv,
                            CLASSIC_TINT,
                            quad.shade(),
                            quad.direction(),
                            quad.cullFace());
        }
        if (!shapes.prepared(stateId)) return plain;
        quads.compareAndSet(stateId, null, plain);
        return quads.get(stateId);
    }

    @Override
    public VoxelMeshBuilder.@Nullable Fluid fluid(int stateId) {
        VoxelMeshBuilder.Fluid source = shapes.fluid(stateId);
        if (source == null) return null;
        VoxelMeshBuilder.Fluid cached = fluids.get(stateId);
        if (cached != null) return cached;
        float[] uv = shapes.plainUv();
        fluids.compareAndSet(
                stateId,
                null,
                new VoxelMeshBuilder.Fluid(
                        source.type(),
                        source.ownHeight(),
                        uv,
                        uv,
                        null,
                        VoxelMeshBuilder.LAYER_SOLID));
        return fluids.get(stateId);
    }

    @Override
    public boolean faceVisible(int stateId, int neighborId, int face) {
        return shapes.faceVisible(stateId, neighborId, face);
    }

    @Override
    public boolean fluidFaceOccluded(int stateId, int face, float height) {
        return shapes.fluidFaceOccluded(stateId, face, height);
    }

    @Override
    public boolean solid(int stateId) {
        return shapes.solid(stateId);
    }

    @Override
    public boolean blocksMotion(int stateId) {
        return shapes.blocksMotion(stateId);
    }

    @Override
    public boolean ambientOccluder(int stateId) {
        return shapes.ambientOccluder(stateId);
    }

    @Override
    public boolean ambientOcclusion(int stateId) {
        return shapes.ambientOcclusion(stateId);
    }

    @Override
    public boolean offset(int stateId, int x, int y, int z, float[] out) {
        return shapes.offset(stateId, x, y, z, out);
    }

    @Override
    public int tint(int stateId, int tintIndex, int biomeId, int x, int y, int z) {
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        if (state == null) return 0xFFFFFFFF;
        return color(state);
    }

    @Override
    public int fluidTint(int stateId, int biomeId, int x, int y, int z) {
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        if (state == null) return 0xFFFFFFFF;
        return color(state.getFluidState().createLegacyBlock());
    }

    /** A state's map color as opaque ARGB; gray when it has none or its block code throws. */
    private static int color(BlockState state) {
        MapColor color;
        try {
            color = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        } catch (RuntimeException | LinkageError error) {
            BlockAppearance.blockFailed(state, "map color", error);
            color = MapColor.NONE;
        }
        return color == null || color == MapColor.NONE ? 0xFFB0B0B0 : 0xFF000000 | color.col;
    }

    @Override
    public float @Nullable [] faceUv(int stateId, int face) {
        return shapes.faceUv(stateId, face) == null ? null : shapes.plainUv();
    }

    @Override
    public int faceTintIndex(int stateId, int face) {
        return CLASSIC_TINT;
    }

    @Override
    public float[] plainUv() {
        return shapes.plainUv();
    }
}
