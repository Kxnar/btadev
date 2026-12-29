package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import java.util.*;
import net.minecraft.core.util.phys.HitResult;
import net.minecraft.core.world.pos.TilePos;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/** Feed only this client's event queue. No desktop key presses, cursor automation or clipboard. */
final class Actions {
    private static final Map<String, String> KEYS = Map.ofEntries(
            Map.entry("forward", "W"),
            Map.entry("back", "S"),
            Map.entry("left", "A"),
            Map.entry("right", "D"),
            Map.entry("jump", "SPACE"),
            Map.entry("sneak", "LEFT_SHIFT"),
            Map.entry("shift", "LEFT_SHIFT"),
            Map.entry("control", "LEFT_CONTROL"),
            Map.entry("alt", "LEFT_ALT"),
            Map.entry("inventory", "E"),
            Map.entry("chat", "T"),
            Map.entry("drop", "Q"),
            Map.entry("return", "ENTER"),
            Map.entry("esc", "ESCAPE"));

    static int key(String key) {
        String name = key.toLowerCase(Locale.ROOT).replaceFirst("^key\\.(hotbar\\.)?", "");
        try {
            return GLFW.class
                    .getField("GLFW_KEY_" + KEYS.getOrDefault(name, name.toUpperCase(Locale.ROOT)))
                    .getInt(null);
        } catch (ReflectiveOperationException e) {
            throw Failure.badRequest("unknown key " + key);
        }
    }

    private static void press(int code, boolean down) {
        long win = mc.gameWindow.getHandle();
        var cb = GLFW.glfwSetKeyCallback(win, null);
        if (cb == null) throw new Failure("input_unavailable", "game has no key callback");
        GLFW.glfwSetKeyCallback(win, cb);
        cb.invoke(win, code, 0, down ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE, 0);
        Keyboard.poll();
    }

    static void scroll(double amount) {
        long win = mc.gameWindow.getHandle();
        var cb = GLFW.glfwSetScrollCallback(win, null);
        if (cb == null) throw new Failure("input_unavailable", "game has no scroll callback");
        GLFW.glfwSetScrollCallback(win, cb);
        cb.invoke(win, 0, amount);
        Mouse.poll();
    }

    static void turn(double yaw, double pitch) {
        var p = mc.thePlayer;
        p.setRot((float) yaw, (float) Math.max(-90, Math.min(90, pitch)));
        p.xRotO = p.xRot;
        p.yRotO = p.yRot;
        mc.worldRenderer.getMouseOver(1);
    }

    private static double[] angles(double x, double y, double z) {
        var eye = mc.thePlayer.getPosition(1, true);
        double dx = x - eye.x(), dz = z - eye.z();
        return new double[] {
            Math.toDegrees(Math.atan2(-dx, dz)), -Math.toDegrees(Math.atan2(y - eye.y(), Math.hypot(dx, dz)))
        };
    }

    static double[] aim(Args a) {
        if (a.has("at")) {
            var at = a.position("at");
            return angles(at[0], at[1], at[2]);
        }
        if (a.has("uuid")) {
            var e = Reads.find(a.string("uuid"));
            return angles(e.x, e.y + e.bbHeight * 0.5 - e.heightOffset, e.z);
        }
        if (a.has("pos")) {
            var at = a.pos("pos");
            double[] d = offset(a.string("face", ""));
            return angles(at.x() + .5 + d[0] * .499, at.y() + .5 + d[1] * .499, at.z() + .5 + d[2] * .499);
        }
        return new double[] {
            a.number("yaw", -36000, 36000, mc.thePlayer.yRot), a.number("pitch", -90, 90, mc.thePlayer.xRot)
        };
    }

    private static double[] offset(String face) {
        return switch (face) {
            case "up" -> new double[] {0, 1, 0};
            case "down" -> new double[] {0, -1, 0};
            case "east" -> new double[] {1, 0, 0};
            case "west" -> new double[] {-1, 0, 0};
            case "south" -> new double[] {0, 0, 1};
            case "north" -> new double[] {0, 0, -1};
            default -> new double[3];
        };
    }

    private static void click(Args a, String action) {
        if (mc.currentScreen != null)
            throw new Failure("screen_open", "close the current screen before using the world");
        if (action.equals("place")) {
            var target = a.pos("pos");
            boolean found = false;
            for (String face : List.of("up", "north", "south", "east", "west", "down")) {
                if (a.has("face") && !face.equals(a.string("face"))) continue;
                var d = offset(face);
                var support = new TilePos(target.x() - d[0], target.y() - d[1], target.z() - d[2]);
                if (mc.currentWorld.isAirBlock(support)) continue;
                var rot = angles(
                        target.x() + .5 - d[0] * .501, target.y() + .5 - d[1] * .501, target.z() + .5 - d[2] * .501);
                turn(rot[0], rot[1]);
                if (mc.objectMouseOver instanceof HitResult.Tile h
                        && same(h, support)
                        && h.side.offsetX() == d[0]
                        && h.side.offsetY() == d[1]
                        && h.side.offsetZ() == d[2]) {
                    found = true;
                    break;
                }
            }
            if (!found) throw new Failure("unreachable", "no reachable supporting face");
        } else if (a.has("pos") || a.has("uuid")) {
            var rot = aim(a);
            turn(rot[0], rot[1]);
            if (a.has("pos") && (!(mc.objectMouseOver instanceof HitResult.Tile h) || !same(h, a.pos("pos"))))
                throw new Failure("unreachable", "the requested block is not under the crosshair", Reads.target());
            if (a.has("uuid")
                    && (!(mc.objectMouseOver instanceof HitResult.Entity h)
                            || h.entity != Reads.find(a.string("uuid"))))
                throw new Failure("unreachable", "the requested entity is not under the crosshair", Reads.target());
        }
        boolean attack = action.equals("dig") || action.equals("attack");
        ((dev.btadev.mixin.GameAccess) mc).btadev$click(attack ? 0 : 1, true, false);
    }

