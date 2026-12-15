package io.github.oqydhygf.pocket.client.map;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.mixin.SpriteContentsAccessor;
import io.github.oqydhygf.pocket.map.SurfaceData;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.GrowingPlantBlock;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * How every block state looks with the active resource packs: model quads for the 3D map, the top
 * face sprite and its average color for the 2D map, and biome tints for both.
 *
 * <p>Built on the render thread from the loaded block models and block atlas; rebuilt after a
 * resource reload. Everything it holds is immutable or lazily filled with immutable values, so the
 * meshing and tile threads read it without locks.
 */
public final class BlockAppearance implements VoxelMeshBuilder.Appearance {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final long MODEL_SEED = 42L;

    /** Random model variants sampled per state for the top-down view (rotated grass, stone...). */
    public static final int VARIANTS = 16;

    /**
     * Blocks without a hitbox whose top faces' opaque pixels cover less of the block than this
     * (flowers, petals, torches, rails...) are decorations, drawn over the ground under them. Every
     * other block (fences, panes, walls, leaves...) fills its column with its own color.
     */
    private static final float GROUND_COVERAGE = 0.7f;

    /** Share of a decoration's own color in its column's 2D color (the rest is ground). */
    private static final float DECORATION_WEIGHT = 0.4f;

    /** Crops fill most of their block from above, so their color shows more. */
    private static final float CROP_WEIGHT = 0.6f;

    // 3D flags per state.
    private static final int SOLID = 1,
            BLOCKS_MOTION = 2,
            FLUID_OVERLAY = 4,
            LEAVES = 8,
            OFFSET = 16,
            ENTITY = 32,
            // Shades the faces around it with ambient occlusion (full solid blocks).
            AO_OCCLUDER = 64,
            // Its own faces take no ambient occlusion (light sources, models that turn it off).
            NO_AO = 128;

    private final @Nullable BlockStateModelSet models;
    private final @Nullable FluidStateModelSet fluids;
    private final @Nullable BlockColors blockColors;
    private final @Nullable TestTint testTint;
    private final int stateCount;
    // 2D: average ARGB of the top face texture (alpha 255), 0 when the state draws nothing.
    private final int[] topColor;
    private final @Nullable TextureAtlasSprite[] topSprite;
    private final byte[] topTintIndex;
    // 2D: how much of the block's top area the opaque pixels of its up faces cover (fluids and
    // full opaque blocks: 1).
    private final float[] coverage;
    // 2D: how much of the block's top area its up faces cover, however see-through.
    private final float[] faceArea;
    // 2D: decorations, drawn over the ground under them (see GROUND_COVERAGE).
    private final boolean[] onGround;
    // 2D: glass-like states, whose floor shows through them (see isGlass).
    private final boolean[] glass;
    // 2D glass: average color (opaque ARGB) and opacity (0 to 1) of the block's main texture.
    private final int[] glassColor;
    private final float[] glassAlpha;
    // 2D decorations: the color drawn over the ground (flower petals, or the texture average).
    private final int[] accent;
    private final boolean[] petals;
    private final boolean[] fluid;
    // Decorations that only grow on one block (crops on farmland...): that block, else 0.
    private final int[] requiredGround;
    private final AtomicReferenceArray<TopFace[][]> topViews;
    private final AtomicReferenceArray<TopFace[]> tiltedViews;
    private final AtomicReferenceArray<VoxelMeshBuilder.Quad[][]> quads;
    private final AtomicReferenceArray<float[][]> faceUvs;
    // 3D: models baked from block entity renderers (render thread), null until prepared.
    private final AtomicReferenceArray<VoxelMeshBuilder.Quad[]> entityQuads;
    private final VoxelMeshBuilder.Fluid[] fluidLooks;
    private final byte[] flags;
    // 3D: the sides (bit = direction) whose occlusion shape is the whole block face.
    private final byte[] fullSides;
    private volatile boolean cutoutLeaves = true;
    private final float[] plainUv;
    private final int signature;
    private volatile @Nullable Registry<Biome> biomes;

    // States whose own block code threw while the map drew them, each reported once.
    private static final Set<BlockState> FAILED = ConcurrentHashMap.newKeySet();

    /**
     * Reports, once per state, that a block's code (usually a mod's) threw while the map drew it;
     * the caller draws a plain fallback rather than failing the whole chunk.
     */
    static void blockFailed(BlockState state, String what, Throwable error) {
        if (FAILED.add(state)) {
            Pocket.LOGGER.warn("Map: {} failed for {}; drawing a fallback", what, state, error);
        }
    }

