package io.github.oqydhygf.pocket.client.encyclopedia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class BlockCodeInspectorTest {
    abstract static class MovingParent extends BlockBehaviour {
        MovingParent() {
            super(null);
        }

        @Override
        protected void entityInside(
                BlockState state,
                Level level,
                BlockPos pos,
                Entity entity,
                InsideBlockEffectApplier effects,
                boolean precise) {
            entity.setDeltaMovement(Vec3.ZERO);
        }
    }

    abstract static class InertChild extends MovingParent {
        @Override
        protected void entityInside(
                BlockState state,
                Level level,
                BlockPos pos,
                Entity entity,
                InsideBlockEffectApplier effects,
                boolean precise) {}
    }

    abstract static class SuperChild extends MovingParent {
        @Override
        protected void entityInside(
                BlockState state,
                Level level,
                BlockPos pos,
                Entity entity,
                InsideBlockEffectApplier effects,
                boolean precise) {
            super.entityInside(state, level, pos, entity, effects, precise);
        }
    }

    abstract static class HelperBlock extends BlockBehaviour {
        HelperBlock() {
            super(null);
        }

        @Override
        protected void entityInside(
                BlockState state,
                Level level,
                BlockPos pos,
                Entity entity,
                InsideBlockEffectApplier effects,
                boolean precise) {
            Helper.slow(entity);
        }

        void neighborChanged(String unrelated) {}
    }

    static class Helper {
        static void slow(Entity entity) {
            entity.setDeltaMovement(Vec3.ZERO);
        }
    }

    interface UnknownHelper {
        void apply(Entity entity);
    }

    abstract static class UncertainBlock extends HelperBlock {
        UnknownHelper helper;

        @Override
        protected void entityInside(
                BlockState state,
                Level level,
                BlockPos pos,
                Entity entity,
                InsideBlockEffectApplier effects,
                boolean precise) {
            helper.apply(entity);
        }
    }

    abstract static class LambdaBlock extends HelperBlock {
        @Override
        protected void entityInside(
                BlockState state,
                Level level,
                BlockPos pos,
                Entity entity,
                InsideBlockEffectApplier effects,
                boolean precise) {
            Runnable effect = () -> entity.setDeltaMovement(Vec3.ZERO);
            effect.run();
        }
    }

    @Test
    void unresolvedDispatchIsUncertainAndSyntheticLambdaBodiesAreTraversed() {
        var result = new BlockCodeInspector().inspect(UncertainBlock.class);
        assertFalse(result.changesMovement());
        assertFalse(result.readable());
        assertTrue(new BlockCodeInspector().inspect(LambdaBlock.class).changesMovement());
    }

    @Test
    void anEmptyOverrideDoesNotInheritTheParentsMovementEffect() {
        var result = new BlockCodeInspector().inspect(InertChild.class);
        assertFalse(result.changesMovement());
        assertTrue(result.readable());
    }

    @Test
    void explicitSuperCallsKeepTheirMovementEffect() {
        assertTrue(new BlockCodeInspector().inspect(SuperChild.class).changesMovement());
    }

    @Test
    void externalHelpersAreFollowedAndUnrelatedOverloadsAreIgnored() {
        var result = new BlockCodeInspector().inspect(HelperBlock.class);
        assertTrue(result.changesMovement());
        assertTrue(result.readable());
        assertEquals("", result.neighbor());
    }
}
