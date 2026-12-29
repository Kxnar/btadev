package dev.btadev.mixin;

import dev.btadev.Frames;
import net.minecraft.client.option.OptionImmersiveMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Leave renderHand's framebuffer resolve intact even when capturing the scene alone. */
@Mixin(value = OptionImmersiveMode.class, remap = false)
abstract class VisibilityMixin {
    @Inject(
            method = {"drawHand", "drawOutline"},
            at = @At("HEAD"),
            cancellable = true)
    private void btadev$hide(CallbackInfoReturnable<Boolean> ci) {
        if (Frames.worldOnly()) ci.setReturnValue(false);
    }
}
