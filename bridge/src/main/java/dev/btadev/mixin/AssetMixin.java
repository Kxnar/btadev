package dev.btadev.mixin;

import dev.btadev.Assets;
import java.io.InputStream;
import net.minecraft.client.render.texturepack.TexturePackList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = TexturePackList.class, remap = false)
abstract class AssetMixin {
    @Inject(method = "getResourceAsStream", at = @At("HEAD"), cancellable = true)
    private void btadev$resource(String name, CallbackInfoReturnable<InputStream> ci) {
        var stream = Assets.lookup(name);
        if (stream != null || Assets.deleted(name)) ci.setReturnValue(stream);
    }

    @Inject(method = "anyHasFile", at = @At("HEAD"), cancellable = true)
    private void btadev$exists(String name, CallbackInfoReturnable<Boolean> ci) {
        if (Assets.deleted(name)) ci.setReturnValue(false);
        else if (Assets.lookup(name) != null) ci.setReturnValue(true);
    }
}
