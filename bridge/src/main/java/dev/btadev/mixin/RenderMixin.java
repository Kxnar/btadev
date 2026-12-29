package dev.btadev.mixin;

import dev.btadev.Frames;
import net.minecraft.client.render.WorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = WorldRenderer.class, remap = false)
abstract class RenderMixin {
    @Inject(method = "renderHand", at = @At("HEAD"))
    private void btadev$outline(float partialTick, CallbackInfo ci) {
        dev.btadev.View.outline(partialTick);
    }

    @Inject(method = "updateCameraAndRender", at = @At("HEAD"), cancellable = true)
    private void btadev$demand(CallbackInfo ci) {
        if (Frames.idle()) {
            java.util.concurrent.locks.LockSupport.parkNanos(20_000_000);
            ci.cancel();
        } else if (dev.btadev.Bridge.ACTIVE) Frames.beginDraw();
    }

    @Inject(method = "updateCameraAndRender", at = @At("RETURN"))
    private void btadev$drawn(CallbackInfo ci) {
        if (dev.btadev.Bridge.ACTIVE) Frames.endDraw();
    }

    @Inject(
            method = "updateCameraAndRender",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/hud/HudIngame;renderGameOverlay(FZII)V"),
            cancellable = true)
    private void btadev$hud(CallbackInfo ci) {
        Frames.beforeHud();
        if (Frames.worldOnly()) {
            Frames.endDraw();
            ci.cancel();
        }
    }
}