    private BlockAppearance(Minecraft minecraft) {
        this.models = minecraft.getModelManager().getBlockStateModelSet();
        this.fluids = minecraft.getModelManager().getFluidStateModelSet();
        this.blockColors = minecraft.getBlockColors();
        this.testTint = null;
        this.stateCount = Block.BLOCK_STATE_REGISTRY.size();
        this.topColor = new int[stateCount];
        this.topSprite = new TextureAtlasSprite[stateCount];
        this.topTintIndex = new byte[stateCount];
        this.coverage = new float[stateCount];
        this.faceArea = new float[stateCount];
        this.onGround = new boolean[stateCount];
        this.glass = new boolean[stateCount];
        this.glassColor = new int[stateCount];
        this.glassAlpha = new float[stateCount];
        this.accent = new int[stateCount];
        this.petals = new boolean[stateCount];
        this.fluid = new boolean[stateCount];
        this.requiredGround = new int[stateCount];
        int farmland = Block.BLOCK_STATE_REGISTRY.getId(Blocks.FARMLAND.defaultBlockState());
        int soulSand = Block.BLOCK_STATE_REGISTRY.getId(Blocks.SOUL_SAND.defaultBlockState());
        this.topViews = new AtomicReferenceArray<>(stateCount);
        this.tiltedViews = new AtomicReferenceArray<>(stateCount);
        this.quads = new AtomicReferenceArray<>(stateCount);
        this.faceUvs = new AtomicReferenceArray<>(stateCount);
        this.entityQuads = new AtomicReferenceArray<>(stateCount);
        this.fluidLooks = new VoxelMeshBuilder.Fluid[stateCount];
        this.flags = new byte[stateCount];
        this.fullSides = new byte[stateCount];
        build3D();
        Map<TextureAtlasSprite, Integer> averages = new IdentityHashMap<>();
        Map<TextureAtlasSprite, Integer> petalColors = new IdentityHashMap<>();
        Map<OpacityKey, Float> opacities = new HashMap<>();
        Map<TextureAtlasSprite, Float> alphas = new IdentityHashMap<>();
        RandomSource random = RandomSource.create();
        List<BlockStateModelPart> parts = new ArrayList<>();
        int hash = 0x54455832; // "TEX2"
        for (int id = 0; id < stateCount; id++) {
            BlockState state = Block.BLOCK_STATE_REGISTRY.byId(id);
            topTintIndex[id] = -1;
            if (state == null || state.isAir()) continue;
            TextureAtlasSprite sprite = null;
            TextureAtlasSprite particle = null;
            int tintIndex = -1;
            boolean translucentTop = false;
            FluidModel fluid = fluidModel(state);
            try {
                if (fluid != null) {
                    sprite = fluid.stillMaterial().sprite();
                    tintIndex = fluid.tintSource() != null ? 0 : -1;
                } else {
                    BakedQuad top = topQuad(state, random, parts);
                    // The game decides by the first model part whether a block takes ambient
                    // occlusion (plants, torches and fire do not).
                    if (!parts.isEmpty() && !parts.getFirst().useAmbientOcclusion()) {
                        flags[id] = (byte) (flags[id] | NO_AO);
                    }
                    if (top != null) {
                        sprite = top.materialInfo().sprite();
                        tintIndex = top.materialInfo().tintIndex();
                        translucentTop =
                                top.materialInfo().layer() == ChunkSectionLayer.TRANSLUCENT;
                    }
                    if (top != null
                            || state.getRenderShape() != RenderShape.INVISIBLE
                            || state.hasBlockEntity()) {
                        particle = models.get(state).particleMaterial().sprite();
                        if (sprite == null) sprite = particle;
                    }
                }
            } catch (RuntimeException | LinkageError error) {
                // Without a top texture the 2D map keeps the block's classic map color.
                blockFailed(state, "2D model", error);
                continue;
            }
            if (sprite == null) continue;
            topSprite[id] = sprite;
            this.fluid[id] = fluid != null;
            Block block = state.getBlock();
            if (block instanceof CropBlock || block instanceof StemBlock) {
                requiredGround[id] = farmland;
            } else if (block instanceof NetherWartBlock) {
                requiredGround[id] = soulSand;
            }
            topTintIndex[id] = (byte) Math.max(-1, Math.min(127, tintIndex));
            topColor[id] = averages.computeIfAbsent(sprite, BlockAppearance::averageColor);
            TopFace[] faces =
                    fluid != null ? NO_FACES : buildTopFaces(state, MODEL_SEED, random, parts);
            coverage[id] = fluid != null ? 1.0f : coverage(faces, opacities);
            faceArea[id] = fluid != null ? 1.0f : area(faces);
            onGround[id] = fluid == null && coverage[id] < GROUND_COVERAGE && hasNoHitbox(state);
            glass[id] = fluid == null && (translucentTop || SurfaceData.isGlassy(id));
            if (fluid == null && particle != null) {
                // Glass (and panes, which use their glass block's texture) draws as that texture.
                glassColor[id] = averages.computeIfAbsent(particle, BlockAppearance::averageColor);
                glassAlpha[id] = alphas.computeIfAbsent(particle, BlockAppearance::averageAlpha);
            }
            accent[id] = topColor[id];
            if (coverage[id] == 0.0f && tintIndex < 0) {
                // A cross-shaped plant: flowers show their petal color, other plants their
                // texture's average.
                int petal = petalColors.computeIfAbsent(sprite, BlockAppearance::petalColor);
                if (petal != 0) {
                    accent[id] = petal;
                    petals[id] = true;
                }
            }
            hash = hash * 31 + topColor[id];
            hash = hash * 31 + tintIndex;
            hash = hash * 31 + accent[id];
            hash = hash * 31 + Float.floatToIntBits(coverage[id]);
            hash = hash * 31 + (onGround[id] ? 1 : 0) + (glass[id] ? 2 : 0);
            hash = hash * 31 + Float.floatToIntBits(faceArea[id]);
            hash = hash * 31 + glassColor[id];
            hash = hash * 31 + Float.floatToIntBits(glassAlpha[id]);
        }
        TextureAtlasSprite snow = spriteOrNull(minecraft, "block/snow");
        this.plainUv =
                snow == null
                        ? new float[] {0, 0, 0, 0}
                        : new float[] {
                            snow.getU(0.25f), snow.getV(0.25f), snow.getU(0.75f), snow.getV(0.75f)
                        };
        this.signature = hash == SurfaceData.MAP_COLORS.signature() ? hash + 1 : hash;
    }

    /** Per-state flags and fluid looks for the 3D map. */
    @SuppressWarnings("deprecation") // The fluid renderer itself still uses isSolid/blocksMotion.
    private void build3D() {
        Map<FluidModel, float[][]> rects = new IdentityHashMap<>();
        for (int id = 0; id < stateCount; id++) {
            BlockState state = Block.BLOCK_STATE_REGISTRY.byId(id);
            if (state == null || state.isAir()) continue;
            Block block = state.getBlock();
            int f = 0;
            if (state.isSolid()) f |= SOLID;
            if (state.blocksMotion()) f |= BLOCKS_MOTION;
            if (block instanceof HalfTransparentBlock || block instanceof LeavesBlock) {
                f |= FLUID_OVERLAY;
            }
            if (block instanceof LeavesBlock) f |= LEAVES;
            if (state.hasOffsetFunction()) f |= OFFSET;
            if (state.hasBlockEntity()) f |= ENTITY;
            if (state.getLightEmission() > 0) f |= NO_AO;
            try {
                // The game's own test: full collision cubes, except glass and other see-through
                // blocks that override it.
                if (state.getShadeBrightness(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) < 1.0F) {
                    f |= AO_OCCLUDER;
                }
            } catch (RuntimeException | LinkageError error) {
                blockFailed(state, "ambient occlusion", error);
            }
            flags[id] = (byte) f;
            try {
                int sides = 0;
                for (Direction direction : DIRECTIONS) {
                    if (state.getFaceOcclusionShape(direction) == Shapes.block()) {
                        sides |= 1 << direction.ordinal();
                    }
                }
                fullSides[id] = (byte) sides;
            } catch (RuntimeException | LinkageError error) {
                // Left to the game's own test, face by face.
                blockFailed(state, "face culling", error);
            }
            FluidState fluid = state.getFluidState();
            if (fluid.isEmpty()) continue;
            FluidModel model = fluids.get(fluid);
            if (model == null) continue;
            float[][] sprites =
                    rects.computeIfAbsent(
                            model,
                            m ->
                                    new float[][] {
                                        rect(m.stillMaterial().sprite()),
                                        rect(m.flowingMaterial().sprite()),
                                        m.overlayMaterial() == null
                                                ? null
                                                : rect(m.overlayMaterial().sprite())
                                    });
            Fluid type = fluid.getType();
            Fluid source = type instanceof FlowingFluid flowing ? flowing.getSource() : type;
            fluidLooks[id] =
                    new VoxelMeshBuilder.Fluid(
                            BuiltInRegistries.FLUID.getId(source),
                            fluid.getOwnHeight(),
                            sprites[0],
                            sprites[1],
                            sprites[2],
                            layer(model.layer()));
        }
    }

    /** Builds the appearance from the currently loaded models and atlas (render thread). */
    public static BlockAppearance build(Minecraft minecraft) {
        return new BlockAppearance(minecraft);
    }

    @FunctionalInterface
    interface TestTint {
        int tint(int stateId, int tintIndex, int biomeId, int x, int y, int z);
    }

