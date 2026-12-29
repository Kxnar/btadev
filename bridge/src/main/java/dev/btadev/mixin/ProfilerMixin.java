package dev.btadev.mixin;

import dev.btadev.Trace;
import net.minecraft.core.util.debug.Debug;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Debug.class, remap = false)
abstract class ProfilerMixin {
    @Inject(method = "push", at = @At("HEAD"))
    private static void btadev$push(String label, CallbackInfo ci) {
        if (Trace.running()) Trace.push(label);
    }

    @Inject(method = "pop", at = @At("HEAD"))
    private static void btadev$pop(CallbackInfo ci) {
        if (Trace.running()) Trace.pop();
    }
}
