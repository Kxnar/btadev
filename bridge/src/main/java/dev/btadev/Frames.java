package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import org.lwjgl.system.MemoryUtil;

/** Read the completed GL back buffer on the game thread, encode on the calling thread. */
public final class Frames {
    private static final AtomicBoolean busy = new AtomicBoolean();
    private static volatile boolean recording, stop;
    private static String stage = "final";
    private static boolean white;
    private static volatile boolean fixed;
    private static long pendingNanos;
    private static boolean scheduled;
    private static long lastDraw;
    private static boolean rendered;
    private static int warmup;
    private static int pendingTicks;
    private static float partial;
    private static final boolean DEMAND =
            "demand".equals(System.getProperty("btadev.render")) && Boolean.getBoolean("btadev.hidden");

    public static boolean idle() {
        return DEMAND && loaded() && warmup >= 20 && !busy.get() && !THREAD.awaited() && !Trace.running();
    }

    public static boolean fixed() {
        return fixed;
    }

    public static void beginDraw() {
        RenderTimes.begin();
    }

    public static void endDraw() {
        RenderTimes.end();
        rendered = true;
    }

    // Called before the swap, even on loops which did not draw a world.
    static void finishFrame() {
        if (!rendered) {
            lastDraw = 0;
            return;
        }
        rendered = false;
        long now = System.nanoTime();
        if (lastDraw != 0) FRAMES.add(now - lastDraw);
        lastDraw = now;
        frames++;
        if (warmup < 20) warmup++;
        Trace.frame();
    }

    static void resetMetrics() {
        lastDraw = 0;
        warmup = 0;
        rendered = false;
        FRAMES.clear();
        TICKS.clear();
        RenderTimes.reset();
    }

    private static JsonObject timing(long n, long gpuSamples) {
        var out = new JsonObject();
        var intervals = FRAMES.summary(n, 16, 17, 33, 34, 50, 100);
        var cpu = RenderTimes.CPU.summary(n);
        var gpu = RenderTimes.GPU.summary(Math.min(n, gpuSamples));
        if (intervals != null) out.add("frame_ms", intervals);
        if (cpu != null) out.add("cpu_ms", cpu);
        if (gpu != null) out.add("gpu_ms", gpu);
        return out;
    }

    static JsonObject await(Call call) {
        return measure(call, call.args.integer("frames", 1, 100_000));
    }

    static JsonObject performance(Call call) {
        if (!DEMAND) {
            var recent = THREAD.run(call, () -> {
                var rate = FRAMES.rate();
                return rate == null ? null : report(timing(1200, 1200), rate.count(), rate.elapsed());
            });
            if (recent != null) return recent;
        }
        return measure(call, 0);
    }

    // Begin at the first completed render after the request, excluding any prior idle interval.
    private static JsonObject measure(Call call, int wanted) {
        long[] first = {-1, 0, 0};
        return THREAD.await(call, () -> "waiting for rendered frames", () -> {
            if (lastDraw == 0) return null;
            if (first[0] < 0) {
                first[0] = frames;
                first[1] = lastDraw;
                first[2] = RenderTimes.submitted();
                return null;
            }
            long drawn = frames - first[0], elapsed = lastDraw - first[1];
            if (wanted > 0 ? drawn < wanted : drawn < 2 || elapsed < 1_000_000_000L) return null;
            var client = timing(drawn, Math.max(0, RenderTimes.GPU.count() - first[2]));
            if (wanted > 0) {
                client.addProperty("frames", drawn);
                client.addProperty("frame", frames);
                return client;
            }
            return report(client, drawn, elapsed);
        });
    }

