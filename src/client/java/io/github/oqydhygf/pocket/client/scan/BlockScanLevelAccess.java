package io.github.oqydhygf.pocket.client.scan;

import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;

public interface BlockScanLevelAccess {
    boolean pocket$deferScanUpdate();

    BlockStatePredictionHandler pocket$predictionHandler();
}
