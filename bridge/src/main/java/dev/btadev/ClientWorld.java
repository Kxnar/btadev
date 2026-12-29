package dev.btadev;

import static dev.btadev.World.*;

import java.nio.file.Files;
import java.util.Comparator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.player.controller.PlayerControllerSP;
import net.minecraft.core.player.gamemode.Gamemodes;
import net.minecraft.core.world.settings.WorldConfiguration;
import net.minecraft.core.world.type.WorldTypeGroups;
import net.minecraft.core.world.type.WorldTypes;

/** Keep client-only controller types out of classes verified on a dedicated server. */
public final class ClientWorld {
    private static Object screen;
    private static int health;

    static net.minecraft.core.world.World level() {
        return mc.currentWorld;
    }

    static net.minecraft.core.entity.player.Player player() {
        return mc.thePlayer;
    }

    static net.minecraft.core.net.command.CommandSource commandSource() {
        return new net.minecraft.client.net.command.ClientCommandSource(mc);
    }

    public static void frame(Minecraft client) {
        if (mc == null) {
            mc = client;
            gameThread = Thread.currentThread();
            GameSettings.RENDER_DISTANCE.value = 4;
            GameSettings.PAUSE_ON_LOST_FOCUS.value = false;
            GameSettings.MUSIC_VOLUME.value = 0f;
            Vulkan.verify();
            ModEvents.connect();
            Bridge.listen(Router::handle);
            open(false);
            return;
        }
        Frames.finishFrame();
        View.frame();
        if (mc.currentScreen != screen) {
            screen = mc.currentScreen;
            Bridge.EVENTS.add("screen", "client", tick, json("screen", Screens.name()));
        }
        drain();
    }

    static void open(boolean reset) {
        try {
            var dir = Bridge.runDirectory().resolve("client");
            var save = dir.resolve("saves/btadev");
            if (Files.isSymbolicLink(save.getParent()) || Files.isSymbolicLink(save))
                throw new IllegalStateException("refusing a linked save");
            if (reset) {
                restore();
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
            started = 0;
            openingFrame = frames;
            Frames.resetMetrics();
            health = mc.thePlayer.getHealth();
            Bridge.EVENTS.reset();
        } catch (Exception error) {
            Bridge.LOGGER.error("Could not open test world", error);
            failed = new Failure("world_failed", error.toString());
            if (!loaded()) mc.skipRenderWorld = true;
        }
    }

    static void restore() {
        Settings.restore();
        Tweaks.restoreAll(true);
        Tweaks.restoreAll(false);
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
        Router.afterTick();
    }

}
