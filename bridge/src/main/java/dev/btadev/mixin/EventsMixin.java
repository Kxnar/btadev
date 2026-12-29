package dev.btadev.mixin;

import dev.btadev.*;
import net.minecraft.client.gui.hud.HudIngame;
import net.minecraft.client.sound.SoundEngine;
import net.minecraft.client.sound.SoundEntry;
import net.minecraft.core.block.Block;
import net.minecraft.core.sound.SoundCategory;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = net.minecraft.core.world.World.class, remap = false)
abstract class EventsMixin {
    @Inject(
            method = "notifyBlockChange(Lnet/minecraft/core/world/pos/TilePosc;Lnet/minecraft/core/block/Block;)V",
            at = @At("HEAD"))
    private void btadev$change(TilePosc p, Block<?> block, CallbackInfo ci) {
        if (World.loaded())
            Bridge.EVENTS.add(
                    "block",
                    "client",
                    World.tick,
                    World.json(
                            "pos",
                            new int[] {p.x(), p.y(), p.z()},
                            "id",
                            block.namespaceId().toString()));
    }

    @Mixin(value = HudIngame.class, remap = false)
    abstract static class Chat {
        @Inject(method = "addChatMessage", at = @At("HEAD"))
        private void btadev$chat(CharSequence text, CallbackInfo ci) {
            if (Bridge.ACTIVE)
                Bridge.EVENTS.add("chat", "client", World.tick, World.json("text", String.valueOf(text)));
        }
    }

    @Mixin(value = SoundEngine.class, remap = false)
    abstract static class Sound {
        @Inject(
                method =
                        "playSoundWithID(Lnet/minecraft/client/sound/SoundEntry;Lnet/minecraft/core/sound/SoundCategory;FFLjava/lang/String;)V",
                at = @At("HEAD"))
        private void btadev$play(
                SoundEntry entry, SoundCategory category, float volume, float pitch, String source, CallbackInfo ci) {
            btadev$sound(entry, category, volume, pitch, null);
        }

        @Inject(
                method =
                        "playSoundWithIdAtPos(Lnet/minecraft/client/sound/SoundEntry;Lnet/minecraft/core/sound/SoundCategory;FFFFFLjava/lang/String;)V",
                at = @At("HEAD"))
        private void btadev$at(
                SoundEntry entry,
                SoundCategory category,
                float x,
                float y,
                float z,
                float volume,
                float pitch,
                String source,
                CallbackInfo ci) {
            btadev$sound(entry, category, volume, pitch, new float[] {x, y, z});
        }

        private static void btadev$sound(SoundEntry e, SoundCategory category, float volume, float pitch, float[] pos) {
            if (Bridge.ACTIVE && e != null && e.parent != null)
                Bridge.EVENTS.add(
                        "sound",
                        "client",
                        World.tick,
                        World.json(
                                "id",
                                e.parent.getEventID(),
                                "file",
                                e.name,
                                "category",
                                category.toString(),
                                "volume",
                                volume,
                                "pitch",
                                pitch,
                                "pos",
                                pos));
        }
    }
}
