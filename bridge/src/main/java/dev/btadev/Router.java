package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Router {
    private static final AtomicBoolean changing = new AtomicBoolean();

    static boolean hasClient() {
        return !dedicated;
    }

    static GameThread clientThread() {
        return THREAD;
    }

    static JsonElement handle(Call call, Reply reply) throws Exception {
        Validation.check(call);
        var a = call.args;
        if (dedicated) Dedicated.validate(call);
        String action = a.string("action", "");
        if (call.tool.equals("mc_wait") && a.string("for").equals("ready")) {
            return awaitReady(call);
        }
        if (!(call.tool.equals("mc_world") && action.equals("stop")))
            THREAD.run(call, () -> {
                if (failed != null) throw failed;
                if (!loaded()) throw GameThread.notReady("server");
                if (!dedicated && mc.isMultiplayerWorld())
                    throw new Failure("wrong_world", "btadev only operates on its local world");
                if (a.has("dimension")) {
                    var current = level().dimension;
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
                String target = a.string("target", "summary");
                if (target.equals("performance")) {
                    if (dedicated) return THREAD.run(call, () -> json("server", TICKS.report(Dedicated.rate, frozen, false)));
                    return Frames.performance(call);
                }
                return THREAD.run(call, () -> switch (target) {
                    case "options", "keys" -> Settings.state(a);
                    case "menu", "navigation", "mining", "redstone" -> Inspect.state(a);
                    case "events" -> events(a);
                    case "sounds" -> Sounds.state(a);
                    case "recipe" -> Recipes.read(a.string("id"));
                    default -> Reads.state(a);
                });
            case "mc_tree":
                return THREAD.run(
                        call, () -> a.string("view", "screen").equals("tooltip") ? Screens.tooltip() : Screens.tree());
            case "mc_screenshot":
                if (!a.flag("fixed", false)) return Frames.request(call, reply);
                break;
            case "mc_trace":
                return action.equals("start") ? Trace.start(call) : Trace.stop(call);
            case "mc_wait":
                if (!java.util.Set.of("step", "pause", "resume", "tick_rate", "ticks", "until")
                        .contains(a.string("for"))) return await(call);
        }
        if (!changing.compareAndSet(false, true)) throw new Failure("busy", "another request is changing this game");
        try {
            return switch (call.tool) {
                case "mc_screenshot" -> Frames.request(call, reply);
                case "mc_act" -> {
                    if (!java.util.Set.of("set_option", "reset_options", "bind_key", "reset_keys").contains(action))
                        yield Actions.act(call);
                    var result = THREAD.run(call, () -> Settings.act(a));
                    THREAD.next(call, 1);
                    yield result;
                }
                case "mc_world" -> {
                    var out = THREAD.run(call, () -> {
                        if (action.equals("events")) return Gameplay.record(a);
                        if (action.equals("stop")) {
                            if (dedicated) Tweaks.restoreAll(false);
                            else ClientWorld.restore();
                        }
                        return Commands.execute(call);
                    });
                    if (action.equals("reset")) yield awaitReady(call);
                    yield out;
                }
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

    private static final Simulation simulation = new Simulation(THREAD) {
        long tick() { return World.tick; }
        boolean paused() { return !dedicated && mc.isGamePaused; }
        boolean frozen() { return frozen; }
        void freeze(boolean value) { frozen = value; }
        void steps(int n) { steps = n; }
        float rate() { return dedicated ? Dedicated.rate : mc.timer.ticksPerSecond; }
        void rate(float value) {
            if (dedicated) Dedicated.rate = value;
            else mc.timer.ticksPerSecond = value;
        }
        JsonObject command(String query) { return Commands.run(query); }
    };

    static void afterTick() {
        simulation.boundary();
    }

    private static JsonObject awaitReady(Call call) {
        return THREAD.await(call, () -> "world has not rendered", () -> {
            if (failed != null) throw failed;
            return ready() ? Reads.summary() : null;
        });
    }

    static JsonObject events(Args a) {
        return Bridge.EVENTS.read(a.string("id", a.string("event", "any")),
                a.string("after", null), a.integer("limit", 1, 1000, 100));
    }

    private static JsonElement await(Call call) {
        var a = call.args;
        String what = a.string("for");
        if (what.equals("frames")) return Frames.await(call);
        if (what.equals("screen"))
            return THREAD.await(call, () -> "waiting for screen",
                    () -> Screens.matches(a.string("screen")) ? Screens.tree() : null);
        if (what.equals("block")) {
            var pos = a.pos("pos");
            String block = a.string("block");
            return THREAD.await(call, () -> "waiting for block",
                    () -> Commands.matches(pos, block) ? Reads.block(pos) : null);
        }
        if (what.equals("event") || what.equals("sound")) {
            String[] cursor = {a.string("after", Bridge.EVENTS.cursor())};
            String kind = a.string("event", "any");
            return THREAD.await(call, () -> "waiting for " + what, () -> {
                boolean sound = what.equals("sound");
                var result = sound ? Bridge.EVENTS.sounds(a.string("sound", null), cursor[0], 256)
                        : Bridge.EVENTS.read(kind, cursor[0], 100);
                cursor[0] = result.get("cursor").getAsString();
                var events = result.getAsJsonArray("events");
                if (sound) {
                    var it = events.iterator();
                    while (it.hasNext()) if (it.next().getAsJsonObject().has("problem")) it.remove();
                }
                if (!events.isEmpty()) return result;
                if (Events.OPTIONAL.contains(kind) && !Bridge.EVENTS.records(kind))
                    throw new Failure("not_recorded", "enable " + kind + " with events record first");
                return null;
            });
        }
        return simulation.control(call);
    }
}
