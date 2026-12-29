package dev.btadev;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.lang.reflect.Array;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.minecraft.core.util.collection.NamespaceID;
import net.minecraft.core.world.pos.TilePosc;
import org.joml.Vector3dc;

/**
 * Events a mod reports itself while it is being developed, such as a machine that finished. A mod lists a
 * class under the "btadev:events" entrypoint that is a Consumer. It is given a BiConsumer once, before the
 * first world runs, to call from then on with an ID and a map of details, on any thread. All of these are
 * JDK types, so the mod needs no dependency on this one. A mistake in an event is logged and never thrown
 * into the mod.
 */
final class ModEvents {
    /** Characters and values in one event. */
    private static final int EVENT_SIZE = 4096, DEPTH = 6;

    private static final int COMPLAINTS = 32;

    private static boolean connected;
    private static final Set<String> complained = new HashSet<>();

    private ModEvents() {}

    /** Hands every mod its emitter. Game thread, once a process. */
    @SuppressWarnings("unchecked")
    static void connect() {
        if (connected) return;
        connected = true;
        for (EntrypointContainer<?> source :
                FabricLoader.getInstance().getEntrypointContainers("btadev:events", Object.class)) {
            String mod = source.getProvider().getMetadata().getId();
            try {
                if (!(source.getEntrypoint() instanceof Consumer<?> consumer))
                    throw new IllegalArgumentException("it must be a java.util.function.Consumer");
                ((Consumer<BiConsumer<String, Map<String, ?>>>) consumer)
                        .accept((type, detail) -> emit(mod, type, detail));
            } catch (Exception | LinkageError e) {
                Bridge.LOGGER.warn("The btadev:events entrypoint of {} failed", mod, e);
            }
        }
    }

    private static void emit(String mod, String type, Map<String, ?> detail) {
        String session = Bridge.EVENTS.session();
        if (!World.loaded()) return;
        try {
            if (type == null || type.length() > 128 || !Events.validId(type))
                throw new IllegalArgumentException("its type must be an ID such as " + mod + ":machine_finished");
            int[] left = {EVENT_SIZE};
            JsonObject out = new JsonObject();
            if (detail != null && !detail.isEmpty()) out.add("data", json(detail, left, DEPTH));
            String side = World.onGameThread() ? World.side() : "other";
            // Every event costs something, however little it says.
            int size = type.length() + 64 + EVENT_SIZE - left[0];
            // A worker may have been copying a payload while the game reset its world.
            synchronized (Bridge.EVENTS) {
                if (!session.equals(Bridge.EVENTS.session())) return;
                if (!Bridge.EVENTS.addFromMod(type, side, World.tick, out, size))
                    throw new IllegalArgumentException("there are too many types of events already");
            }
        } catch (RuntimeException e) {
            complain(mod, type, e);
        }
    }

    /** Once for each type, since a machine may well report every tick. */
    private static void complain(String mod, String type, RuntimeException e) {
        synchronized (complained) {
            if (complained.size() >= COMPLAINTS || !complained.add(mod + ' ' + type)) return;
        }
        Bridge.LOGGER.warn(
                "Ignored an event {} of {}: {}",
                type,
                mod,
                e instanceof IllegalArgumentException ? e.getMessage() : e.toString());
    }

    private static void spend(int[] left, int size) {
        left[0] -= size;
        if (left[0] < 0) throw new IllegalArgumentException("it holds more than " + EVENT_SIZE + " characters");
    }

    private static JsonElement text(String text, int[] left) {
        spend(left, text.length());
        return new JsonPrimitive(text);
    }

    /** Copies the value now, because the mod may change it later. */
    private static JsonElement json(Object value, int[] left, int depth) {
        spend(left, 8);
        if (value == null) return JsonNull.INSTANCE;
        if (value instanceof String text) return text(text, left);
        if (value instanceof Boolean flag) return new JsonPrimitive(flag);
        if (value instanceof Number number) {
            // Snapshot mutable numbers as well (for example AtomicInteger).
            String decimal = number.toString();
            if (!Double.isFinite(number.doubleValue())) return text(decimal, left);
            spend(left, decimal.length());
            return new JsonPrimitive(new java.math.BigDecimal(decimal));
        }
        if (value instanceof Character
                || value instanceof Enum<?>
                || value instanceof UUID
                || value instanceof NamespaceID) return text(value.toString(), left);
        if (value instanceof TilePosc pos) return json(Reads.pos(pos), left, 1);
        if (value instanceof Vector3dc pos) return json(new double[] {pos.x(), pos.y(), pos.z()}, left, 1);
        if (depth == 0) throw new IllegalArgumentException("its details are nested too deeply");
        if (value instanceof Map<?, ?> map) {
            JsonObject out = new JsonObject();
            map.forEach((key, item) -> {
                if (!(key instanceof String name))
                    throw new IllegalArgumentException("the keys of its details must be text");
                spend(left, name.length());
                out.add(name, json(item, left, depth - 1));
            });
            return out;
        }
        JsonArray out = new JsonArray();
        if (value instanceof Iterable<?> items) {
            for (Object item : items) out.add(json(item, left, depth - 1));
        } else if (value.getClass().isArray()) {
            for (int i = 0; i < Array.getLength(value); i++) out.add(json(Array.get(value, i), left, depth - 1));
        } else {
            throw new IllegalArgumentException(
                    "its details may hold text, numbers, true/false, positions, IDs, lists and maps, not "
                            + value.getClass().getName());
        }
        return out;
    }
}
