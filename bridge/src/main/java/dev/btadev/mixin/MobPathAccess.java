package dev.btadev.mixin;

import net.minecraft.core.entity.MobPathfinder;
import net.minecraft.core.world.pathfinder.Path;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = MobPathfinder.class, remap = false)
public interface MobPathAccess {
    @Accessor("pathToEntity")
    Path btadev$pathToEntity();
}
