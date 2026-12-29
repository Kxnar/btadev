package dev.btadev;

import java.util.Set;
import java.util.function.IntPredicate;

/** Validate the entire operation before scheduling input or changing simulation state. */
final class Validation {
    private static void targets(Args a, boolean required, String... fields) {
        int n = 0;
        for (String f : fields) if (a.has(f)) n++;
        if (n > 1 || (required && n == 0))
            throw Failure.badRequest((required ? "give one of " : "give at most one of ") + String.join(", ", fields));
    }

    static void check(Call call) {
        Args a = call.args;
        String selector = switch (call.tool) {
            case "mc_state" -> "target";
            case "mc_tree" -> "view";
            case "mc_wait" -> "for";
            default -> "action";
        };
        for (String key : Set.of("target", "view", "for", "action"))
            if (!key.equals(selector) && a.has(key)) throw Failure.badRequest("not used here: " + key);
        switch (call.tool) {
            case "mc_state" -> state(a);
            case "mc_tree" -> {
                a.only();
                if (!Set.of("screen", "tooltip").contains(a.string("view", "screen")))
                    throw Failure.badRequest("unknown tree view");
            }
            case "mc_act" -> input(a);
            case "mc_world" -> {
                switch (a.string("action")) {
                    case "command" -> a.only("command", "side");
                    case "teleport" -> a.only("to", "yaw", "pitch", "dimension");
                    case "setblock" -> a.only("pos", "block", "dimension");
                    case "give" -> a.only("item", "count");
                    case "seed" -> a.only("seed");
                    case "save", "reset", "stop" -> a.only();
                    case "events" -> a.only("events");
                    default -> throw Failure.badRequest("unknown world action");
                }
            }
            case "mc_wait" -> {
                switch (a.string("for")) {
                    case "ready", "resume", "pause" -> a.only();
                    case "screen" -> a.only("screen");
                    case "block" -> a.only("pos", "block", "dimension");
                    case "event" -> a.only("event", "after");
                    case "sound" -> a.only("sound", "after");
                    case "ticks", "step" -> a.only("ticks");
                    case "tick_rate" -> a.only("ticks", "rate");
                    case "until" -> a.only("command", "ticks", "result", "rate");
                    case "frames" -> a.only("frames");
                    default -> throw Failure.badRequest("unknown wait");
                }
            }
            case "mc_trace" -> {
                switch (a.string("action")) {
                    case "start" -> a.only();
                    case "stop" -> {
                        a.only("limit");
                        a.integer("limit", 1, 200, 15);
                    }
                    default -> throw Failure.badRequest("unknown trace action");
                }
            }
            case "mc_reload" -> {
                switch (a.string("action")) {
                    case "assets", "data" -> {
                        a.only("id", "ids", "pack");
                        targets(a, false, "id", "ids");
                    }
                    case "java", "tweak_list" -> a.only();
                    case "tweak_set" -> a.only("id", "value");
                    case "tweak_reset" -> a.only("id");
                    default -> throw Failure.badRequest("unknown reload action");
                }
            }
            case "mc_screenshot" -> {
                switch (a.string("action", "shot")) {
                    case "shot" -> a.only("crop", "stage");
                    case "capture" -> a.only("crop", "stage", "frames", "fixed", "fps", "seed");
                    case "record" -> a.only("crop", "stage", "seconds", "fixed", "fps", "seed", "sound");
                    case "record_stop", "camera_reset", "clear_highlights" -> a.only();
                    case "orbit" -> a.only("pos", "distance", "yaw", "pitch", "speed", "seconds", "over");
                    case "pose" -> a.only("at", "yaw", "pitch", "seconds", "over");
                    case "hitboxes", "chunk_borders" -> a.only("on", "seconds");
                    case "highlight" -> {
                        a.only("pos", "uuid", "seconds");
                        targets(a, true, "pos", "uuid");
                    }
                    default -> throw Failure.badRequest("unknown screenshot action");
                }
                if (a.has("seed") && !a.flag("fixed", false)) throw Failure.badRequest("seed requires fixed");
            }
            default -> throw Failure.badRequest("unknown tool " + call.tool);
        }
        if (a.has("revision")) a.revision();
        if (a.has("side") && !Set.of("server", "client").contains(a.string("side")))
            throw Failure.badRequest("unknown side");
    }

