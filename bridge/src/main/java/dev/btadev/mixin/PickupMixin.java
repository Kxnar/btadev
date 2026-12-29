package dev.btadev.mixin;

import dev.btadev.*;
import net.minecraft.client.entity.player.PlayerLocal;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = PlayerLocal.class, remap = false)
abstract class PickupMixin {
    @Inject(method = "onItemPickup", at = @At("HEAD"))
    private void btadev$pickup(Entity e, ItemStack stack, CallbackInfo ci) {
        if (Bridge.ACTIVE && stack != null)
            Bridge.EVENTS.add(
                    "pickup",
                    "client",
                    World.tick,
                    World.json("id", stack.getItem().namespaceID.toString(), "count", stack.stackSize));
    }
}
