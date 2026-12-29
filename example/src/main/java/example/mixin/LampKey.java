package example.mixin;

import example.Lamp;
import net.minecraft.client.Minecraft;
import net.minecraft.core.util.phys.HitResult;
import org.lwjgl.input.Keyboard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Minecraft.class, remap = false)
abstract class LampKey {
    @Unique private boolean lamp$down;

    @Inject(method = "runTick", at = @At("RETURN"))
    private void lamp$toggle(CallbackInfo ci) {
        var game = (Minecraft) (Object) this;
        boolean pressed = Keyboard.isKeyDown(Keyboard.KEY_L);
        if (pressed && !lamp$down && game.currentScreen == null && game.currentWorld != null
                && !game.isMultiplayerWorld() && game.objectMouseOver instanceof HitResult.Tile hit) {
            Lamp.toggle(game, hit.tilePos);
        }
        lamp$down = pressed;
    }
}