    private static JsonObject report(JsonObject client, long drawn, long elapsed) {
        client.addProperty("fps", Math.round(drawn * 1e9 / elapsed));
        client.addProperty("fps_window_ms", elapsed / 1_000_000);
        if (DEMAND) client.addProperty("rendering", "on_demand");
        var vsync = net.minecraft.client.option.GameSettings.ENABLE_VSYNC.value;
        client.addProperty("vsync", vsync);
        if (!vsync) client.addProperty("framerate_limit", net.minecraft.client.option.GameSettings.CUSTOM_FPS_LIMIT.value);
        var simulation = TICKS.report(mc.timer.ticksPerSecond, frozen, mc.isGamePaused);
        if (simulation.has("tick_ms")) client.add("tick_ms", simulation.get("tick_ms"));
        simulation.addProperty("source", "singleplayer");
        return json("client", client, "server", simulation);
    }

    public static boolean worldOnly() {
        return stage.equals("world");
    }

    public static void beforeHud() {
        if (stage.equals("ui")) {
            float c = white ? 1 : 0;
            Vulkan.clear(c);
        }
    }

    public static void timing() {
        if (!fixed) return;
        if (scheduled) {
            CaptureClock.advance(pendingNanos);
            scheduled = false;
        }
        mc.timer.frames = pendingTicks;
        mc.timer.partialTicks = partial;
        if (frozen) steps = pendingTicks;
        pendingTicks = 0;
    }

    private record Image(int width, int height, byte[] pixels, JsonObject info) {
        byte[] png() throws IOException {
            var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            int[] row = new int[width];
            for (int y = 0, i = 0; y < height; y++) {
                for (int x = 0; x < width; x++, i += 4)
                    row[x] = ((pixels[i + 3] & 255) << 24)
                            | ((pixels[i] & 255) << 16)
                            | ((pixels[i + 1] & 255) << 8)
                            | (pixels[i + 2] & 255);
                image.setRGB(0, y, width, 1, row, 0, width);
            }
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(image, "png", bytes);
            return bytes.toByteArray();
        }
    }

    private static Image read(Args a) {
        int width = mc.gameWindow.getWidthPixels(), height = mc.gameWindow.getHeightPixels();
        int x = 0, y = 0, w = width, h = height;
        if (a.has("crop")) {
            var crop = a.numbers("crop", 4, 0, 65535);
            x = (int) crop[0];
            y = (int) crop[1];
            w = (int) crop[2];
            h = (int) crop[3];
            if (w < 1 || h < 1 || x + w > width || y + h > height)
                throw Failure.badRequest("crop outside the framebuffer");
        }
        byte[] rgba = new byte[w * h * 4];
        ByteBuffer pixels = MemoryUtil.memAlloc(rgba.length);
        try {
            Vulkan.read(x, height - y - h, w, h, pixels);
            for (int i = 0; i < h; i++) pixels.get((h - i - 1) * w * 4, rgba, i * w * 4, w * 4);
        } finally {
            MemoryUtil.memFree(pixels);
        }
        for (int i = 3; i < rgba.length; i += 4) rgba[i] = (byte) 255;
        var info = json("frame", frames, "width", w, "height", h, "tick", tick);
        Vulkan.describe(info);
        if (mc.currentScreen != null) info.addProperty("screen", Screens.name());
        if (mc.isGamePaused) info.addProperty("warning", "the open screen pauses the game");
        return new Image(w, h, rgba, info);
    }

    private static Image take(Call c, boolean light, int ticks, float fraction, long nanos) {
        long previous = THREAD.run(c, () -> {
            white = light;
            pendingTicks = ticks;
            pendingNanos = nanos;
            scheduled = fixed;
            partial = fraction;
            return frames;
        });
        return THREAD.await(
                c,
                () -> "waiting for the next frame",
                () -> frames > previous + (fixed ? 1 : 0) ? read(c.args) : null);
    }

