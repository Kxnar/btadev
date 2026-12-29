package dev.btadev.mixin;

import dev.btadev.Bridge;
import dev.btadev.Dedicated;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "net.minecraft.server.MinecraftServer", remap = false)
abstract class ServerMixin {
    @Shadow public Int2ObjectMap<World> dimensionWorlds;
    @Shadow public int ticksSinceLastBroadcast;
    @Shadow public abstract void initiateShutdown();

    @Inject(method = "startServer", at = @At("HEAD"))
    private void btadev$start(CallbackInfoReturnable<Boolean> ci) {
        if (Bridge.ACTIVE) Dedicated.start(this, this::initiateShutdown);
    }

    // BTA otherwise sits in a console-only loop after a failed launch or a fatal tick error.
    @Inject(method = "run", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;commandLineParser()V"))
    private void btadev$failed(CallbackInfo ci) {
        if (Bridge.ACTIVE) initiateShutdown();
    }

    @Redirect(method = "run", at = @At(value = "INVOKE", target = "Ljava/lang/System;currentTimeMillis()J"))
    private long btadev$clock() {
        return Bridge.ACTIVE ? Dedicated.now() : System.currentTimeMillis();
    }

    @Inject(method = "doTick", at = @At("HEAD"), cancellable = true)
    private void btadev$before(CallbackInfo ci) {
        if (!Bridge.ACTIVE) return;
        // BTA announces the server to the LAN after 30 ticks. Keep test launches private.
        ticksSinceLastBroadcast = 0;
        if (!Dedicated.before(dimensionWorlds.get(Dimension.OVERWORLD.id))) ci.cancel();
    }

    @Inject(method = "doTick", at = @At("RETURN"))
    private void btadev$after(CallbackInfo ci) {
        if (Bridge.ACTIVE) Dedicated.after();
    }
}
