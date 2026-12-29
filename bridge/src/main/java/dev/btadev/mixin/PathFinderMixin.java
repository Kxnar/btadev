package dev.btadev.mixin;

import dev.btadev.PathDetails;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.world.pathfinder.Node;
import net.minecraft.core.world.pathfinder.Path;
import net.minecraft.core.world.pathfinder.PathFinder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = PathFinder.class, remap = false)
abstract class PathFinderMixin {
    @Inject(
            method = "findPath(Lnet/minecraft/core/entity/Entity;Lnet/minecraft/core/world/pathfinder/Node;"
                    + "Lnet/minecraft/core/world/pathfinder/Node;Lnet/minecraft/core/world/pathfinder/Node;"
                    + "F)Lnet/minecraft/core/world/pathfinder/Path;",
            at = @At("RETURN"))
    private void btadev$rememberGoal(
            Entity entity, Node start, Node goal, Node size, float range, CallbackInfoReturnable<Path> result) {
        if (result.getReturnValue() instanceof PathDetails route) route.btadev$rememberGoal(goal);
    }
}