    private static void alpha(Image dark, Image light) {
        if (dark.width != light.width || dark.height != light.height)
            throw new Failure("resized", "window resized during UI capture");
        byte[] rgba = dark.pixels;
        for (int i = 0; i < rgba.length; i += 4) {
            int opacity = 255 - Math.max(0, (light.pixels[i] & 255) - (rgba[i] & 255));
            rgba[i + 3] = (byte) opacity;
            for (int k = i; k < i + 3; k++)
                rgba[k] = (byte) (opacity == 0 ? 0 : Math.min(255, (rgba[k] & 255) * 255 / opacity));
        }
    }

    static int videoFrames(double seconds, int fps) {
        return (int) Math.max(1, Math.round(seconds * fps));
    }

    static JsonElement request(Call c, Reply reply) throws IOException {
        var a = c.args;
        String action = a.string("action", "shot");
        if (action.equals("record_stop")) {
            if (!recording) throw new Failure("not_recording", "no recording");
            stop = true;
            return json("stopping", true);
        }
        if (!Set.of("shot", "capture", "record").contains(action)) return THREAD.run(c, () -> View.set(a, action));
        boolean sound = action.equals("record") && a.flag("sound", true);
        if (!busy.compareAndSet(false, true)) throw new Failure("busy", "a capture is in progress");
        try (Audio.Tap tap = sound ? Audio.tap() : null) {
            int fps = a.integer("fps", 1, 240, 60);
            boolean video = action.equals("record"), single = action.equals("shot"), stepped = a.flag("fixed", false);
            double seconds = a.number("seconds", .05, 3600, 3600);
            int count = video ? videoFrames(seconds, fps) : single ? 1 : a.integer("frames", 1, 600, 60);
            stop = false;
            recording = video;
            long started = System.nanoTime();
            long start = THREAD.run(c, () -> {
                stage = a.string("stage", "final");
                fixed = stepped;
                if (a.has("seed")) mc.currentWorld.rand.setSeed(a.integer("seed", 0, Integer.MAX_VALUE));
                partial = 0;
                return stepped ? Audio.hold() : 0L;
            });
            long index = -1;
            int drawn = 0;
            while (drawn < count && !stop) {
                int n = stepped ? ((drawn + 1) * 20 / fps - drawn * 20 / fps) : 0;
                long nanos = (drawn + 1) * 1_000_000_000L / fps - drawn * 1_000_000_000L / fps;
                Image image = take(c, false, n, ((drawn + 1) * 20 % fps) / (float) fps, nanos);
                if (stage.equals("ui")) alpha(image, take(c, true, 0, partial, 0));
                long now = CaptureClock.now();
                if (!stepped && drawn == 0) start = now;
                if (video) {
                    long next = stepped ? drawn : (now - start) * fps / 1_000_000_000L;
                    if (next >= count) break;
                    if (next == index) continue;
                    if (index < 0) reply.about(json("width", image.width, "height", image.height, "fps", fps));
                    index = next;
                    reply.raw(index, image.pixels);
                    if (tap != null) tap.send(reply, start);
                } else {
                    image.info.addProperty("time_ms", stepped ? drawn * 1000.0 / fps : (now - start) / 1e6);
                    reply.image(image.info, image.png());
                    if (single) return image.info;
                }
                drawn++;
            }
            var result = json(
                    "frames", video ? (stop ? index + 1 : count) : drawn, "drawn", drawn, "dropped", new JsonArray());
            if (stepped) {
                result.addProperty("fixed_fps", fps);
                result.addProperty("elapsed_ms", (System.nanoTime() - started) / 1_000_000);
            }
            if (tap != null) tap.finish(reply, start, CaptureClock.now());
            else if (sound) result.addProperty("sound", "no loopback device");
            if (video)
                result.addProperty("dropped", Math.max(0, result.get("frames").getAsInt() - drawn));
            return result;
        } finally {
            recording = false;
            THREAD.cleanUp(() -> {
                stage = "final";
                CaptureClock.release();
                scheduled = false;
                fixed = false;
                pendingTicks = 0;
                white = false;
            });
            busy.set(false);
        }
    }
}
