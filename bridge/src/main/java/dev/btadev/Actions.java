package dev.btadev;

import static dev.btadev.World.*;

import com.github.zarzelcow.legacylwjgl3.implementation.glfw.GLFWKeyboardImplementation;
import com.google.gson.*;
import java.util.*;
import net.minecraft.client.input.InputDevice;
import net.minecraft.core.util.helper.Side;
import net.minecraft.core.util.phys.HitResult;
import net.minecraft.core.world.pos.TilePos;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/** Feed only this client's event queue. No desktop key presses, cursor automation or clipboard. */
public final class Actions {
    private static final Map<String, String> ALIASES = Map.of(
            "shift", "LEFT_SHIFT", "control", "LEFT_CONTROL", "ctrl", "LEFT_CONTROL",
            "alt", "LEFT_ALT", "return", "ENTER", "esc", "ESCAPE");

    record Key(boolean mouse, int code) {
        String name() {
            if (mouse) return "key.mouse." + switch (code) {
                case 0 -> "left";
                case 1 -> "right";
                case 2 -> "middle";
                default -> Integer.toString(code + 1);
            };
            return "key.keyboard." + Keyboard.getKeyName(GLFWKeyboardImplementation.translateKeyFromGLFW(code))
                    .toLowerCase(Locale.ROOT);
        }

        void press(boolean down) {
            long win = mc.gameWindow.getHandle();
            int state = down ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE;
            if (mouse) {
                var cb = GLFW.glfwSetMouseButtonCallback(win, null);
                if (cb == null) throw new Failure("input_unavailable", "game has no mouse callback");
                GLFW.glfwSetMouseButtonCallback(win, cb);
                cb.invoke(win, code, state, 0);
                Mouse.poll();
            } else {
                var cb = GLFW.glfwSetKeyCallback(win, null);
                if (cb == null) throw new Failure("input_unavailable", "game has no key callback");
                GLFW.glfwSetKeyCallback(win, cb);
                cb.invoke(win, code, 0, state, 0);
                Keyboard.poll();
            }
        }
    }

