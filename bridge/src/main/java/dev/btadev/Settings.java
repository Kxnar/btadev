package dev.btadev;

import static net.minecraft.client.option.GameSettings.*;

import com.google.gson.*;
import java.lang.reflect.Field;
import java.util.*;
import net.minecraft.client.input.InputDevice;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.option.Option;
import net.minecraft.core.lang.I18n;
import org.lwjgl.input.Keyboard;

/** Game-thread overrides. Capture both the native value and its exact disk representation before callbacks run. */
public final class Settings {
    private Settings() {}

    private record Original<T>(T value, String disk) {}
    private static final Map<Option<?>, Original<?>> options = new LinkedHashMap<>();
    private static final Map<KeyBinding, Original<Key>> keys = new LinkedHashMap<>();

    public static String saved(Option<?> option) {
        var before = options.get(option);
        return before == null ? option.toOptionsString() : before.disk;
    }

    public static String saved(KeyBinding binding) {
        var before = keys.get(binding);
        return before == null ? binding.toOptionsString() : before.disk;
    }

    // Only expose settings that do not change the host, network, sound or world readiness.
    private static final Map<String, Option<?>> allowed = new LinkedHashMap<>();
    static {
        allowed.put("guiScale", GUI_SCALE);
        allowed.put("fov", FOV);
        allowed.put("gamma", GAMMA);
        allowed.put("bobView", VIEW_BOBBING);
        allowed.put("particles", PARTICLES_QUALITY);
        allowed.put("renderClouds", CLOUDS);
        allowed.put("cloudQuality", CLOUD_QUALITY);
        allowed.put("entityShadows", ENTITY_SHADOWS);
        allowed.put("ao", AMBIENT_OCCLUSION);
        allowed.put("vignette", VIGNETTE);
        allowed.put("showSubtitles", SUBTITLES);
        allowed.put("toggleCrouch", SNEAK_TOGGLE);
        allowed.put("fovModification", FOV_MODIFICATION);
        allowed.put("screenMotionEffects", SCREEN_MOTION_EFFECTS);
        allowed.put("chatVisibility", chatVisibility);
    }

    static JsonElement state(Args a) {
        JsonObject out = new JsonObject();
        JsonArray list = new JsonArray();
        switch (a.string("target")) {
            case "options" -> {
                a.only("id");
                if (a.has("id")) return optionJson(option(a.string("id")));
                allowed.values().forEach(o -> list.add(optionJson(o)));
                out.add("options", list);
            }
            case "keys" -> {
                a.only("id", "contains");
                if (a.has("id") && a.has("contains")) throw Failure.badRequest("name either id or contains");
                Mappings mappings = new Mappings();
                if (a.has("id")) return mappings.json(requireMapping(a.string("id")));
                String contains = a.string("contains", "").toLowerCase(Locale.ROOT);
                JsonArray unbound = new JsonArray(), conflicting = new JsonArray();
                for (KeyBinding binding : mappings.all) {
                    JsonObject entry = mappings.json(binding);
                    if (!contains.isEmpty() && !entry.toString().toLowerCase(Locale.ROOT).contains(contains)) continue;
                    list.add(entry);
                    if (!binding.isBound()) unbound.add(binding.getId());
                    if (entry.has("conflicts")) conflicting.add(binding.getId());
                }
                out.add("keys", list);
                out.add("unbound", unbound);
                out.add("conflicting", conflicting);
            }
            default -> throw Failure.badRequest("unknown settings target");
        }
        return out;
    }

