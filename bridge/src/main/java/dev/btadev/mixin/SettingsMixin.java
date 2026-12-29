package dev.btadev.mixin;

import dev.btadev.Settings;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.option.Option;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Keep both the disk file and BTA's savedValues cache free of test overrides. */
@Mixin(value = GameSettings.class, remap = false)
abstract class SettingsMixin {
    @Redirect(method = "saveOptions", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/option/Option;toOptionsString()Ljava/lang/String;"))
    private static String btadev$option(Option<?> option) {
        return Settings.saved(option);
    }

    @Redirect(method = "saveOptions", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/option/KeyBinding;toOptionsString()Ljava/lang/String;"))
    private static String btadev$key(KeyBinding key) {
        return Settings.saved(key);
    }
}