    /** Headless 2D-only constructor for unit tests. */
    BlockAppearance(
            int stateCount,
            int[] topColor,
            byte[] topTintIndex,
            float[] coverage,
            float[] faceArea,
            boolean[] onGround,
            boolean[] glass,
            int[] glassColor,
            float[] glassAlpha,
            int[] accent,
            boolean[] petals,
            boolean[] fluid,
            int[] requiredGround,
            @Nullable TestTint testTint) {
        this.models = null;
        this.fluids = null;
        this.blockColors = null;
        this.testTint = testTint;
        this.stateCount = stateCount;
        this.topColor = topColor;
        this.topSprite = new TextureAtlasSprite[stateCount];
        this.topTintIndex = topTintIndex;
        this.coverage = coverage;
        this.faceArea = faceArea;
        this.onGround = onGround;
        this.glass = glass;
        this.glassColor = glassColor;
        this.glassAlpha = glassAlpha;
        this.accent = accent;
        this.petals = petals;
        this.fluid = fluid;
        this.requiredGround = requiredGround;
        this.topViews = new AtomicReferenceArray<>(0);
        this.tiltedViews = new AtomicReferenceArray<>(0);
        this.quads = new AtomicReferenceArray<>(0);
        this.faceUvs = new AtomicReferenceArray<>(0);
        this.entityQuads = new AtomicReferenceArray<>(0);
        this.fluidLooks = new VoxelMeshBuilder.Fluid[0];
        this.flags = new byte[0];
        this.fullSides = new byte[0];
        this.plainUv = new float[8];
        this.signature = 0x54455354;
    }

    /** Whether this was built from the models currently loaded. */
    public boolean isCurrent(Minecraft minecraft) {
        return minecraft.getModelManager().getBlockStateModelSet() == models;
    }

    /** Changes whenever the 2D colors change (another resource pack or texture). */
    public int signature() {
        return signature;
    }

    /** Uses the joined world's biome registry for tints ({@code null} for default colors). */
    public void setBiomes(@Nullable Registry<Biome> registry) {
        this.biomes = registry;
    }

    int stateCount() {
        return stateCount;
    }

    /** Average color of a state's top face texture, or 0 when it draws nothing. */
    public int topColor(int stateId) {
        return stateId > 0 && stateId < stateCount ? topColor[stateId] : 0;
    }

    /** Sprite of a state's top face, or {@code null}. */
    private @Nullable TextureAtlasSprite topSprite(int stateId) {
        return stateId > 0 && stateId < stateCount ? topSprite[stateId] : null;
    }

    /** Tint layer of a state's top face, or -1 when untinted. */
    public int topTintIndex(int stateId) {
        return stateId > 0 && stateId < stateCount ? topTintIndex[stateId] : -1;
    }

    /**
     * Whether a state is a decoration: no hitbox and mostly see-through from above (plants, petals,
     * torches, rails...), so the 2D map draws the ground under it. Built blocks (fences, panes,
     * walls...) fill their column with their own color instead.
     */
    public boolean onGround(int stateId) {
        return stateId > 0 && stateId < stateCount && topColor[stateId] != 0 && onGround[stateId];
    }

    /**
     * Whether a state is glass-like, so the 2D map shows what lies under it through it: {@link
     * SurfaceData#isGlassy} (the rule the relief shading uses too), or anything else the game draws
     * in its translucent layer (modded stained glass...).
     */
    public boolean isGlass(int stateId) {
        return stateId > 0 && stateId < stateCount && topColor[stateId] != 0 && glass[stateId];
    }

    /** Average color of a glass-like state's texture (its glass block's, for panes). */
    public int glassColor(int stateId) {
        return stateId > 0 && stateId < stateCount ? glassColor[stateId] : 0;
    }

    /** How opaque a glass-like state's texture is on average, 0 to 1. */
    public float glassAlpha(int stateId) {
        return stateId > 0 && stateId < stateCount ? glassAlpha[stateId] : 1.0f;
    }

    private static boolean hasNoHitbox(BlockState state) {
        try {
            return state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
        } catch (RuntimeException exception) {
            return false;
        }
    }

    /** Whether a state is drawn as a fluid surface. */
    public boolean isFluid(int stateId) {
        return stateId > 0 && stateId < stateCount && fluid[stateId];
    }

    /**
     * Whether a state draws as a plain opaque top-face block (not glass, decoration, or fluid),
     * letting {@link TexturedColorizer} skip layer composition when no layers lie below it.
     */
    boolean isSimpleOpaque(int stateId) {
        return stateId > 0
                && stateId < stateCount
                && topColor[stateId] != 0
                && !glass[stateId]
                && !onGround[stateId]
                && !fluid[stateId];
    }

    /** Fraction of the block's top area covered by the opaque pixels of its up faces, 0 to 1. */
    public float coverage(int stateId) {
        return stateId > 0 && stateId < stateCount ? coverage[stateId] : 0.0f;
    }

    /** The color a decoration adds to its column: petals for flowers, else the texture average. */
    public int accentColor(int stateId) {
        return stateId > 0 && stateId < stateCount ? accent[stateId] : 0;
    }

    /** Whether a state is a flower, drawn up close as a spot of its petal color. */
    public boolean petals(int stateId) {
        return stateId > 0 && stateId < stateCount && petals[stateId];
    }

    /**
     * How strongly a decoration's own color shows in its zoomed-out 2D column (0 to 1): as much as
     * its faces cover, see-through pixels and all (a full bed of petals shows as petals), and at
     * least a hint for small ones.
     */
    public float decorationWeight(int stateId) {
        if (requiredGround(stateId) != 0) return CROP_WEIGHT;
        float area = stateId > 0 && stateId < stateCount ? faceArea[stateId] : 0.0f;
        return Math.max(DECORATION_WEIGHT, area);
    }

    /**
     * The only block a decoration can stand on (farmland under crops, soul sand under nether wart),
     * or 0 when it can stand on many.
     */
    public int requiredGround(int stateId) {
        return stateId > 0 && stateId < stateCount ? requiredGround[stateId] : 0;
    }

    /** The block assumed under a decoration when no ground is visible next to it. */
    public static int fallbackGround() {
        return Block.BLOCK_STATE_REGISTRY.getId(Blocks.GRASS_BLOCK.defaultBlockState());
    }

    // ---------------------------------------------------------------------------------------
    // Top-down faces (2D close-up)
    // ---------------------------------------------------------------------------------------

    /**
     * An up-facing face seen from straight above: four corners as (x, z, u, v), x and z in block
     * units, wound for the GUI's front faces, how high it lies (for {@link #tiltedFaces}, how near
     * the viewer) to draw the lowest first, and the sprite its UVs point into.
     */
    public record TopFace(
            float[] corners, int tintIndex, float height, @Nullable TextureAtlasSprite sprite) {}

    private static final TopFace[] NO_FACES = new TopFace[0];

    /**
     * How far a block's top leans north in {@link #tiltedFaces}, as a share of the block: the view
     * from above and a little to the south, as when looking down at plants in the game.
     */
    private static final float TILT = 0.4f;

    /**
     * Like {@link #TILT}, for plants growing out of more of themselves (kelp): from nearer straight
     * above, since leaning, their top would look like a piece floating with nothing under it.
     */
    private static final float STACKED_TILT = 0.2f;

    /**
     * All faces of a state's model seen from above and a little to the south (kelp from nearly
     * straight above), squeezed into its block (its bottom to the south, its top to the north),
     * farthest first. For plants made of upright planes that show no faces from straight above
     * (kelp, seagrass), so the 2D close-up can still draw their leaves.
     */
    public TopFace[] tiltedFaces(int stateId) {
        if (stateId <= 0 || stateId >= stateCount || topColor[stateId] == 0) return NO_FACES;
        TopFace[] faces = tiltedViews.get(stateId);
        if (faces == null) {
            faces = buildTiltedFaces(stateId);
            tiltedViews.compareAndSet(stateId, null, faces);
            faces = tiltedViews.get(stateId);
        }
        return faces;
    }