    static JsonElement act(Args a) {
        JsonArray reset = new JsonArray();
        switch (a.string("action")) {
            case "set_option" -> {
                a.only("option", "value");
                Option<?> option = option(a.string("option"));
                set(option, convert(option, a));
                return optionJson(option);
            }
            case "bind_key" -> {
                a.only("mapping", "key");
                KeyBinding binding = requireMapping(a.string("mapping"));
                Key key = Key.parse(binding, a.string("key"));
                keys.computeIfAbsent(binding, b -> new Original<>(Key.current(b), b.toOptionsString()));
                key.apply(binding);
                if (key.equals(keys.get(binding).value)) keys.remove(binding);
                return new Mappings().json(binding);
            }
            case "reset_options" -> {
                a.only("option");
                Option<?> only = a.has("option") ? option(a.string("option")) : null;
                for (Option<?> o : List.copyOf(options.keySet())) {
                    if (only != null && o != only) continue;
                    reset(o);
                    reset.add(id(o));
                }
            }
            case "reset_keys" -> {
                a.only("mapping");
                KeyBinding only = a.has("mapping") ? requireMapping(a.string("mapping")) : null;
                for (KeyBinding b : List.copyOf(keys.keySet())) {
                    if (only != null && b != only) continue;
                    reset(b);
                    reset.add(b.getId());
                }
            }
            default -> throw Failure.badRequest("unknown settings action");
        }
        JsonObject out = new JsonObject();
        out.add("reset", reset);
        return out;
    }

    private static Option<?> option(String id) {
        Option<?> option = allowed.get(id);
        if (option == null) option = getOption(id);
        if (option == null || !allowed.containsValue(option)) throw new Failure("not_found", "no editable option " + id);
        return option;
    }

    private static String id(Option<?> option) {
        for (var entry : allowed.entrySet()) if (entry.getValue() == option) return entry.getKey();
        throw new IllegalArgumentException(option.id);
    }

    private static JsonPrimitive value(Option<?> option, Object value) {
        if (option == FOV) return new JsonPrimitive((int) (30 + (Float) value * 100));
        if (value instanceof Number n) return new JsonPrimitive(n);
        if (value instanceof Boolean b) return new JsonPrimitive(b);
        return new JsonPrimitive(((Enum<?>) value).name().toLowerCase(Locale.ROOT));
    }

    private static JsonObject optionJson(Option<?> option) {
        JsonObject out = new JsonObject();
        out.addProperty("id", id(option));
        out.add("value", value(option, option.value));
        if (options.containsKey(option)) out.add("original", value(option, options.get(option).value));
        if (option.value instanceof Number) {
            out.addProperty("min", option == FOV ? 30 : 0);
            out.addProperty("max", option == FOV ? 130 : option == GUI_SCALE ? GUI_SCALE.size() : 1);
            if (option == GUI_SCALE) out.addProperty("effective", World.mc.resolution.getScale());
        } else {
            JsonArray values = new JsonArray();
            if (option.value instanceof Enum<?> e) {
                for (var constant : e.getDeclaringClass().getEnumConstants()) values.add(value(option, constant));
            } else {
                values.add(false);
                values.add(true);
            }
            out.add("values", values);
        }
        return out;
    }

    private static Object convert(Option<?> option, Args a) {
        if (option == FOV) {
            int degrees = a.integer("value", 30, 130);
            // The native default is a fraction between degree steps. Round-tripping its displayed
            // degrees should reinstate that exact fraction and end the override.
            float original = options.containsKey(FOV) ? (Float) options.get(FOV).value : FOV.value;
            return value(FOV, original).getAsInt() == degrees ? original : (degrees - 30) / 100f;
        }
        if (option == GUI_SCALE) return a.integer("value", 0, GUI_SCALE.size());
        if (option == GAMMA) return (float) a.number("value", 0, 1);
        JsonElement raw = a.element("value");
        if (raw.isJsonPrimitive()) {
            JsonPrimitive p = raw.getAsJsonPrimitive();
            if (option.value instanceof Boolean) {
                if (p.isBoolean()) return p.getAsBoolean();
                if (p.getAsString().equals("on")) return true;
                if (p.getAsString().equals("off")) return false;
            } else if (option.value instanceof Enum<?> e) {
                for (var constant : e.getDeclaringClass().getEnumConstants())
                    if (value(option, constant).equals(p)) return constant;
            }
        }
        throw Failure.badRequest(id(option) + " must be one of " + optionJson(option).get("values"));
    }

