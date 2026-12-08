package io.github.oqydhygf.pocket.client.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.scan.BlockScanLevelAccess;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ClientLevel.class)
public abstract class ClientLevelScanMixin implements BlockScanLevelAccess {
    @Shadow @Final private BlockStatePredictionHandler blockStatePredictionHandler;
    @Unique private int pocket$serverUpdates;

    @Override
    public boolean pocket$deferScanUpdate() {
        return pocket$serverUpdates > 0 || blockStatePredictionHandler.isPredicting();
    }

    @Override
    public BlockStatePredictionHandler pocket$predictionHandler() {
        return blockStatePredictionHandler;
    }

    /**
     * Like vanilla, remembers the server's state only when the prediction changed the block: an
     * unchanged block is never acknowledged, so its entry would never be cleared.
     */
    @WrapMethod(method = "setBlock")
    private boolean pocket$rememberPrediction(
            BlockPos pos, BlockState state, int flags, int limit, Operation<Boolean> original) {
        ClientLevel level = (ClientLevel) (Object) this;
        BlockState before =
                blockStatePredictionHandler.isPredicting() && PocketClient.scans() != null
                        ? level.getBlockState(pos)
                        : null;
        boolean changed = original.call(pos, state, flags, limit);
        if (changed && before != null && PocketClient.scans() != null)
            PocketClient.scans().predictionStarted(level, pos, before);
        return changed;
    }

    /** The count is restored in finally: a stuck count would stop scans seeing local edits. */
    @WrapMethod(method = "setServerVerifiedBlockState")
    private void pocket$observeServerState(
            BlockPos pos, BlockState state, int flags, Operation<Void> original) {
        pocket$serverUpdates++;
        try {
            if (PocketClient.scans() != null)
                PocketClient.scans().serverBlockChanged((ClientLevel) (Object) this, pos, state);
            original.call(pos, state, flags);
        } finally {
            pocket$serverUpdates--;
        }
    }

    @WrapMethod(method = "syncBlockState")
    private void pocket$observeAcknowledgement(
            BlockPos pos, BlockState state, Vec3 playerPos, Operation<Void> original) {
        pocket$serverUpdates++;
        try {
            if (PocketClient.scans() != null) {
                PocketClient.scans().serverBlockChanged((ClientLevel) (Object) this, pos, state);
                PocketClient.scans().predictionEnded((ClientLevel) (Object) this, pos);
            }
            original.call(pos, state, playerPos);
        } finally {
            pocket$serverUpdates--;
        }
    }
}
