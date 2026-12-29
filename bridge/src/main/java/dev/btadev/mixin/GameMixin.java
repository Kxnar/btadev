package dev.btadev.mixin;

import dev.btadev.Bridge;
import dev.btadev.ClientWorld;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Minecraft.class, remap = false)
abstract class GameMixin {
    @Inject(method = "run", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/input/MouseInput;update()V"))
    private void btadev$time(CallbackInfo ci) {
        dev.btadev.Frames.timing();
    }

    @Inject(method = "startGame", at = @At("HEAD"))
    private void btadev$start(CallbackInfo ci) {
        if (!Bridge.ACTIVE) return;
        Bridge.init();
        var mc = (Minecraft) (Object) this;
        String[] size = System.getProperty("btadev.size").split("x");
        mc.overrideWidth = Integer.valueOf(size[0]);
        mc.overrideHeight = Integer.valueOf(size[1]);
    }

    @Inject(
            method = "run",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/window/GameWindow;update()V"))
    private void btadev$frame(CallbackInfo ci) {
        if (Bridge.ACTIVE) ClientWorld.frame((Minecraft) (Object) this);
    }

    @Inject(method = "run", at = @At("RETURN"))
    private void btadev$exit(CallbackInfo ci) {
        if (Bridge.ACTIVE && ((Minecraft) (Object) this).hasCrashed) System.exit(1);
    }

    @Inject(method = "runTick", at = @At("HEAD"), cancellable = true)
    private void btadev$before(CallbackInfo ci) {
        if (Bridge.ACTIVE && !ClientWorld.beforeTick()) ci.cancel();
    }

    @Inject(method = "runTick", at = @At("RETURN"))
    private void btadev$after(CallbackInfo ci) {
        if (Bridge.ACTIVE) ClientWorld.afterTick();
    }
}