    @SuppressWarnings("unchecked")
    private static void apply(Option<?> option, Object value) {
        Option<Object> writable = (Option<Object>) option;
        if (option == GUI_SCALE) writable.set(Math.min((Integer) value, GUI_SCALE.size()));
        else writable.set(value);
        // BTA cycles the largest scale to auto. Both render identically, but remember the explicit choice.
        option.onUpdate();
        if (option == GUI_SCALE) writable.set(value);
    }

    private static void set(Option<?> option, Object value) {
        options.computeIfAbsent(option, o -> new Original<>(o.value, o.toOptionsString()));
        try {
            apply(option, value);
            if (!option.value.equals(value)) throw new Failure("not_applied", id(option) + " rejected the new value");
        } catch (RuntimeException ex) {
            reset(option);
            throw ex;
        }
        if (value.equals(options.get(option).value)) options.remove(option);
    }

    private static void reset(Option<?> option) {
        apply(option, options.get(option).value);
        options.remove(option);
    }

    private static void reset(KeyBinding binding) {
        keys.get(binding).value.apply(binding);
        keys.remove(binding);
    }

    static void restore() {
        for (Option<?> option : List.copyOf(options.keySet())) {
            try {
                reset(option);
            } catch (RuntimeException ex) {
                Bridge.LOGGER.warn("Could not restore " + option.id, ex);
            }
        }
        for (KeyBinding binding : List.copyOf(keys.keySet())) reset(binding);
    }

    static KeyBinding mapping(String id) {
        return id.equals("key.use") ? KEY_INTERACT : getKeyBinding(id);
    }

    private static KeyBinding requireMapping(String id) {
        KeyBinding binding = mapping(id);
        if (binding == null) throw new Failure("not_found", "no key mapping " + id);
        return binding;
    }

    /** BTA stores LWJGL 2 key indices, even though it receives GLFW events. */
    private record Key(InputDevice device, int code) {
        static Key current(KeyBinding b) {
            return new Key(b.getInputDevice(), b.getKeyCode());
        }

        static Key defaults(KeyBinding b) {
            return new Key(b.getDefaultInputDevice(), b.getDefaultKeyCode());
        }

        void apply(KeyBinding binding) {
            binding.bind(device, code);
        }

        private static final Map<String, String> names = Map.ofEntries(
                Map.entry("LSHIFT", "left.shift"), Map.entry("RSHIFT", "right.shift"),
                Map.entry("LCONTROL", "left.control"), Map.entry("RCONTROL", "right.control"),
                Map.entry("LMENU", "left.alt"), Map.entry("RMENU", "right.alt"),
                Map.entry("LMETA", "left.win"), Map.entry("RMETA", "right.win"),
                Map.entry("LBRACKET", "left.bracket"), Map.entry("RBRACKET", "right.bracket"),
                Map.entry("RETURN", "enter"), Map.entry("BACK", "backspace"),
                Map.entry("PRIOR", "page.up"), Map.entry("NEXT", "page.down"),
                Map.entry("CAPITAL", "caps.lock"), Map.entry("SCROLL", "scroll.lock"),
                Map.entry("NUMLOCK", "num.lock"), Map.entry("PRINT_SCREEN", "print.screen"),
                Map.entry("EQUALS", "equal"), Map.entry("GRAVE", "grave.accent"),
                Map.entry("DECIMAL", "keypad.decimal"), Map.entry("DIVIDE", "keypad.divide"),
                Map.entry("MULTIPLY", "keypad.multiply"), Map.entry("SUBTRACT", "keypad.subtract"),
                Map.entry("ADD", "keypad.add"), Map.entry("NUMPADENTER", "keypad.enter"),
                Map.entry("NUMPADEQUALS", "keypad.equal"));

