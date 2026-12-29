package dev.btadev.mixin;

import dev.btadev.*;
import net.minecraft.client.gui.hud.HudIngame;
import net.minecraft.client.sound.SoundEngine;
import net.minecraft.client.sound.SoundEntry;
import net.minecraft.client.sound.SoundRepository;
import net.minecraft.core.block.Block;
import net.minecraft.core.sound.SoundCategory;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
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
                    World.side(),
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
        @Shadow private boolean muted;

        private static final String LOCAL =
                "playSoundWithID(Lnet/minecraft/client/sound/SoundEntry;Lnet/minecraft/core/sound/SoundCategory;FFLjava/lang/String;Z)V";
        private static final String POSITIONAL =
                "playSoundWithIdAtPos(Lnet/minecraft/client/sound/SoundEntry;Lnet/minecraft/core/sound/SoundCategory;FFFFFLjava/lang/String;Z)V";
        private static final String MUSIC = "playMusic(Lnet/minecraft/client/sound/SoundEntry;FFFFF)V";

        // At the entry overload the requested ID is already lost if the lookup failed.
        @Redirect(
                method = {"playSound", "playSoundAt", "playSoundWithID", "playSoundWithIdAtPos", "playMusic"},
                at = @At(value = "INVOKE", target =
                        "Lnet/minecraft/client/sound/SoundRepository;getSoundEntry(Ljava/lang/String;)Lnet/minecraft/client/sound/SoundEntry;"))
        private SoundEntry btadev$lookup(SoundRepository repository, String id) {
            SoundEntry entry = repository.getSoundEntry(id);
            if (entry == null && id != null && !id.isEmpty()) Sounds.missing(repository, id);
            return entry;
        }

        @Inject(method = LOCAL, at = @At("HEAD"))
        private void btadev$play(
                SoundEntry entry, SoundCategory category, float volume, float pitch, String source,
                boolean subtitle, CallbackInfo ci) {
            Sounds.begin(entry, category, volume, pitch, source, null, muted, false);
        }

        @Inject(method = POSITIONAL, at = @At("HEAD"))
        private void btadev$at(
                SoundEntry entry, SoundCategory category, float x, float y, float z, float volume,
                float pitch, String source, boolean subtitle, CallbackInfo ci) {
            Sounds.begin(entry, category, volume, pitch, source, new float[] {x, y, z}, muted, false);
        }

        @Inject(method = MUSIC, at = @At("HEAD"))
        private void btadev$music(
                SoundEntry entry, float x, float y, float z, float volume, float pitch, CallbackInfo ci) {
            Sounds.begin(entry, SoundCategory.MUSIC, volume, pitch, SoundEngine.STREAMING, new float[] {x, y, z}, muted, true);
        }

        @Inject(method = "playBackgroundSound", at = @At("HEAD"))
        private void btadev$background(SoundEntry entry, CallbackInfo ci) {
            Sounds.begin(entry, SoundCategory.MUSIC, 1, 1, SoundEngine.BG_MUSIC, null, false, true);
        }

        @Inject(
                method = {LOCAL, POSITIONAL, MUSIC, "playBackgroundSound"},
                at = @At(value = "INVOKE", target = "Lpaulscode/sound/SoundSystem;play(Ljava/lang/String;)V",
                        shift = At.Shift.AFTER))
        private void btadev$started(CallbackInfo ci) {
            Sounds.started();
        }

        @Inject(method = {LOCAL, POSITIONAL, MUSIC, "playBackgroundSound"}, at = @At("RETURN"))
        private void btadev$finish(CallbackInfo ci) {
            Sounds.finish();
        }
    }
}
