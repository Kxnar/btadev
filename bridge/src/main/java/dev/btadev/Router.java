package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Router {
    private static final AtomicBoolean changing = new AtomicBoolean();

    static boolean hasClient() {
        return true;
    }

    static GameThread clientThread() {
        return THREAD;
    }

    static JsonElement handle(Call call, Reply reply) throws Exception {
        var a = call.args;
        String action = a.string("action", "");
        if (call.tool.equals("mc_wait") && a.string("for").equals("ready")) {
            return THREAD.await(call, () -> "world has not rendered", () -> {
                if (failed != null) throw failed;
                return loaded() && frames > 1 ? Reads.summary() : null;
            });
        }
        if (!action.equals("stop"))
            THREAD.run(call, () -> {
                if (failed != null) throw failed;
                if (!loaded()) throw GameThread.notReady("server");
                if (mc.isMultiplayerWorld())
                    throw new Failure("wrong_world", "btadev only operates on its local world");
                if (a.has("dimension")) {
                    var current = mc.currentWorld.dimension;
                    int id = current.id;
                    String name = current == net.minecraft.core.world.Dimension.OVERWORLD
                            ? "overworld"
                            : current == net.minecraft.core.world.Dimension.NETHER
                                    ? "nether"
                                    : current == net.minecraft.core.world.Dimension.DRIFT
                                            ? "drift"
                                            : Integer.toString(id);
                    String dim = a.string("dimension").replace("minecraft:", "").replace("the_nether", "nether");
                    if (!dim.equals(name) && !dim.equals(String.valueOf(id)))
                        throw new Failure("wrong_dimension", "only the loaded BTA dimension is available");
                }
                return true;
            });
        switch (call.tool) {
            case "mc_state":
                return THREAD.run(call, () -> Reads.state(a));
            case "mc_tree":
                return THREAD.run(
                        call, () -> a.string("view", "screen").equals("tooltip") ? Screens.tooltip() : Screens.tree());
            case "mc_screenshot":
                return Frames.request(call, reply);
            case "mc_trace":
                return action.equals("start") ? Trace.start(call) : Trace.stop(call);
            case "mc_wait":
                if (!java.util.Set.of("step", "pause", "resume", "tick_rate", "ticks", "until")
                        .contains(a.string("for"))) return await(call);
        }
        if (!changing.compareAndSet(false, true)) throw new Failure("busy", "another request is changing this game");
        try {
            return switch (call.tool) {
                case "mc_act" -> Actions.act(call);
                case "mc_world" -> THREAD.run(call, () -> Commands.execute(call));
                case "mc_wait" -> await(call);
                case "mc_reload" ->
                    switch (action) {
                        case "tweak_list" -> Tweaks.list(call);
                        case "tweak_set" -> Tweaks.set(call);
                        case "tweak_reset" -> Tweaks.reset(call);
                        case "java" -> JavaReload.reload(call);
                        case "assets", "data" -> Assets.reload(call, action);
                        default -> throw Failure.badRequest("unknown reload action");
                    };
                default -> throw Failure.badRequest("unknown tool " + call.tool);
            };
        } finally {
            changing.set(false);
        }
    }

    static void advance(Call call, int n) {
        long target = THREAD.run(call, () -> {
            if (frozen) steps = n;
            return tick + n;
        });
        try {
            THREAD.await(call, () -> "game stopped ticking", () -> tick >= target ? true : null);
        } finally {
            if (steps > 0) THREAD.cleanUp(() -> steps = 0);
        }
    }

    private static boolean matched(int value, String result) {
        if (result.isEmpty()) return value > 0;
        String[] parts = result.split("\\.\\.", -1);
        try {
            if (parts.length == 1) return value == Integer.parseInt(parts[0]);
            if (parts.length == 2)
                return (parts[0].isEmpty() || value >= Integer.parseInt(parts[0]))
                        && (parts[1].isEmpty() || value <= Integer.parseInt(parts[1]));
        } catch (NumberFormatException ignored) {
        }
        throw Failure.badRequest("invalid result range");
    }

    private static JsonElement await(Call call) {
        var a = call.args;
        String what = a.string("for");
        String cursor = a.string("after", Bridge.EVENTS.cursor());
        int count = a.integer("ticks", 1, 1000000, 100);
        if (what.equals("frames")) {
            int n = a.integer("frames", 1, 100000);
            long goal = THREAD.run(call, () -> frames + n);
            return THREAD.await(
                    call,
                    () -> "waiting for frames",
                    () -> frames >= goal ? json("frames", n, "frame_ms", FRAMES.summary(n, 16, 33, 50)) : null);
        }
        if (what.equals("event") || what.equals("sound") || what.equals("block") || what.equals("screen")) {
            return THREAD.await(call, () -> "waiting for " + what, () -> {
                if (what.equals("screen")) {
                    String want = a.string("screen");
                    var tree = Screens.tree();
                    if (want.equals(Screens.name())
                            || (mc.currentScreen != null
                                    && want.equals(tree.get("class").getAsString()))
                            || (want.equals("minecraft:generic_9x3")
                                    && Screens.name().equals("ScreenContainer")
                                    && tree.getAsJsonArray("slots").size() == 63)) return tree;
                    return null;
                }
                if (what.equals("block")) {
                    var pos = a.pos("pos");
                    return mc.currentWorld.getBlockType(pos) == Reads.blockType(a.string("block"))
                            ? Reads.block(pos)
                            : null;
                }
                var result = what.equals("sound")
                        ? Bridge.EVENTS.sounds(a.string("sound", null), cursor, 256)
                        : Bridge.EVENTS.read(a.string("event", "any"), cursor, 100);
                return result.getAsJsonArray("events").isEmpty() ? null : result;
            });
        }
        if (what.equals("step") || what.equals("pause") || what.equals("resume"))
            THREAD.run(call, () -> frozen = !what.equals("resume"));
        boolean rate = what.equals("tick_rate") || a.has("rate");
        boolean wasFrozen = THREAD.run(call, () -> frozen);
        if (rate)
            THREAD.run(call, () -> {
                mc.timer.ticksPerSecond = (float) a.number("rate", 1, 10000);
                frozen = true;
                return true;
            });
        try {
            if (what.equals("until")) {
                String query = a.string("command");
                for (int i = 0; i <= count; i++) {
                    var out = THREAD.run(call, () -> Commands.run(query));
                    if (matched(out.get("result").getAsInt(), a.string("result", ""))) return out;
                    if (i < count) advance(call, 1);
                }
                throw new Failure("not_met", "condition did not match after " + count + " ticks");
            }
            if (what.equals("step") || what.equals("ticks") || what.equals("tick_rate"))
                advance(call, a.integer("ticks", 1, 1000000));
            return THREAD.run(call, () -> json("tick", tick, "frozen", wasFrozen, "paused", mc.isGamePaused));
        } finally {
            if (rate)
                THREAD.cleanUp(() -> {
                    mc.timer.ticksPerSecond = 20;
                    frozen = wasFrozen;
                });
        }
    }
}
