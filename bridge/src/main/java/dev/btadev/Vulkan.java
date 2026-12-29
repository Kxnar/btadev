package dev.btadev;

import static org.lwjgl.opengl.GL41.*;

import com.google.gson.JsonObject;
import java.lang.reflect.InvocationTargetException;
import java.nio.ByteBuffer;
import java.util.Locale;
import net.fabricmc.loader.api.FabricLoader;

/** BTA Optimisations replaces GL calls in game classes only. Its window has no GL context. */
final class Vulkan {
    private static final String MODE = System.getProperty("btadev.renderer", "opengl");
    private static final boolean NATIVE = MODE.equals("vulkan");
    private static Class<?> backend;
    private static String device;

    private Vulkan() {}

    /** On the game thread after window creation. Reject a driver or mod falling back to OpenGL. */
    static void verify() {
        if (NATIVE) {
            if (!FabricLoader.getInstance().isModLoaded("btaoptimisations")
                    || !"vulkan".equals(System.getProperty("btaopt.renderer")))
                throw new IllegalStateException("BTA Optimisations did not enable Vulkan. Check the mod and driver logs.");
            try {
                // The released JAR and development builds use different package roots.
                try {
                    backend = Class.forName("btaoptimisations.vulkan.OpenGlOnVulkan");
                } catch (ClassNotFoundException renamed) {
                    backend = Class.forName("dev.kxnar.bta.vulkan.OpenGlOnVulkan");
                }
            } catch (ClassNotFoundException e) {
                throw incompatible(e);
            }
            device = (String) call("getString", GL_RENDERER);
        } else {
            device = glGetString(GL_RENDERER);
            if (MODE.equals("zink") && (device == null || !device.toLowerCase(Locale.ROOT).contains("zink")))
                throw new IllegalStateException("Requested Mesa Zink but got " + device
                        + ". Install Mesa Zink and a Vulkan ICD.");
        }
        Bridge.LOGGER.info("btadev renderer {} on {}", MODE, device);
    }

    static void describe(JsonObject info) {
        info.addProperty("renderer", MODE);
        info.addProperty("device", device);
    }

    static void clear(float c) {
        int bits = GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT;
        if (NATIVE) {
            call("clearColor", c, c, c, 1f);
            call("clear", bits);
        } else {
            glClearColor(c, c, c, 1);
            glClear(bits);
        }
    }

    static void read(int x, int y, int w, int h, ByteBuffer out) {
        if (NATIVE) {
            // The mod already returns tightly packed, bottom-up RGBA, even for a BGRA swapchain.
            int old = (int) call("getInteger", GL_READ_FRAMEBUFFER_BINDING);
            try {
                call("bindFramebuffer", GL_READ_FRAMEBUFFER, 0);
                call("readPixels", x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, out);
            } finally {
                call("bindFramebuffer", GL_READ_FRAMEBUFFER, old);
            }
            return;
        }
        int old = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int alignment = glGetInteger(GL_PACK_ALIGNMENT);
        try {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
            glPixelStorei(GL_PACK_ALIGNMENT, 1);
            glReadPixels(x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, out);
        } finally {
            glPixelStorei(GL_PACK_ALIGNMENT, alignment);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, old);
        }
    }

    private static IllegalStateException incompatible(Exception cause) {
        return new IllegalStateException("Incompatible BTA Optimisations Vulkan API. Use version 0.3.0.", cause);
    }

    // Keep the optional mod out of both the build and ordinary clients.
    private static Object call(String name, Object... args) {
        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++)
            types[i] = args[i] instanceof Integer ? int.class : args[i] instanceof Float ? float.class : ByteBuffer.class;
        try {
            return backend.getMethod(name, types).invoke(null, args);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("Vulkan " + name + " failed", e.getCause());
        } catch (ReflectiveOperationException e) {
            throw incompatible(e);
        }
    }
}
