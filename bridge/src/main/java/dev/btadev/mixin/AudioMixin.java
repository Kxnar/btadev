package dev.btadev.mixin;

import dev.btadev.Audio;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import org.lwjgl.openal.ALC10;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(targets = "net.betterthanadventure.sound.LibraryLWJGL3OpenAL", remap = false)
abstract class AudioMixin {
    @Redirect(
            method = "create",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/ALC10;alcOpenDevice(Ljava/nio/ByteBuffer;)J"))
    private long btadev$open(ByteBuffer name) {
        long device = Audio.open();
        return device == 0 ? ALC10.alcOpenDevice(name) : device;
    }

    @Redirect(
            method = "create",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/ALC10;alcCreateContext(JLjava/nio/IntBuffer;)J"))
    private long btadev$create(long device, IntBuffer attrs) {
        if (!Audio.owns(device)) return ALC10.alcCreateContext(device, attrs);
        long context = ALC10.alcCreateContext(device, Audio.attributes(attrs));
        if (context != 0) Audio.begin(device);
        return context;
    }

    @Redirect(method = "destroy", at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/ALC10;alcCloseDevice(J)Z"))
    private boolean btadev$close(long device) {
        Audio.end(device);
        return ALC10.alcCloseDevice(device);
    }
}