    static Key key(String value) {
        String name = value.toLowerCase(Locale.ROOT);
        var binding = Settings.mapping(name.startsWith("key.") ? value : "key." + value);
        if (binding != null) {
            if (!binding.isBound()) throw new Failure("unbound", value + " is unbound");
            if (binding.getInputDevice() == InputDevice.mouse) return new Key(true, binding.getKeyCode());
            if (binding.getInputDevice() == InputDevice.keyboard) {
                // BTA stores LWJGL 2 scan codes but its callbacks take GLFW codes.
                for (int i = GLFW.GLFW_KEY_SPACE; i <= GLFW.GLFW_KEY_LAST; i++)
                    if (GLFWKeyboardImplementation.translateKeyFromGLFW(i) == binding.getKeyCode())
                        return new Key(false, i);
            }
            throw new Failure("input_unavailable", "unsupported binding for " + value);
        }
        name = name.replaceFirst("^key\\.(keyboard\\.)?", "");
        if (name.startsWith("mouse.")) {
            int button = switch (name.substring(6)) {
                case "left", "1" -> 0;
                case "right", "2" -> 1;
                case "middle", "3" -> 2;
                case "4", "5", "6", "7", "8" -> name.charAt(6) - '1';
                default -> throw Failure.badRequest("unknown mouse button " + value);
            };
            return new Key(true, button);
        }
        try {
            int code = GLFW.class.getField("GLFW_KEY_" + ALIASES.getOrDefault(name,
                    name.replace('.', '_').toUpperCase(Locale.ROOT))).getInt(null);
            if (code >= GLFW.GLFW_KEY_SPACE && code <= GLFW.GLFW_KEY_LAST
                    && GLFWKeyboardImplementation.translateKeyFromGLFW(code) != Keyboard.KEY_NONE)
                return new Key(false, code);
        } catch (ReflectiveOperationException ignored) {
            // Unknown physical key.
        }
        throw Failure.badRequest("unknown key " + value);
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

    static String face(Side side) {
        return switch (side) {
            case TOP -> "up";
            case BOTTOM -> "down";
            default -> side.name().toLowerCase(Locale.ROOT);
        };
    }

    private static final List<Side> SIDES = List.of(Side.TOP, Side.NORTH, Side.SOUTH, Side.EAST, Side.WEST, Side.BOTTOM);
    private static final double[] SAMPLES = {.5, .2, .8, .05, .95};

    private static Side side(Args a) {
        if (!a.has("face")) return null;
        for (Side s : SIDES) if (face(s).equals(a.string("face"))) return s;
        throw Failure.badRequest("unknown face " + a.string("face"));
    }

    private static boolean hits(TilePos pos, Side side) {
        return mc.objectMouseOver instanceof HitResult.Tile h && (side == null || h.side == side)
                && h.tilePos.x() == pos.x() && h.tilePos.y() == pos.y() && h.tilePos.z() == pos.z();
    }

    private static double distance(TilePos p) {
        var eye = mc.thePlayer.getPosition(1, true);
        double x = Math.max(0, Math.abs(eye.x() - p.x() - .5) - .5);
        double y = Math.max(0, Math.abs(eye.y() - p.y() - .5) - .5);
        double z = Math.max(0, Math.abs(eye.z() - p.z() - .5) - .5);
        return Math.sqrt(x * x + y * y + z * z);
    }

    private static boolean aimBlock(TilePos pos, Side wanted) {
        var b = mc.currentWorld.getBlockType(pos).getBoundsFromState(mc.currentWorld, pos);
        for (Side s : SIDES) {
            if (wanted != null && wanted != s) continue;
            for (double u : SAMPLES) for (double v : SAMPLES) {
                double x = s.offsetX() == 0 ? u : .5 + .499 * s.offsetX();
                double y = s.offsetY() == 0 ? v : .5 + .499 * s.offsetY();
                double z = s.offsetZ() == 0 ? (s.offsetX() == 0 ? v : u) : .5 + .499 * s.offsetZ();
                var rot = angles(pos.x() + b.minX() + x * (b.maxX() - b.minX()),
                        pos.y() + b.minY() + y * (b.maxY() - b.minY()),
                        pos.z() + b.minZ() + z * (b.maxZ() - b.minZ()));
                turn(rot[0], rot[1]);
                if (hits(pos, wanted)) return true;
            }
        }
        return false;
    }

    private static void target(Args a, String action) {
        double yaw = mc.thePlayer.yRot, pitch = mc.thePlayer.xRot;
        try {
            aim(a, action);
        } catch (Failure e) {
            // Searching for a visible point tries several rotations. A failed search must not leave the last one.
            turn(yaw, pitch);
            throw e;
        }
    }

    private static void aim(Args a, String action) {
        boolean look = action.equals("look");
        if (a.has("pos")) {
            var p = a.pos("pos");
            Reads.check(p);
            var side = side(a);
            var world = mc.currentWorld;
            if (action.equals("place")) {
                var held = mc.thePlayer.inventory.getCurrentItem();
                if (held == null || held.stackSize <= 0)
                    throw new Failure("empty_hand", "select an item before placing");
                if (!world.isAirBlock(p) && !world.getBlockType(p).getMaterial().isReplaceable())
                    throw new Failure("occupied", "the destination is occupied", Reads.block(p));
            } else if (look && side == null) {
                var rot = angles(p.x() + .5, p.y() + .5, p.z() + .5);
                turn(rot[0], rot[1]);
                return;
            } else if (world.isAirBlock(p)) throw new Failure("nothing_there", "the requested block is air");
            if (distance(p) > mc.thePlayer.getGamemode().getBlockReachDistance())
                throw new Failure("out_of_reach", "the block is beyond the player's reach");
            if (action.equals("place")) {
                for (Side s : SIDES) {
                    if (side != null && s != side) continue;
                    var support = new TilePos(p.x() - s.offsetX(), p.y() - s.offsetY(), p.z() - s.offsetZ());
                    if (support.y() < 0 || support.y() >= world.getHeightBlocks()) continue;
                    try {
                        Reads.check(support);
                    } catch (Failure e) {
                        if (side == null && e.code.equals("not_loaded")) continue;
                        throw e;
                    }
                    if (!world.isAirBlock(support) && aimBlock(support, s)) return;
                }
                throw new Failure("not_visible", "no reachable supporting face");
            }
            if (!aimBlock(p, side)) throw new Failure("not_visible", "the requested block or face is not visible");
        } else if (a.has("uuid")) {
            var e = Reads.find(a.string("uuid"));
            var rot = angles(e.x, e.y + e.bbHeight * .5 - e.heightOffset, e.z);
            turn(rot[0], rot[1]);
            if (!look && (!(mc.objectMouseOver instanceof HitResult.Entity h) || h.entity != e)) {
                var eye = mc.thePlayer.getPosition(1, true);
                double range = mc.thePlayer.getGamemode().getEntityReachDistance();
                if (eye.distance(e.x, e.y + e.bbHeight * .5 - e.heightOffset, e.z) > range + e.bbWidth)
                    throw new Failure("out_of_reach", "the entity is beyond the player's reach");
                throw new Failure("not_visible", "the requested entity is not under the crosshair");
            }
        } else if (a.has("at")) {
            var at = a.position("at");
            var rot = angles(at[0], at[1], at[2]);
            turn(rot[0], rot[1]);
        } else turn(a.number("yaw", -36000, 36000, mc.thePlayer.yRot),
                a.number("pitch", -90, 90, mc.thePlayer.xRot));
    }

    private record Dig(TilePos pos, Side side, int id, long until) {}
    private static Dig digging;

    public static boolean mining(boolean pressed) {
        var d = digging;
        return d == null ? pressed : loaded() && tick < d.until && mc.currentScreen == null
                && hits(d.pos, d.side) && Reads.resident(d.pos) && mc.currentWorld.getBlockType(d.pos).id() == d.id;
    }

    private static void worldAction(Call call, String action, JsonObject out) {
        var a = call.args;
        boolean dig = action.equals("dig");
        boolean attack = dig || action.equals("attack");
        int ticks = dig ? 1200 : a.integer("ticks", 1, 1200, 1);
        TilePos pos = a.has("pos") ? a.pos("pos") : null;
        long start = THREAD.run(call, () -> {
            free();
            target(a, action);
            out.add("target", Reads.target());
            if (mc.objectMouseOver instanceof HitResult.Tile h && attack) {
                var block = mc.currentWorld.getBlockType(h.tilePos);
                if (dig) {
                    var player = mc.thePlayer;
                    var mode = player.getGamemode();
                    var stack = player.getCurrentEquippedItem();
                    if (!mode.canInteract() || player.getHeldObject() != null || !mc.currentWorld.canMineBlock(player, pos))
                        throw new Failure("restricted", "the player cannot mine this block");
                    if (mode.hasBlockBreakingAnimation()) {
                        if (!(block.getStrength(mc.currentWorld, h.tilePos, h.side, player) > 0))
                            throw new Failure("unbreakable", Reads.id(block) + " cannot be mined");
                    } else if (stack != null && stack.getItem().hasTag(net.minecraft.core.item.tag.ItemTags.PREVENT_CREATIVE_MINING))
                        throw new Failure("restricted", "the held item prevents creative mining");
                }
                var p = new TilePos(h.tilePos.x(), h.tilePos.y(), h.tilePos.z());
                digging = new Dig(p, side(a), block.id(), tick + ticks);
            }
            ((dev.btadev.mixin.GameAccess) mc).btadev$click(attack ? 0 : 1, true, false);
            return tick;
        });
        if (dig) {
            while (THREAD.run(call, () -> {
                Reads.check(pos);
                if (mc.currentWorld.getBlockType(pos).id() != digging.id) return false;
                if (tick >= digging.until) throw new Failure("timeout", "block did not break in time");
                if (!mining(false)) throw new Failure("target_lost", "crosshair left the requested block");
                return true;
            })) Router.advance(call, 1);
        } else if (ticks > 1 && action.equals("use")) {
            for (int i = 1; i < ticks; i++) {
                Router.advance(call, 1);
                if (i % 4 == 0 && !THREAD.run(call, () -> {
                    if (mc.currentScreen != null) return false;
                    ((dev.btadev.mixin.GameAccess) mc).btadev$click(1, true, true);
                    return true;
                })) break;
            }
        } else if (attack) Router.advance(call, ticks);
        THREAD.run(call, () -> {
            if (dig) out.addProperty("ticks", tick - start);
            out.add("acknowledgement", json("status", "local", "tick", tick));
            return true;
        });
    }

    private static void free() {
        if (mc.currentScreen != null)
            throw new Failure("screen_open", "close the current screen first", json("screen", Screens.describe()));
    }

    static JsonObject act(Call call) {
        Args a = call.args;
        String action = a.string("action");
        var held = new ArrayList<Key>();
        var out = json("dispatched", true);
        boolean sprint = a.flag("sprint", false);
        boolean move = action.equals("move");
        boolean[] startedSprint = {false};
        boolean screen = Set.of("close", "type", "hover", "click", "drag", "scroll").contains(action);
        int ticks = a.integer("ticks", 1, 1200, move ? 20 : 1);
        Changes before;
        try {
            before = THREAD.run(call, () -> {
                if (a.has("revision")) Screens.verify(a);
                if (!screen && !action.equals("key")) free();
                if (a.has("pos")) Reads.check(a.pos("pos"));
                if (a.has("at")) a.position("at");
                if (a.has("over")) a.number("over", 0, 60);
                if (a.has("uuid")) Reads.find(a.string("uuid"));
                if (a.has("face")) side(a);
                if (a.has("via")) for (var waypoint : a.positions("via", 32)) Reads.check(waypoint);
                var modifiers = new ArrayList<Key>();
                if (a.has("modifiers")) {
                    var list = a.element("modifiers");
                    if (!list.isJsonArray() || list.getAsJsonArray().size() > 8)
                        throw Failure.badRequest("modifiers must be a short list of keys");
                    for (var mod : list.getAsJsonArray()) {
                        if (!mod.isJsonPrimitive() || !mod.getAsJsonPrimitive().isString())
                            throw Failure.badRequest("expected a modifier key");
                        modifiers.add(key(mod.getAsString()));
                    }
                }
                Key main = null;
                if (move || action.equals("key")) {
                    String name = a.string(move ? "direction" : "key");
                    if (move && !Set.of("forward", "back", "left", "right", "jump", "sneak").contains(name))
                        throw Failure.badRequest("unknown direction " + name);
                    main = key(name);
                }
                if (sprint && !mc.currentWorld.getGameRuleValue(net.minecraft.core.data.gamerule.GameRules.ALLOW_SPRINTING))
                    throw new Failure("sprint_disabled", "enable the BTA allowSprinting game rule first");
                var changes = new Changes(a);
                Runnable pressModifiers = () -> modifiers.forEach(k -> press(held, k));
                if (screen) Screens.act(a, action, pressModifiers, out);
                else {
                    pressModifiers.run();
                    if (sprint && !mc.thePlayer.isSprinting()) {
                        mc.thePlayer.setSprinting(true);
                        startedSprint[0] = true;
                    }
                    if (main != null) {
                        press(held, main);
                        out.addProperty("key", main.name());
                    }
                }
                return changes;
            });
            if (!screen && !move && !action.equals("key") && !held.isEmpty()) Router.advance(call, 2);
            switch (action) {
                case "key", "move" -> {
                    Router.advance(call, ticks);
                    out.addProperty("ticks", ticks);
                }
                case "goto", "follow" -> Walk.run(call, action.equals("follow"));
                case "look" -> {
                    int count = Math.max(1, (int) Math.ceil(a.number("over", 0, 60, 0) * 20));
                    var rot = THREAD.run(call, () -> {
                        free();
                        var p = mc.thePlayer;
                        double yaw = p.yRot, pitch = p.xRot;
                        target(a, action);
                        double[] result = {yaw, pitch, p.yRot, p.xRot};
                        if (count > 1) turn(yaw, pitch);
                        return result;
                    });
                    for (int i = 1; count > 1 && i <= count; i++) {
                        double t = (double) i / count;
                        THREAD.run(call, () -> {
                            turn(rot[0] + (rot[2] - rot[0]) * t, rot[1] + (rot[3] - rot[1]) * t);
                            return true;
                        });
                        if (i < count) Router.advance(call, 1);
                    }
                }
                case "attack", "use", "dig", "place", "interact" -> worldAction(call, action, out);
                default -> {
                    if (!screen) throw Failure.badRequest("unknown action " + action);
                }
            }
        } finally {
            release(held);
            if (sprint || action.equals("dig") || action.equals("attack")) THREAD.cleanUp(() -> {
                if (digging != null) {
                    digging = null;
                    if (loaded()) mc.playerController.stopDestroyBlock();
                }
                if (startedSprint[0] && loaded()) mc.thePlayer.setSprinting(false);
            });
        }
        Router.advance(call, 2);
        return THREAD.run(call, () -> {
            var tree = Screens.tree();
            out.add("screen", tree.get("screen"));
            out.addProperty("screen_name", Screens.name());
            out.add("revision", tree.get("revision"));
            out.addProperty("tick", tick);
            if (action.equals("look")) {
                mc.worldRenderer.getMouseOver(1);
                if (a.has("face") && !hits(a.pos("pos"), side(a)))
                    throw new Failure("target_lost", "the requested face left the crosshair");
                out.addProperty("yaw", round(mc.thePlayer.yRot));
                out.addProperty("pitch", round(mc.thePlayer.xRot));
                out.add("target", Reads.target());
                if (a.has("pos")) out.addProperty("on_target", hits(a.pos("pos"), side(a)));
            }
            if (move || action.equals("goto") || action.equals("follow")) {
                out.add("from", before.position);
                out.add("position", Changes.position());
            }
            before.report(tree, out, action);
            return out;
        });
    }

    private static void press(List<Key> held, Key key) {
        if (held.contains(key)) return;
        key.press(true);
        held.add(key);
    }

    static void hold(Call c, List<Key> held, String name) {
        THREAD.run(c, () -> {
            press(held, key(name));
            return true;
        });
    }

    static void release(List<Key> held) {
        if (!held.isEmpty()) THREAD.cleanUp(() -> {
            for (int i = held.size() - 1; i >= 0; i--) held.get(i).press(false);
            held.clear();
        });
    }
}
