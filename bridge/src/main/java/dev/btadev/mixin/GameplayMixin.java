package dev.btadev.mixin;

import dev.btadev.Gameplay;
import net.minecraft.core.block.Block;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.entity.projectile.Projectile;
import net.minecraft.core.entity.projectile.ProjectileCannonballBouncy;
import net.minecraft.core.item.Item;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.player.inventory.slot.SlotResult;
import net.minecraft.core.util.helper.Side;
import net.minecraft.core.util.phys.HitResult;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Block.class, remap = false)
abstract class GameplayMixin {
    @Inject(method = "onDestroyedByPlayer", at = @At("RETURN"))
    private void btadev$broken(
            World world, TilePosc pos, Side side, int data, Player player, Item tool, CallbackInfo ci) {
        Gameplay.broken(world, pos, (Block<?>) (Object) this, "player", player, tool);
    }

    @Inject(method = "onDestroyedByExplosion", at = @At("RETURN"))
    private void btadev$exploded(World world, TilePosc pos, CallbackInfo ci) {
        Gameplay.broken(world, pos, (Block<?>) (Object) this, "explosion", null, null);
    }

    @Mixin(value = SlotResult.class, remap = false)
    abstract static class Craft {
        @Shadow
        private Player thePlayer;

        @Inject(method = "onTake", at = @At("HEAD"))
        private void btadev$crafted(ItemStack stack, CallbackInfo ci) {
            Gameplay.crafted(thePlayer, stack);
        }
    }

    @Mixin(value = Projectile.class, remap = false)
    abstract static class Impact {
        // Observe the virtual call once, even if an override delegates to its superclass.
        @ModifyArg(
                method = "tick",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/core/entity/projectile/Projectile;onHit(Lnet/minecraft/core/util/phys/HitResult;)V"))
        private HitResult btadev$impact(HitResult hit) {
            Gameplay.impact((Projectile) (Object) this, hit);
            return hit;
        }
    }

    @Mixin(value = ProjectileCannonballBouncy.class, remap = false)
    abstract static class Bounce {
        // This subclass performs its own raycast and never calls Projectile.tick or onHit.
        @ModifyVariable(method = "tick", at = @At("STORE"), ordinal = 0)
        private HitResult.Tile btadev$bounce(HitResult.Tile hit) {
            Gameplay.impact((Projectile) (Object) this, hit);
            return hit;
        }
    }

    @Mixin(value = World.class, remap = false)
    abstract static class Level {
        @Inject(
                method =
                        "playBlockEvent(Lnet/minecraft/core/entity/player/Player;Lnet/minecraft/core/world/pos/TilePosc;II)V",
                at = @At("HEAD"))
        private void btadev$effect(Player source, TilePosc pos, int code, int data, CallbackInfo ci) {
            Gameplay.levelEvent((World) (Object) this, source, pos, code, data, false);
        }

        @Inject(method = "triggerEvent(Lnet/minecraft/core/world/pos/TilePosc;II)V", at = @At("HEAD"))
        private void btadev$trigger(TilePosc pos, int code, int data, CallbackInfo ci) {
            Gameplay.levelEvent((World) (Object) this, null, pos, code, data, true);
        }
    }
}
