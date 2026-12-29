package dev.btadev.mixin;

import dev.btadev.MiningDetails;
import net.minecraft.client.player.controller.PlayerController;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = PlayerController.class, remap = false)
abstract class MiningAccess implements MiningDetails {
    @Shadow protected TilePosc mining;
    @Shadow protected float destroyProgress;
    @Unique private int btadev$miningTicks;

    // Count actual progress updates, including when the player's speed changes mid-dig.
    @Inject(
            method = "continueDestroyBlock",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/controller/PlayerController;"
                    + "playDigSound(Lnet/minecraft/core/block/Block;Lnet/minecraft/core/world/pos/TilePosc;)V"))
    private void btadev$countMiningTick(CallbackInfo ci) {
        btadev$miningTicks = destroyProgress == 0 ? 1 : btadev$miningTicks + 1;
    }

    public TilePosc btadev$mining() {
        return mining;
    }

    public float btadev$destroyProgress() {
        return destroyProgress;
    }

    public int btadev$miningTicks() {
        return btadev$miningTicks;
    }
}