    private static boolean same(HitResult.Tile h, TilePos p) {
        return h.tilePos.x() == p.x() && h.tilePos.y() == p.y() && h.tilePos.z() == p.z();
    }

    static JsonObject act(Call call) {
        var a = call.args;
        String action = a.string("action");
        var before = THREAD.run(call, Actions::observe);
        List<Integer> held = new ArrayList<>();
        try {
            if (a.flag("sprint", false))
                THREAD.run(call, () -> {
                    if (!mc.currentWorld.getGameRuleValue(net.minecraft.core.data.gamerule.GameRules.ALLOW_SPRINTING))
                        throw new Failure("sprint_disabled", "enable the BTA allowSprinting game rule first");
                    mc.thePlayer.setSprinting(true);
                    return true;
                });
            if (a.has("modifiers"))
                for (var mod : a.element("modifiers").getAsJsonArray()) hold(call, held, key(mod.getAsString()));
            switch (action) {
                case "key", "move" -> {
                    if (a.has("revision"))
                        THREAD.run(call, () -> {
                            Screens.verify(a);
                            return true;
                        });
                    hold(call, held, key(a.string(action.equals("key") ? "key" : "direction")));
                    Router.advance(call, a.integer("ticks", 1, 1200, 1));
                }
                case "goto", "follow" -> Walk.run(call, action.equals("follow"));
                case "look" -> {
                    var start = THREAD.run(call, () -> new double[] {mc.thePlayer.yRot, mc.thePlayer.xRot});
                    var end = THREAD.run(call, () -> aim(a));
                    int count = Math.max(1, (int) Math.ceil(a.number("over", 0, 60, 0) * 20));
                    for (int i = 1; i <= count; i++) {
                        double t = (double) i / count;
                        THREAD.run(call, () -> {
                            turn(start[0] + (end[0] - start[0]) * t, start[1] + (end[1] - start[1]) * t);
                            return true;
                        });
                        if (i < count) Router.advance(call, 1);
                    }
                }
                case "attack", "use", "dig", "place", "interact" -> {
                    THREAD.run(call, () -> {
                        click(a, action);
                        return true;
                    });
                    int ticks = action.equals("dig") ? 200 : a.integer("ticks", 1, 1200, 1);
                    for (int n = 1; n < ticks; n++) {
                        Router.advance(call, 1);
                        if (!THREAD.run(call, () -> {
                            if (mc.currentScreen != null) return false;
                            if (action.equals("use")) {
                                click(a, action);
                                return true;
                            }
                            if (!(mc.objectMouseOver instanceof HitResult.Tile h)
                                    || (a.has("pos") && !same(h, a.pos("pos")))
                                    || mc.currentWorld.isAirBlock(h.tilePos)) return false;
                            mc.playerController.continueDestroyBlock(h.tilePos, h.side, .5, .5);
                            return true;
                        })) break;
                    }
                }
                case "close", "type", "hover", "click", "drag", "scroll" ->
                    THREAD.run(call, () -> {
                        if (action.equals("close")) {
                            if (mc.currentScreen != null) mc.thePlayer.closeScreen();
                        } else if (action.equals("scroll") && mc.currentScreen == null)
                            scroll(a.number("amount", -100, 100));
                        else Screens.act(a, action);
                        return true;
                    });
                default -> throw Failure.badRequest("unknown action " + action);
            }
        } finally {
            release(held);
            if (a.flag("sprint", false)) THREAD.cleanUp(() -> mc.thePlayer.setSprinting(false));
        }
        Router.advance(call, 2);
        return THREAD.run(
                call,
                () -> json(
                        "changed",
                        !before.equals(observe()),
                        "screen",
                        Screens.name(),
                        "tick",
                        tick,
                        "on_target",
                        Reads.target()));
    }

    private static JsonObject observe() {
        return json(
                "tree",
                Screens.tree(),
                "inventory",
                Reads.inventory(mc.thePlayer.inventory),
                "player",
                Reads.player(),
                "events",
                Bridge.EVENTS.cursor());
    }

    static void hold(Call c, List<Integer> held, int code) {
        THREAD.run(c, () -> {
            press(code, true);
            held.add(code);
            return true;
        });
    }

    static void release(List<Integer> held) {
        if (!held.isEmpty())
            THREAD.cleanUp(() -> {
                for (int key : held) press(key, false);
                held.clear();
            });
    }
}
