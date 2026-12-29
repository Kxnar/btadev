package dev.btadev.mixin;

import dev.btadev.Actions;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(value = Minecraft.class, remap = false)
abstract class MiningMixin {
    // BTA resets destroyProgress whenever mineBlocks receives false. Hold only on the original target.
    @ModifyVariable(method = "mineBlocks", at = @At("HEAD"), argsOnly = true)
    private boolean btadev$mining(boolean pressed) {
        return Actions.mining(pressed);
    }
}
