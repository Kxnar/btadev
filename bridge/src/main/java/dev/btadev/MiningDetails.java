package dev.btadev;

import net.minecraft.core.world.pos.TilePosc;

public interface MiningDetails {
    TilePosc btadev$mining();
    float btadev$destroyProgress();
    int btadev$miningTicks();
}
