package dev.btadev;

import com.google.gson.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;

public final class World {
    private static final ConcurrentLinkedQueue<Runnable> jobs = new ConcurrentLinkedQueue<>();
    static final GameThread THREAD = new GameThread("game", () -> jobs::add);
    static final Timings TICKS = new Timings(1200), FRAMES = new Timings(1200);
    static Minecraft mc;
    public static long tick, frames, started;
    static long openingFrame;
    static boolean frozen;
    static int steps;
    static String terrain;
    static volatile Failure failed;
    static Thread gameThread;
    static boolean dedicated;

    static boolean onGameThread() {
        return Thread.currentThread() == gameThread;
    }

    public static boolean loaded() {
        return dedicated ? Dedicated.world != null : mc != null && mc.currentWorld != null && mc.thePlayer != null;
    }

    static boolean ready() {
        return failed == null && loaded() && tick > 0 && (dedicated || frames > openingFrame);
    }

    static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    static void drain() {
        for (Runnable job; (job = jobs.poll()) != null; ) job.run();
        Router.afterTick();
        THREAD.boundary();
    }

    static net.minecraft.core.world.World level() {
        return dedicated ? Dedicated.world : ClientWorld.level();
    }

    static net.minecraft.core.entity.player.Player localPlayer() {
        return dedicated ? null : ClientWorld.player();
    }

    public static String side() {
        return dedicated ? "server" : "client";
    }

    public static JsonObject json(Object... pairs) {
        var obj = new JsonObject();
        for (int n = 0; n < pairs.length; n += 2) obj.add((String) pairs[n], GSON.toJsonTree(pairs[n + 1]));
        return obj;
    }

    static final Gson GSON = new GsonBuilder().serializeNulls().create();
}