    private TopFace[] buildTiltedFaces(int stateId) {
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        if (state == null) return NO_FACES;
        List<BlockStateModelPart> parts = new ArrayList<>();
        try {
            RandomSource random = RandomSource.create(MODEL_SEED);
            models.get(state).collectParts(random, parts);
        } catch (RuntimeException | LinkageError error) {
            blockFailed(state, "2D model", error);
            return NO_FACES;
        }
        float tilt = state.getBlock() instanceof GrowingPlantBlock ? STACKED_TILT : TILT;
        // Toward the viewer: points along this line land on the same spot.
        float vy = 1.0f - tilt;
        float vz = tilt;
        List<TopFace> faces = new ArrayList<>();
        for (BlockStateModelPart part : parts) {
            for (int d = 0; d <= DIRECTIONS.length; d++) {
                for (BakedQuad quad :
                        part.getQuads(d == DIRECTIONS.length ? null : DIRECTIONS[d])) {
                    Vector3fc p0 = quad.position(0);
                    Vector3fc p1 = quad.position(1);
                    Vector3fc p2 = quad.position(2);
                    float ax = p1.x() - p0.x(), ay = p1.y() - p0.y(), az = p1.z() - p0.z();
                    float bx = p2.x() - p0.x(), by = p2.y() - p0.y(), bz = p2.z() - p0.z();
                    // The face's normal, toward its front: only fronts facing the viewer show.
                    float ny = az * bx - ax * bz;
                    float nz = ax * by - ay * bx;
                    if (ny * vy + nz * vz <= 1e-4f) continue;
                    float[] corners = new float[16];
                    float nearness = 0;
                    for (int v = 0; v < 4; v++) {
                        Vector3fc p = quad.position(v);
                        long uv = quad.packedUV(v);
                        corners[v * 4] = p.x();
                        corners[v * 4 + 1] = (1.0f - tilt) * p.z() + tilt * (1.0f - p.y());
                        corners[v * 4 + 2] = UVPair.unpackU(uv);
                        corners[v * 4 + 3] = UVPair.unpackV(uv);
                        nearness += p.y() * vy + p.z() * vz;
                    }
                    faces.add(
                            new TopFace(
                                    wind(corners),
                                    quad.materialInfo().tintIndex(),
                                    nearness / 4,
                                    quad.materialInfo().sprite()));
                }
            }
        }
        if (faces.isEmpty()) return NO_FACES;
        faces.sort((a, b) -> Float.compare(a.height(), b.height()));
        return faces.toArray(TopFace[]::new);
    }

    /**
     * The up faces of a state at a position, using the same kind of per-position random model
     * variant the game uses, so fields of grass or stone don't repeat one rotation.
     */
    public TopFace[] topFaces(int stateId, int x, int z) {
        if (stateId <= 0 || stateId >= stateCount || topColor[stateId] == 0) return NO_FACES;
        TopFace[][] variants = topViews.get(stateId);
        if (variants == null) {
            variants = buildTopVariants(stateId);
            topViews.compareAndSet(stateId, null, variants);
            variants = topViews.get(stateId);
        }
        return variants[variantIndex(x, z)];
    }

    static int variantIndex(int x, int z) {
        long h = (long) x * 3129871L ^ (long) z * 116129781L;
        h = h * h * 42317861L + h * 11L;
        return (int) (h >>> 16) & (VARIANTS - 1);
    }

    private TopFace[][] buildTopVariants(int stateId) {
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        TopFace[][] variants = new TopFace[VARIANTS][];
        if (state == null) {
            Arrays.fill(variants, NO_FACES);
            return variants;
        }
        RandomSource random = RandomSource.create();
        List<BlockStateModelPart> parts = new ArrayList<>();
        List<List<BlockStateModelPart>> seen = new ArrayList<>();
        List<TopFace[]> built = new ArrayList<>();
        for (int i = 0; i < VARIANTS; i++) {
            TopFace[] faces =
                    buildTopFaces(state, MODEL_SEED + i * 0x9E3779B97F4A7C15L, random, parts);
            // Variants that picked the same model parts share one array.
            int match = -1;
            for (int k = 0; k < seen.size() && match < 0; k++) {
                if (sameParts(seen.get(k), parts)) match = k;
            }
            if (match >= 0) {
                variants[i] = built.get(match);
            } else {
                seen.add(List.copyOf(parts));
                built.add(faces);
                variants[i] = faces;
            }
        }
        return variants;
    }

