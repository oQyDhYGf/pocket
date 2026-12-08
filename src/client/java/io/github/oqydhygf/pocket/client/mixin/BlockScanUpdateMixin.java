package io.github.oqydhygf.pocket.client.mixin;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.scan.BlockScanLevelAccess;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class BlockScanUpdateMixin {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void pocket$unmarkChangedBlock(
            BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<BlockState> result) {
        BlockState before = result.getReturnValue();
        if (before != null
                && ((LevelChunk) (Object) this).getLevel() instanceof ClientLevel level) {
            if (PocketClient.map() != null) {
                PocketClient.map().blockChanged(level, pos);
            }
            if (PocketClient.scans() != null
                    && !((BlockScanLevelAccess) level).pocket$deferScanUpdate()) {
                PocketClient.scans().blockChanged(level, pos, before, state);
            }
        }
    }
}
