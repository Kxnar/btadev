package dev.btadev;

import com.google.gson.*;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.player.controller.PlayerControllerSP;
import net.minecraft.core.player.gamemode.Gamemodes;
import net.minecraft.core.world.settings.WorldConfiguration;
import net.minecraft.core.world.type.WorldTypeGroups;
import net.minecraft.core.world.type.WorldTypes;

public final class World {
    private static final ConcurrentLinkedQueue<Runnable> jobs = new ConcurrentLinkedQueue<>();
    static final GameThread THREAD = new GameThread("game", () -> jobs::add);
    static final Timings TICKS = new Timings(600), FRAMES = new Timings(600);
    static Minecraft mc;
    public static long tick, frames, started, lastFrame;
    static boolean frozen;
    static int steps;
    static String terrain;
    static volatile Failure failed;
    static Thread gameThread;
    private static Object screen;
    private static int health;

    static boolean onGameThread() {
        return Thread.currentThread() == gameThread;
    }

    public static boolean loaded() {
        return mc != null && mc.currentWorld != null && mc.thePlayer != null;
    }

    static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    public static void frame(Minecraft client) {
        if (mc == null) {
            mc = client;
            gameThread = Thread.currentThread();
            GameSettings.RENDER_DISTANCE.value = 4;
            GameSettings.PAUSE_ON_LOST_FOCUS.value = false;
            GameSettings.MUSIC_VOLUME.value = 0f;
            Bridge.listen();
            open(false);
            return;
        }
        long now = System.nanoTime();
        if (lastFrame != 0) FRAMES.add(now - lastFrame);
        lastFrame = now;
        frames++;
        Trace.frame();
        View.frame();
        if (mc.currentScreen != screen) {
            screen = mc.currentScreen;
            Bridge.EVENTS.add("screen", "client", tick, json("screen", Screens.name()));
        }
        for (Runnable job; (job = jobs.poll()) != null; ) job.run();
        THREAD.boundary();
    }

    static void open(boolean reset) {
        try {
            var dir = Bridge.runDirectory().resolve("client");
            var save = dir.resolve("saves/btadev");
            if (Files.isSymbolicLink(save.getParent()) || Files.isSymbolicLink(save))
                throw new IllegalStateException("refusing a linked save");
            if (reset) {
                if (mc.currentScreen != null) mc.displayScreen(null);
                mc.changeWorld(null);
                // The region cache otherwise keeps open handles to deleted chunks.
                net.minecraft.core.world.save.mcregion.RegionFileCache.flushCache();
                if (Files.exists(save))
                    try (var paths = Files.walk(save)) {
                        for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
                    }
            }
            failed = null;
            terrain = Files.readString(dir.resolve("terrain")).trim();
            if (Files.exists(save)) {
                if (!Files.isRegularFile(save.resolve("level.dat")))
                    throw new IllegalStateException("incomplete test save, choose a different run or start --fresh");
                mc.playerController = new PlayerControllerSP(mc);
                mc.startWorld("btadev");
            } else {
                var cfg = new WorldConfiguration();
                cfg.setWorldName("btadev");
                cfg.setGamemode(Gamemodes.CREATIVE);
                cfg.setCheatsEnabled(true);
                cfg.setNumericSeed(Long.parseLong(terrain.split(" ")[1]));
                cfg.getSpawnerConfig().setHostileSpawning(false);
                cfg.getSpawnerConfig().setPassiveSpawning(false);
                cfg.getGameRules().setValue(net.minecraft.core.data.gamerule.GameRules.DO_DAY_CYCLE, false);
                cfg.getGameRules().setValue(net.minecraft.core.data.gamerule.GameRules.DO_WEATHER_CYCLE, false);
                boolean flat = terrain.startsWith("flat");
                if (flat) cfg.setWorldTypeGroup(new WorldTypeGroups.Group(WorldTypes.FLAT));
                mc.createAndStartWorld(cfg);
                if (flat) mc.thePlayer.moveTo(0.5, 7, 0.5, 0, 30);
            }
            mc.displayScreen(null);
            mc.isGamePaused = false;
            frozen = false;
            steps = 0;
            tick = 0;
            health = mc.thePlayer.getHealth();
            Bridge.EVENTS.reset();
        } catch (Exception error) {
            Bridge.LOGGER.error("Could not open test world", error);
            failed = new Failure("world_failed", error.toString());
            if (!loaded()) mc.skipRenderWorld = true;
        }
    }

    public static boolean beforeTick() {
        if (!loaded()) return true;
        if (frozen && steps == 0) return false;
        started = System.nanoTime();
        return true;
    }

    public static void afterTick() {
        if (!loaded() || started == 0) return;
        TICKS.add(System.nanoTime() - started);
        started = 0;
        tick++;
        int next = mc.thePlayer.getHealth();
        if (next < health)
            Bridge.EVENTS.add(
                    next > 0 ? "damage" : "death", "client", tick, json("damage", health - next, "health", next));
        health = next;
        if (steps > 0) steps--;
    }

    public static JsonObject json(Object... pairs) {
        var obj = new JsonObject();
        for (int n = 0; n < pairs.length; n += 2) obj.add((String) pairs[n], GSON.toJsonTree(pairs[n + 1]));
        return obj;
    }

    static final Gson GSON = new GsonBuilder().serializeNulls().create();
}