    private static void state(Args a) {
        switch (a.string("target", "summary")) {
            case "summary", "target", "performance" -> a.only();
            case "player" -> a.only("side");
            case "block", "inventory" -> a.only("pos", "dimension", "side");
            case "entity" -> a.only("uuid");
            case "events" -> {
                a.only("after", "limit", "id", "event");
                targets(a, false, "id", "event");
            }
            case "sounds" -> a.only("id", "after", "limit");
            case "environment", "mining", "redstone" -> a.only("pos", "dimension");
            case "region" -> a.only("pos", "to", "dimension");
            case "nearby" -> a.only("pos", "radius", "limit", "type", "dimension");
            case "navigation" -> a.only("uuid", "limit");
            case "nbt" -> {
                a.only("pos", "uuid", "dimension");
                targets(a, true, "pos", "uuid");
            }
            case "menu", "components" -> a.only("slot", "revision", "side");
            case "registry" -> {
                a.only("registry", "id", "namespace", "limit");
                targets(a, false, "id", "namespace");
            }
            case "tag" -> a.only("registry", "id", "limit");
            case "recipe", "resource", "options" -> a.only("id");
            case "keys" -> {
                a.only("id", "contains");
                targets(a, false, "id", "contains");
            }
            default -> throw Failure.badRequest("unknown state target");
        }
    }

    private static void input(Args a) {
        String action = a.string("action");
        switch (action) {
            case "look" -> {
                a.only("yaw", "pitch", "pos", "at", "face", "uuid", "over");
                boolean angles = a.has("yaw") || a.has("pitch");
                targets(a, !angles, "pos", "at", "uuid");
                if (angles && (a.has("pos") || a.has("at") || a.has("uuid")))
                    throw Failure.badRequest("give a look target or angles");
                a.number("yaw", -36000, 36000, 0);
                a.number("pitch", -90, 90, 0);
                a.number("over", 0, 60, 0);
            }
            case "move" -> a.only("direction", "ticks", "sprint");
            case "use" -> a.only("ticks", "modifiers");
            case "attack" -> {
                a.only("ticks", "modifiers", "uuid", "pos", "face");
                targets(a, false, "pos", "uuid");
            }
            case "place" -> {
                a.only("pos", "face", "modifiers");
                a.pos("pos");
            }
            case "interact" -> {
                a.only("pos", "face", "uuid", "modifiers");
                targets(a, true, "pos", "uuid");
            }
            case "key" -> a.only("key", "ticks", "modifiers", "revision");
            case "close" -> a.only("revision");
            case "click" -> a.only("slot", "widget", "part", "xy", "revision", "button", "modifiers", "double");
            case "type" -> a.only("text", "revision", "replace");
            case "hover" -> a.only("slot", "widget", "part", "xy", "revision");
            case "drag" -> {
                a.only("slot", "xy", "to_slot", "to_xy", "revision", "button", "modifiers");
                targets(a, true, "slot", "xy");
                targets(a, true, "to_slot", "to_xy");
            }
            case "scroll" -> a.only("amount", "slot", "widget", "part", "xy", "revision", "modifiers");
            case "dig" -> {
                a.only("pos", "face");
                a.pos("pos");
            }
            case "goto" -> {
                a.only("pos", "via", "sprint");
                a.pos("pos");
            }
            case "follow" -> {
                a.only("uuid", "ticks", "sprint");
                a.string("uuid");
            }
            case "set_option" -> a.only("option", "value");
            case "bind_key" -> a.only("mapping", "key");
            case "reset_options" -> a.only("option");
            case "reset_keys" -> a.only("mapping");
            default -> throw Failure.badRequest("unknown action");
        }
        if (Set.of("click", "hover", "scroll").contains(action))
            targets(a, !action.equals("scroll"), "slot", "widget", "part", "xy");
        if (a.has("face") && !a.has("pos")) throw Failure.badRequest("face requires pos");
    }

    static IntPredicate result(Args a) {
        if (!a.has("result")) return value -> value > 0;
        String s = a.string("result");
        try {
            int dot = s.indexOf("..");
            if (dot < 0) {
                int exact = Integer.parseInt(s);
                return value -> value == exact;
            }
            int min = dot == 0 ? Integer.MIN_VALUE : Integer.parseInt(s.substring(0, dot));
            int max = dot + 2 == s.length() ? Integer.MAX_VALUE : Integer.parseInt(s.substring(dot + 2));
            if (!s.equals("..") && min <= max) return value -> min <= value && value <= max;
        } catch (NumberFormatException ignored) {
        }
        throw Failure.badRequest("invalid result range");
    }
}