        String name() {
            if (device == null) return null;
            if (device == InputDevice.mouse) return "key.mouse." + switch (code) {
                case 0 -> "left";
                case 1 -> "right";
                case 2 -> "middle";
                default -> Integer.toString(code + 1);
            };
            if (device != InputDevice.keyboard) return device.getKeyName(code);
            String raw = Keyboard.getKeyName(code);
            if (raw == null) return "key.keyboard." + code;
            return "key.keyboard." + names.getOrDefault(raw, raw.toLowerCase(Locale.ROOT).replace("numpad", "keypad."));
        }

        static Key parse(KeyBinding binding, String text) {
            String name = text.toLowerCase(Locale.ROOT);
            if (name.equals("none")) return new Key(null, -1);
            if (name.equals("default")) return defaults(binding);
            if (mapping(text) != null) throw Failure.badRequest(text + " is a mapping, not a key");
            if (name.startsWith("key.mouse.")) name = name.substring(4);
            if (name.startsWith("mouse.")) {
                int button = switch (name.substring(6)) {
                    case "left" -> 0;
                    case "right" -> 1;
                    case "middle" -> 2;
                    default -> name.matches("mouse\\.[1-8]") ? name.charAt(6) - '1' : -1;
                };
                if (button < 0) throw Failure.badRequest("unknown mouse button " + text);
                return new Key(InputDevice.mouse, button);
            }
            if (name.startsWith("key.keyboard.")) name = name.substring(13);
            String raw = switch (name) {
                case "shift" -> "LSHIFT";
                case "control", "ctrl" -> "LCONTROL";
                case "alt" -> "LMENU";
                case "esc", "escape" -> throw Failure.badRequest("escape always leaves the screen, use none to unbind");
                default -> name.toUpperCase(Locale.ROOT).replace("KEYPAD.", "NUMPAD");
            };
            for (var entry : names.entrySet()) if (entry.getValue().equals(name)) raw = entry.getKey();
            int code = Keyboard.getKeyIndex(raw);
            if (code == Keyboard.KEY_NONE) throw Failure.badRequest("unknown key " + text);
            return new Key(InputDevice.keyboard, code);
        }
    }

    private static final class Mappings {
        final List<KeyBinding> all = getAllKeys().stream().sorted(Comparator.comparing(KeyBinding::getId)).toList();
        final Set<KeyBinding> vanilla = new HashSet<>();
        final Map<Key, List<KeyBinding>> byKey = new HashMap<>();

        Mappings() {
            for (Field field : GameSettings.class.getFields()) {
                if (field.getType() != KeyBinding.class) continue;
                try {
                    vanilla.add((KeyBinding) field.get(null));
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }
            for (KeyBinding b : all) {
                if (b.isBound()) byKey.computeIfAbsent(Key.current(b), k -> new ArrayList<>()).add(b);
            }
        }

        JsonObject json(KeyBinding b) {
            Key key = Key.current(b);
            boolean debug = DEBUG_KEYS.contains(b);
            JsonObject out = new JsonObject();
            out.addProperty("id", b.getId());
            out.addProperty("name", I18n.getInstance().translateKey(b.getId()));
            out.addProperty("category", debug ? "debug" : vanilla.contains(b) ? "minecraft" : "mod");
            out.addProperty("vanilla", vanilla.contains(b));
            out.addProperty("key", key.name());
            out.addProperty("default", Key.defaults(b).name());
            if (keys.containsKey(b)) out.addProperty("original", keys.get(b).value.name());
            if (debug) out.addProperty("needs_f3", true);
            JsonArray conflicts = new JsonArray();
            for (KeyBinding other : byKey.getOrDefault(key, List.of())) {
                if (other == b || debug != DEBUG_KEYS.contains(other)) continue;
                if (vanilla.contains(b) && vanilla.contains(other) && b.isDefault() && other.isDefault()) continue;
                conflicts.add(other.getId());
            }
            if (conflicts.size() > 0) out.add("conflicts", conflicts);
            return out;
        }
    }
}
