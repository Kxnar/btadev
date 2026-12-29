package dev.btadev.mixin;

import net.minecraft.client.render.window.GameWindowGLFW;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value = GameWindowGLFW.class, remap = false)
abstract class WindowMixin {
    @Inject(method = "init", at = @At("HEAD"))
    private void btadev$init(CallbackInfo ci) {
        if (Boolean.getBoolean("btadev.headless")) GLFW.glfwInitHint(GLFW.GLFW_PLATFORM, GLFW.GLFW_PLATFORM_NULL);
    }

    @Inject(
            method = "init",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J"))
    private void btadev$egl(CallbackInfo ci) {
        if (Boolean.getBoolean("btadev.headless"))
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_CREATION_API, GLFW.GLFW_EGL_CONTEXT_API);
    }

    @Redirect(
            method = {"init", "updateWindowState"},
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwShowWindow(J)V"))
    private void btadev$show(long window) {
        if (!Boolean.getBoolean("btadev.hidden")) GLFW.glfwShowWindow(window);
    }

    @Inject(method = "isFocused", at = @At("HEAD"), cancellable = true)
    private void btadev$focus(CallbackInfoReturnable<Boolean> ci) {
        if (Boolean.getBoolean("btadev.hidden")) ci.setReturnValue(true);
    }
}
