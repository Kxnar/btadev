package dev.btadev.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = Minecraft.class, remap = false)
public interface GameAccess {
    @Invoker("clickMouse")
    void btadev$click(int button, boolean attack, boolean repeat);
}