    private static boolean sameParts(List<BlockStateModelPart> a, List<BlockStateModelPart> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i)) return false;
        }
        return true;
    }

    /** Up faces of one model variant, lowest first; fluids give their still surface. */
    private TopFace[] buildTopFaces(
            BlockState state, long seed, RandomSource random, List<BlockStateModelPart> parts) {
        try {
            return modelTopFaces(state, seed, random, parts);
        } catch (RuntimeException | LinkageError error) {
            blockFailed(state, "2D model", error);
            parts.clear();
            // Its particle texture over the whole block, if even that can be had.
            try {
                return new TopFace[] {
                    square(0, 0, 1, 1, models.get(state).particleMaterial().sprite(), -1, 1.0f)
                };
            } catch (RuntimeException | LinkageError ignored) {
                return NO_FACES;
            }
        }
    }

    private TopFace[] modelTopFaces(
            BlockState state, long seed, RandomSource random, List<BlockStateModelPart> parts) {
        parts.clear();
        FluidModel fluid = fluidModel(state);
        if (fluid != null) {
            TextureAtlasSprite sprite = fluid.stillMaterial().sprite();
            return new TopFace[] {
                square(0, 0, 1, 1, sprite, fluid.tintSource() != null ? 0 : -1, 14.0f / 16.0f)
            };
        }
        random.setSeed(seed);
        models.get(state).collectParts(random, parts);
        List<TopFace> faces = new ArrayList<>();
        boolean anyQuad = false;
        for (BlockStateModelPart part : parts) {
            for (BakedQuad quad : part.getQuads(Direction.UP)) {
                faces.add(topFace(quad));
                anyQuad = true;
            }
            for (BakedQuad quad : part.getQuads(null)) {
                anyQuad = true;
                if (quad.direction() == Direction.UP) faces.add(topFace(quad));
            }
            if (!anyQuad) {
                for (Direction direction : DIRECTIONS) {
                    if (!part.getQuads(direction).isEmpty()) anyQuad = true;
                }
            }
        }
        if (!anyQuad && state.hasBlockEntity()) {
            // Drawn by a block entity renderer: the top of its outline box, particle textured.
            try {
                VoxelShape shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                if (!shape.isEmpty()) {
                    AABB box = shape.bounds();
                    faces.add(
                            square(
                                    (float) box.minX,
                                    (float) box.minZ,
                                    (float) box.maxX,
                                    (float) box.maxZ,
                                    models.get(state).particleMaterial().sprite(),
                                    -1,
                                    (float) box.maxY));
                }
            } catch (RuntimeException ignored) {
                // No usable shape without a level: nothing drawn from above.
            }
        }
        if (faces.isEmpty()) return NO_FACES;
        faces.sort((a, b) -> Float.compare(a.height(), b.height()));
        return faces.toArray(TopFace[]::new);
    }

    private static TopFace topFace(BakedQuad quad) {
        float[] corners = new float[16];
        float height = 0;
        for (int v = 0; v < 4; v++) {
            Vector3fc p = quad.position(v);
            long uv = quad.packedUV(v);
            corners[v * 4] = p.x();
            corners[v * 4 + 1] = p.z();
            corners[v * 4 + 2] = UVPair.unpackU(uv);
            corners[v * 4 + 3] = UVPair.unpackV(uv);
            height = Math.max(height, p.y());
        }
        return new TopFace(
                wind(corners),
                quad.materialInfo().tintIndex(),
                height,
                quad.materialInfo().sprite());
    }

    private static TopFace square(
            float x0,
            float z0,
            float x1,
            float z1,
            TextureAtlasSprite sprite,
            int tintIndex,
            float height) {
        float u0 = sprite.getU(x0), u1 = sprite.getU(x1);
        float v0 = sprite.getV(z0), v1 = sprite.getV(z1);
        return new TopFace(
                new float[] {x0, z0, u0, v0, x0, z1, u0, v1, x1, z1, u1, v1, x1, z0, u1, v0},
                tintIndex,
                height,
                sprite);
    }

    private static double signedArea2(float[] c) {
        double area = 0;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) & 3;
            area += c[i * 4] * c[j * 4 + 1] - c[j * 4] * c[i * 4 + 1];
        }
        return area;
    }

    /**
     * Orders corners the way the GUI draws front faces (counter-clockwise on screen, where z points
     * down), reversing them when needed.
     */
    private static float[] wind(float[] c) {
        if (signedArea2(c) <= 0) return c;
        float[] r = new float[16];
        for (int i = 0; i < 4; i++) System.arraycopy(c, (3 - i) * 4, r, i * 4, 4);
        return r;
    }

    /** Area of the block's top covered by the faces, 0 to 1. */
    private static float area(TopFace[] faces) {
        double sum = 0;
        for (TopFace face : faces) sum += Math.abs(signedArea2(face.corners())) * 0.5;
        return (float) Math.min(1.0, sum);
    }

    /**
     * Area of the block's top covered by the faces' opaque pixels, 0 to 1: a bed of petals covers
     * the whole block with faces, but only the petals in their texture hide the ground. Reads the
     * sprites, so only while building (render thread).
     */
    private static float coverage(TopFace[] faces, Map<OpacityKey, Float> opacities) {
        double sum = 0;
        for (TopFace face : faces) {
            sum += Math.abs(signedArea2(face.corners())) * 0.5 * opacity(face, opacities);
        }
        return (float) Math.min(1.0, sum);
    }

    /** A sprite's pixel rectangle {@code [x0, x1) × [y0, y1)}. */
    private record OpacityKey(TextureAtlasSprite sprite, int x0, int y0, int x1, int y1) {}

    /** Share of the pixels a face's UVs cover in its sprite that are not fully transparent. */
    private static float opacity(TopFace face, Map<OpacityKey, Float> opacities) {
        TextureAtlasSprite sprite = face.sprite();
        if (sprite == null) return 1.0f;
        float du = sprite.getU1() - sprite.getU0();
        float dv = sprite.getV1() - sprite.getV0();
        if (du <= 0 || dv <= 0) return 1.0f;
        float[] c = face.corners();
        float minU = Float.MAX_VALUE, maxU = -Float.MAX_VALUE;
        float minV = Float.MAX_VALUE, maxV = -Float.MAX_VALUE;
        for (int v = 0; v < 4; v++) {
            minU = Math.min(minU, c[v * 4 + 2]);
            maxU = Math.max(maxU, c[v * 4 + 2]);
            minV = Math.min(minV, c[v * 4 + 3]);
            maxV = Math.max(maxV, c[v * 4 + 3]);
        }
        int w = sprite.contents().width();
        int h = sprite.contents().height();
        int x0 = Math.clamp((int) Math.floor((minU - sprite.getU0()) / du * w + 1e-3), 0, w - 1);
        int x1 = Math.clamp((int) Math.ceil((maxU - sprite.getU0()) / du * w - 1e-3), x0 + 1, w);
        int y0 = Math.clamp((int) Math.floor((minV - sprite.getV0()) / dv * h + 1e-3), 0, h - 1);
        int y1 = Math.clamp((int) Math.ceil((maxV - sprite.getV0()) / dv * h - 1e-3), y0 + 1, h);
        return opacities.computeIfAbsent(
                new OpacityKey(sprite, x0, y0, x1, y1), BlockAppearance::opaqueShare);
    }

    private static float opaqueShare(OpacityKey key) {
        try {
            NativeImage image =
                    ((SpriteContentsAccessor) (Object) key.sprite().contents())
                            .pocket$originalImage();
            int opaque = 0, count = 0;
            for (int y = key.y0(); y < Math.min(key.y1(), image.getHeight()); y++) {
                for (int x = key.x0(); x < Math.min(key.x1(), image.getWidth()); x++) {
                    count++;
                    if (image.getPixel(x, y) >>> 24 != 0) opaque++;
                }
            }
            return count == 0 ? 1.0f : (float) opaque / count;
        } catch (RuntimeException exception) {
            return 1.0f;
        }
    }

    private static @Nullable TextureAtlasSprite spriteOrNull(Minecraft minecraft, String path) {
        try {
            return minecraft
                    .getAtlasManager()
                    .getAtlasOrThrow(AtlasIds.BLOCKS)
                    .getSprite(Identifier.withDefaultNamespace(path));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private @Nullable FluidModel fluidModel(BlockState state) {
        FluidState fluid = state.getFluidState();
        if (fluid.isEmpty() || state.getRenderShape() != RenderShape.INVISIBLE) {
            return null;
        }
        return fluids.get(fluid);
    }

    private @Nullable BakedQuad topQuad(
            BlockState state, RandomSource random, List<BlockStateModelPart> parts) {
        parts.clear();
        random.setSeed(MODEL_SEED);
        models.get(state).collectParts(random, parts);
        BakedQuad best = null;
        for (BlockStateModelPart part : parts) {
            for (BakedQuad quad : part.getQuads(Direction.UP)) return quad;
            for (BakedQuad quad : part.getQuads(null)) {
                if (quad.direction() == Direction.UP) return quad;
                if (best == null) best = quad;
            }
        }
        if (best != null) return best;
        for (BlockStateModelPart part : parts) {
            for (Direction direction : DIRECTIONS) {
                List<BakedQuad> faces = part.getQuads(direction);
                if (!faces.isEmpty()) return faces.getFirst();
            }
        }
        return null;
    }

    /**
     * The petal color of a flower sprite: the average of its vivid or white pixels when they are a
     * small part of the sprite (a flower head on a green stem), else 0.
     */
    private static int petalColor(TextureAtlasSprite sprite) {
        try {
            NativeImage image =
                    ((SpriteContentsAccessor) (Object) sprite.contents()).pocket$originalImage();
            int width = Math.min(sprite.contents().width(), image.getWidth());
            int height = Math.min(sprite.contents().height(), image.getHeight());
            long r = 0, g = 0, b = 0;
            int opaque = 0, count = 0;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int argb = image.getPixel(x, y);
                    if ((argb >>> 24) < 128) continue;
                    opaque++;
                    int pr = (argb >>> 16) & 0xFF, pg = (argb >>> 8) & 0xFF, pb = argb & 0xFF;
                    int max = Math.max(pr, Math.max(pg, pb));
                    int min = Math.min(pr, Math.min(pg, pb));
                    boolean green = pg >= pr && pg >= pb && max - min > 12;
                    boolean vivid = max >= 120 && (max - min) >= 0.4 * max;
                    boolean white = min >= 170;
                    if (green || !(vivid || white)) continue;
                    r += pr;
                    g += pg;
                    b += pb;
                    count++;
                }
            }
            if (opaque == 0 || count < opaque * 0.05 || count > opaque * 0.6) return 0;
            return 0xFF000000
                    | (int) (r / count) << 16
                    | (int) (g / count) << 8
                    | (int) (b / count);
        } catch (RuntimeException exception) {
            return 0;
        }
    }

    /** Alpha-weighted average color of a sprite's first frame, as opaque ARGB. */
    private static int averageColor(TextureAtlasSprite sprite) {
        try {
            return averagePixels(
                    ((SpriteContentsAccessor) (Object) sprite.contents()).pocket$originalImage(),
                    sprite);
        } catch (RuntimeException exception) {
            // A released or unreadable image: a neutral gray rather than no color at all.
            return 0xFF808080;
        }
    }

    /** Average opacity of a sprite's pixels, 0 to 1 (1 when it cannot be read). */
    private static float averageAlpha(TextureAtlasSprite sprite) {
        try {
            NativeImage image =
                    ((SpriteContentsAccessor) (Object) sprite.contents()).pocket$originalImage();
            int width = Math.min(sprite.contents().width(), image.getWidth());
            int height = Math.min(sprite.contents().height(), image.getHeight());
            long sum = 0;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) sum += image.getPixel(x, y) >>> 24;
            }
            return width * height == 0 ? 1.0f : sum / (255.0f * width * height);
        } catch (RuntimeException exception) {
            return 1.0f;
        }
    }

    private static int averagePixels(NativeImage image, TextureAtlasSprite sprite) {
        int width = Math.min(sprite.contents().width(), image.getWidth());
        int height = Math.min(sprite.contents().height(), image.getHeight());
        long r = 0, g = 0, b = 0, weight = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = image.getPixel(x, y);
                int a = argb >>> 24;
                if (a == 0) continue;
                r += (long) ((argb >>> 16) & 0xFF) * a;
                g += (long) ((argb >>> 8) & 0xFF) * a;
                b += (long) (argb & 0xFF) * a;
                weight += a;
            }
        }
        if (weight == 0) return 0xFF808080;
        return 0xFF000000 | (int) (r / weight) << 16 | (int) (g / weight) << 8 | (int) (b / weight);
    }

    // ---------------------------------------------------------------------------------------
    // Tints
    // ---------------------------------------------------------------------------------------

    private static final ThreadLocal<SingleBiomeGetter> GETTERS =
            ThreadLocal.withInitial(SingleBiomeGetter::new);

    /** ARGB tint of a block state's tint layer in a biome, or white when untinted. Thread-safe. */
    public int tintColor(int stateId, int tintIndex, int biomeId, int x, int y, int z) {
        if (tintIndex < 0) return 0xFFFFFFFF;
        if (testTint != null) return testTint.tint(stateId, tintIndex, biomeId, x, y, z);
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        if (state == null) return 0xFFFFFFFF;
        BlockTintSource source;
        FluidModel fluid =
                stateId > 0 && stateId < stateCount && this.fluid[stateId]
                        ? fluidModel(state)
                        : null;
        if (fluid != null) {
            source = fluid.tintSource();
        } else {
            source = blockColors.getTintSource(state, tintIndex);
        }
        return sourceColor(source, state, biomeId, x, y, z);
    }

    private int sourceColor(
            @Nullable BlockTintSource source, BlockState state, int biomeId, int x, int y, int z) {
        if (source == null) return 0xFFFFFFFF;
        Registry<Biome> registry = biomes;
        Biome biome = registry == null || biomeId < 0 ? null : registry.byId(biomeId);
        try {
            int color;
            if (biome == null) {
                color = source.color(state);
            } else {
                SingleBiomeGetter getter = GETTERS.get();
                getter.biome = biome;
                getter.state = state;
                getter.pos.set(x, y, z);
                try {
                    color = source.colorInWorld(state, getter, getter.pos);
                } finally {
                    // Worker threads outlive the world; don't keep its biomes reachable.
                    getter.biome = null;
                    getter.state = Blocks.AIR.defaultBlockState();
                }
            }
            return color == -1 ? 0xFFFFFFFF : color | 0xFF000000;
        } catch (RuntimeException | LinkageError exception) {
            return 0xFFFFFFFF;
        }
    }

    /** A level holding one biome everywhere, enough for block tint sources. */
    private static final class SingleBiomeGetter implements BlockAndTintGetter {
        @Nullable Biome biome;
        BlockState state = Blocks.AIR.defaultBlockState();
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        @Override
        public CardinalLighting cardinalLighting() {
            return CardinalLighting.DEFAULT;
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return LevelLightEngine.EMPTY;
        }

        @Override
        public int getBlockTint(BlockPos pos, ColorResolver color) {
            return color.getColor(biome, pos.getX(), pos.getZ());
        }

        @Override
        public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            return state;
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return Fluids.EMPTY.defaultFluidState();
        }

        @Override
        public int getHeight() {
            return 384;
        }

        @Override
        public int getMinY() {
            return -64;
        }
    }

    // ---------------------------------------------------------------------------------------
    // 3D appearance
    // ---------------------------------------------------------------------------------------

    private static final VoxelMeshBuilder.Quad[][] NO_VARIANTS = {VoxelMeshBuilder.NO_QUADS};

    /**
     * Follows the game's leaves option: with cutout leaves off, leaves draw opaque and hide their
     * faces against each other, like the game. Returns whether the setting changed.
     */
    public boolean setCutoutLeaves(boolean cutout) {
        boolean changed = cutoutLeaves != cutout;
        cutoutLeaves = cutout;
        return changed;
    }

    @Override
    public VoxelMeshBuilder.Quad[] quads(int stateId) {
        return variants(stateId)[0];
    }

    @Override
    public VoxelMeshBuilder.Quad[] quads(int stateId, int x, int y, int z) {
        VoxelMeshBuilder.Quad[][] variants = variants(stateId);
        return variants.length == 1 ? variants[0] : variants[variantIndex(x, y, z)];
    }

    /** Per-position model variant, like the game picks one from each block's position seed. */
    static int variantIndex(int x, int y, int z) {
        long h = (long) (x * 3129871) ^ (long) z * 116129781L ^ (long) y;
        h = h * h * 42317861L + h * 11L;
        return (int) (h >> 16) & (VARIANTS - 1);
    }

    /** Whether a state's look is complete (block entity models baked when it has one). */
    boolean prepared(int stateId) {
        return stateId <= 0
                || stateId >= stateCount
                || (flags[stateId] & ENTITY) == 0
                || entityQuads.get(stateId) != null;
    }

    private VoxelMeshBuilder.Quad[][] variants(int stateId) {
        if (stateId <= 0 || stateId >= stateCount) return NO_VARIANTS;
        VoxelMeshBuilder.Quad[][] cached = quads.get(stateId);
        if (cached != null) return cached;
        boolean ready = prepared(stateId);
        VoxelMeshBuilder.Quad[] entity = entityQuads.get(stateId);
        VoxelMeshBuilder.Quad[][] built =
                buildVariants(stateId, entity == null ? VoxelMeshBuilder.NO_QUADS : entity);
        // Block entities are only cached once their models were baked on the render thread.
        if (!ready) return built;
        quads.compareAndSet(stateId, null, built);
        return quads.get(stateId);
    }

    /**
     * The model quads of every random variant of a state (one entry when it has no variants), plus
     * its block entity's baked model.
     */
    private VoxelMeshBuilder.Quad[][] buildVariants(int stateId, VoxelMeshBuilder.Quad[] entity) {
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        if (state == null || state.isAir()) return NO_VARIANTS;
        try {
            return modelVariants(state, entity);
        } catch (RuntimeException | LinkageError error) {
            blockFailed(state, "3D model", error);
            // Its block entity's models, else its outline box in its particle texture.
            List<VoxelMeshBuilder.Quad> fallback = new ArrayList<>(List.of(entity));
            if (fallback.isEmpty()) {
                try {
                    addParticleBox(state, fallback);
                } catch (RuntimeException | LinkageError ignored) {
                    fallback.clear();
                }
            }
            return fallback.isEmpty()
                    ? NO_VARIANTS
                    : new VoxelMeshBuilder.Quad[][] {
                        fallback.toArray(VoxelMeshBuilder.Quad[]::new)
                    };
        }
    }

    private VoxelMeshBuilder.Quad[][] modelVariants(
            BlockState state, VoxelMeshBuilder.Quad[] entity) {
        boolean model = state.getRenderShape() == RenderShape.MODEL;
        List<BlockStateModelPart> parts = new ArrayList<>();
        RandomSource random = RandomSource.create();
        List<List<BlockStateModelPart>> seen = new ArrayList<>();
        List<VoxelMeshBuilder.Quad[]> built = new ArrayList<>();
        VoxelMeshBuilder.Quad[][] variants = new VoxelMeshBuilder.Quad[VARIANTS][];
        for (int i = 0; i < (model ? VARIANTS : 1); i++) {
            parts.clear();
            if (model) {
                random.setSeed(MODEL_SEED + i * 0x9E3779B97F4A7C15L);
                models.get(state).collectParts(random, parts);
            }
            int match = -1;
            for (int k = 0; k < seen.size() && match < 0; k++) {
                if (sameParts(seen.get(k), parts)) match = k;
            }
            if (match >= 0) {
                variants[i] = built.get(match);
                continue;
            }
            VoxelMeshBuilder.Quad[] quads = convertParts(state, parts, entity);
            seen.add(List.copyOf(parts));
            built.add(quads);
            variants[i] = quads;
        }
        return built.size() == 1 ? new VoxelMeshBuilder.Quad[][] {built.getFirst()} : variants;
    }

    private VoxelMeshBuilder.Quad[] convertParts(
            BlockState state, List<BlockStateModelPart> parts, VoxelMeshBuilder.Quad[] entity) {
        List<VoxelMeshBuilder.Quad> out = new ArrayList<>();
        for (BlockStateModelPart part : parts) {
            for (Direction direction : DIRECTIONS) {
                for (BakedQuad quad : part.getQuads(direction)) {
                    out.add(convert(quad, direction.ordinal()));
                }
            }
            for (BakedQuad quad : part.getQuads(null)) out.add(convert(quad, -1));
        }
        Collections.addAll(out, entity);
        if (out.isEmpty() && state.hasBlockEntity()) {
            // Block entities whose renderer could not be baked: a box of their outline shape
            // with the block's particle texture.
            addParticleBox(state, out);
        }
        return out.isEmpty()
                ? VoxelMeshBuilder.NO_QUADS
                : out.toArray(VoxelMeshBuilder.Quad[]::new);
    }

    static int layer(ChunkSectionLayer layer) {
        return switch (layer) {
            case SOLID -> VoxelMeshBuilder.LAYER_SOLID;
            case CUTOUT -> VoxelMeshBuilder.LAYER_CUTOUT;
            case TRANSLUCENT -> VoxelMeshBuilder.LAYER_TRANSLUCENT;
        };
    }

    private static VoxelMeshBuilder.Quad convert(BakedQuad quad, int cullFace) {
        float[] pos = new float[12];
        float[] uv = new float[8];
        for (int v = 0; v < 4; v++) {
            Vector3fc p = quad.position(v);
            pos[v * 3] = p.x();
            pos[v * 3 + 1] = p.y();
            pos[v * 3 + 2] = p.z();
            long packed = quad.packedUV(v);
            uv[v * 2] = UVPair.unpackU(packed);
            uv[v * 2 + 1] = UVPair.unpackV(packed);
        }
        BakedQuad.MaterialInfo info = quad.materialInfo();
        return new VoxelMeshBuilder.Quad(
                pos,
                uv,
                info.tintIndex(),
                info.shade(),
                quad.direction().ordinal(),
                cullFace,
                layer(info.layer()),
                MapTextures.slot(info.sprite().atlasLocation()),
                -1);
    }

    /**
     * Bakes the models a block entity renderer draws for a state (chests, shulker boxes, banners,
     * skulls, bells...) into quads, by running the game's renderer for a block entity placed at the
     * origin and capturing what it submits. Render thread only: renderers share their models with
     * the world.
     */
    @Override
    public void prepare(int stateId) {
        if (prepared(stateId)) return;
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        entityQuads.set(stateId, BlockEntityCapture.capture(state));
    }

    private void addParticleBox(BlockState state, List<VoxelMeshBuilder.Quad> out) {
        VoxelShape shape;
        try {
            shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        } catch (RuntimeException exception) {
            return;
        }
        if (shape.isEmpty()) return;
        AABB box = shape.bounds();
        TextureAtlasSprite sprite = models.get(state).particleMaterial().sprite();
        float x0 = (float) box.minX, y0 = (float) box.minY, z0 = (float) box.minZ;
        float x1 = (float) box.maxX, y1 = (float) box.maxY, z1 = (float) box.maxZ;
        float u0 = sprite.getU0(), v0 = sprite.getV0(), u1 = sprite.getU1(), v1 = sprite.getV1();
        float[] uv = {u0, v0, u0, v1, u1, v1, u1, v0};
        int texture = MapTextures.slot(sprite.atlasLocation());
        out.add(
                face(
                        new float[] {x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0},
                        uv,
                        1,
                        y1 >= 1 ? 1 : -1,
                        texture));
        out.add(
                face(
                        new float[] {x0, y0, z1, x0, y0, z0, x1, y0, z0, x1, y0, z1},
                        uv,
                        0,
                        y0 <= 0 ? 0 : -1,
                        texture));
        out.add(
                face(
                        new float[] {x1, y1, z0, x1, y0, z0, x0, y0, z0, x0, y1, z0},
                        uv,
                        2,
                        z0 <= 0 ? 2 : -1,
                        texture));
        out.add(
                face(
                        new float[] {x0, y1, z1, x0, y0, z1, x1, y0, z1, x1, y1, z1},
                        uv,
                        3,
                        z1 >= 1 ? 3 : -1,
                        texture));
        out.add(
                face(
                        new float[] {x0, y1, z0, x0, y0, z0, x0, y0, z1, x0, y1, z1},
                        uv,
                        4,
                        x0 <= 0 ? 4 : -1,
                        texture));
        out.add(
                face(
                        new float[] {x1, y1, z1, x1, y0, z1, x1, y0, z0, x1, y1, z0},
                        uv,
                        5,
                        x1 >= 1 ? 5 : -1,
                        texture));
    }

    private static VoxelMeshBuilder.Quad face(
            float[] pos, float[] uv, int direction, int cull, int texture) {
        return new VoxelMeshBuilder.Quad(
                pos, uv, -1, true, direction, cull, VoxelMeshBuilder.LAYER_CUTOUT, texture, -1);
    }

    @Override
    public VoxelMeshBuilder.@Nullable Fluid fluid(int stateId) {
        return stateId > 0 && stateId < stateCount ? fluidLooks[stateId] : null;
    }

    @Override
    public boolean faceVisible(int stateId, int neighborId, int face) {
        if (neighborId <= 0 || neighborId >= stateCount) return true;
        if (!cutoutLeaves
                && stateId > 0
                && stateId < stateCount
                && (flags[stateId] & LEAVES) != 0
                && (flags[neighborId] & LEAVES) != 0) {
            return false;
        }
        // The game's first test, from the table: a neighbor whose side toward the face is the
        // whole block face hides it. Most faces of buried blocks end here.
        if ((fullSides[neighborId] & (1 << (face ^ 1))) != 0) return false;
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        BlockState neighbor = Block.BLOCK_STATE_REGISTRY.byId(neighborId);
        if (state == null || neighbor == null) return true;
        try {
            return Block.shouldRenderFace(state, neighbor, DIRECTIONS[face]);
        } catch (RuntimeException | LinkageError error) {
            blockFailed(state, "face culling", error);
            return true;
        }
    }

    @Override
    public boolean fluidFaceOccluded(int stateId, int face, float height) {
        if (stateId <= 0 || stateId >= stateCount) return false;
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        if (state == null) return false;
        Direction direction = DIRECTIONS[face];
        try {
            VoxelShape occluder = state.getFaceOcclusionShape(direction.getOpposite());
            if (occluder == Shapes.empty()) return false;
            if (occluder == Shapes.block()) return direction != Direction.UP || height >= 1.0f;
            return Shapes.blockOccludes(
                    Shapes.box(0.0, 0.0, 0.0, 1.0, height, 1.0), occluder, direction);
        } catch (RuntimeException | LinkageError error) {
            blockFailed(state, "fluid face culling", error);
            return false;
        }
    }

    @Override
    public boolean solid(int stateId) {
        return stateId > 0 && stateId < stateCount && (flags[stateId] & SOLID) != 0;
    }

    @Override
    public boolean blocksMotion(int stateId) {
        return stateId > 0 && stateId < stateCount && (flags[stateId] & BLOCKS_MOTION) != 0;
    }

    @Override
    public boolean fluidOverlay(int stateId) {
        return stateId > 0 && stateId < stateCount && (flags[stateId] & FLUID_OVERLAY) != 0;
    }

    @Override
    public boolean ambientOccluder(int stateId) {
        return stateId > 0 && stateId < stateCount && (flags[stateId] & AO_OCCLUDER) != 0;
    }

    @Override
    public boolean ambientOcclusion(int stateId) {
        return stateId > 0 && stateId < stateCount && (flags[stateId] & NO_AO) == 0;
    }

    @Override
    public boolean forceOpaque(int stateId) {
        return !cutoutLeaves
                && stateId > 0
                && stateId < stateCount
                && (flags[stateId] & LEAVES) != 0;
    }

    @Override
    public boolean offset(int stateId, int x, int y, int z, float[] out) {
        if (stateId <= 0 || stateId >= stateCount || (flags[stateId] & OFFSET) == 0) return false;
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        if (state == null) return false;
        Vec3 offset;
        try {
            offset = state.getOffset(new BlockPos(x, y, z));
        } catch (RuntimeException | LinkageError error) {
            blockFailed(state, "model offset", error);
            return false;
        }
        out[0] = (float) offset.x;
        out[1] = (float) offset.y;
        out[2] = (float) offset.z;
        return true;
    }

    @Override
    public int tint(int stateId, int tintIndex, int biomeId, int x, int y, int z) {
        return tintColor(stateId, tintIndex, biomeId, x, y, z);
    }

    @Override
    public int fluidTint(int stateId, int biomeId, int x, int y, int z) {
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        if (state == null) return 0xFFFFFFFF;
        FluidState fluid = state.getFluidState();
        FluidModel model = fluid.isEmpty() ? null : fluids.get(fluid);
        return model == null
                ? 0xFFFFFFFF
                : sourceColor(model.tintSource(), state, biomeId, x, y, z);
    }

    @Override
    public float @Nullable [] faceUv(int stateId, int face) {
        if (stateId <= 0 || stateId >= stateCount) return null;
        return faces(stateId)[face];
    }

    @Override
    public int faceTintIndex(int stateId, int face) {
        if (stateId <= 0 || stateId >= stateCount) return -1;
        for (VoxelMeshBuilder.Quad quad : quads(stateId)) {
            if (quad.direction() == face && quad.texture() == MapTextures.BLOCKS) {
                return quad.tintIndex();
            }
        }
        return topTintIndex(stateId);
    }

    @Override
    public float[] plainUv() {
        return plainUv;
    }

    /** Per face block-atlas uv rectangles (indexed by {@link Direction#ordinal()}). */
    private float[][] faces(int stateId) {
        float[][] cached = faceUvs.get(stateId);
        if (cached != null) return cached;
        float[][] faces = new float[6][];
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        if (state != null && !state.isAir()) {
            FluidModel fluid = fluidModel(state);
            if (fluid != null) {
                float[] still = rect(fluid.stillMaterial().sprite());
                for (int f = 0; f < 6; f++) faces[f] = still;
            } else {
                for (VoxelMeshBuilder.Quad quad : quads(stateId)) {
                    if (quad.texture() == MapTextures.BLOCKS && faces[quad.direction()] == null) {
                        faces[quad.direction()] = bounds(quad.uv());
                    }
                }
                float[] fallback = faces[Direction.UP.ordinal()];
                if (fallback == null) {
                    TextureAtlasSprite sprite = topSprite(stateId);
                    fallback = sprite == null ? null : rect(sprite);
                }
                for (int f = 0; f < 6; f++) {
                    if (faces[f] == null) faces[f] = fallback;
                }
            }
        }
        if (!prepared(stateId)) return faces;
        faceUvs.compareAndSet(stateId, null, faces);
        return faceUvs.get(stateId);
    }

    private static float[] rect(TextureAtlasSprite sprite) {
        return new float[] {sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV1()};
    }

    private static float[] bounds(float[] uv) {
        float u0 = Float.MAX_VALUE,
                v0 = Float.MAX_VALUE,
                u1 = -Float.MAX_VALUE,
                v1 = -Float.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            u0 = Math.min(u0, uv[i * 2]);
            u1 = Math.max(u1, uv[i * 2]);
            v0 = Math.min(v0, uv[i * 2 + 1]);
            v1 = Math.max(v1, uv[i * 2 + 1]);
        }
        return new float[] {u0, v0, u1, v1};
    }
}
