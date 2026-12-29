package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import java.util.*;
import net.minecraft.client.gui.container.ScreenContainerAbstract;
import net.minecraft.core.world.pos.TilePos;

/** Snapshot stable fields. Tick counters, camera motion and ambient sounds do not prove an action worked. */
final class Changes {
    private final Object screen = mc.currentScreen;
    private final JsonObject tree = Screens.tree();
    private final JsonArray items = items();
    private final int selected = mc.thePlayer.inventory.getCurrentSlot();
    private final String cursor = Bridge.EVENTS.cursor();
    private final TilePos pos;
    private final JsonObject block;
    final JsonElement position = position();

    Changes(Args args) {
        pos = args.has("pos") ? args.pos("pos") : null;
        block = block();
    }

    static JsonElement position() {
        var p = mc.thePlayer;
        return GSON.toJsonTree(new double[] {round(p.x), round(p.y - p.heightOffset), round(p.z)});
    }

    private JsonObject block() {
        if (pos == null) return null;
        Reads.check(pos);
        return json("pos", Reads.pos(pos), "id", Reads.id(mc.currentWorld.getBlockType(pos)),
                "metadata", mc.currentWorld.getBlockData(pos));
    }

    private static JsonArray items() {
        var list = new JsonArray();
        if (mc.currentScreen instanceof ScreenContainerAbstract gui) {
            for (var slot : gui.inventorySlots.slots) list.add(Reads.item(slot.getItemStack()));
        } else {
            var inventory = mc.thePlayer.inventory;
            for (int i = 0; i < inventory.getContainerSize(); i++) list.add(Reads.item(inventory.getItem(i)));
        }
        return list;
    }

    private static void diff(JsonObject changes, String key, Object from, Object to) {
        if (!Objects.equals(from, to)) changes.add(key, json("from", from, "to", to));
    }

    void report(JsonObject now, JsonObject out, String action) {
        var changes = new JsonObject();
        if (screen != mc.currentScreen) changes.add("screen", json("from", tree.get("screen"), "to", now.get("screen")));
        diff(changes, "selected_slot", selected, mc.thePlayer.inventory.getCurrentSlot());
        diff(changes, "carried", tree.has("carried") ? tree.get("carried") : new JsonObject(),
                now.has("carried") ? now.get("carried") : new JsonObject());
        JsonObject afterBlock = block();
        diff(changes, "block", block, afterBlock);
        if (action.equals("dig") || action.equals("place")) {
            boolean changed = !block.get("id").equals(afterBlock.get("id"));
            out.add("block", afterBlock.get("id"));
            if (action.equals("dig")) out.addProperty("broken", changed);
            else out.addProperty("placed", changed && !mc.currentWorld.isAirBlock(pos));
        }
        if (screen == mc.currentScreen) {
            diff(changes, "text", tree.get("text"), now.get("text"));
            for (String key : List.of("widgets", "parts")) {
                var before = tree.has(key) ? tree.getAsJsonArray(key) : new JsonArray();
                var after = now.has(key) ? now.getAsJsonArray(key) : new JsonArray();
                if (before.size() != after.size()) diff(changes, key.equals("widgets") ? "widget_count" : "part_count",
                        before.size(), after.size());
                else compare(changes, key, before, after, false);
            }
        }
        boolean container = mc.currentScreen instanceof ScreenContainerAbstract;
        if (screen == mc.currentScreen || !container && !(screen instanceof ScreenContainerAbstract))
            compare(changes, container ? "slots" : "inventory", items, items(), true);
        var events = new JsonArray();
        int more = 0;
        for (var event : Bridge.EVENTS.read("any", cursor, 1000).getAsJsonArray("events")) {
            if (event.getAsJsonObject().get("type").getAsString().equals("screen")) continue;
            if (events.size() < 10) events.add(event);
            else more++;
        }
        if (events.size() > 0) changes.add("events", events);
        if (more > 0) changes.addProperty("more_events", more);
        if (changes.size() == 0) out.addProperty("changed", false);
        else out.add("changed", changes);
    }

    private static void compare(JsonObject changes, String key, JsonArray from, JsonArray to, boolean slots) {
        var list = new JsonArray();
        for (int i = 0; i < Math.min(from.size(), to.size()) && list.size() < 20; i++) {
            if (from.get(i).equals(to.get(i))) continue;
            var entry = json("from", from.get(i), "to", to.get(i));
            if (slots) entry.addProperty("slot", i);
            else entry.add("id", to.get(i).getAsJsonObject().get("id"));
            list.add(entry);
        }
        if (list.size() > 0) changes.add(key, list);
    }
}
