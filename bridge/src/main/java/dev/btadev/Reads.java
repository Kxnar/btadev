package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import com.mojang.nbt.tags.CompoundTag;
import java.util.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.tag.BlockTags;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.data.tag.Tag;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.item.Item;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.item.tag.ItemTags;
import net.minecraft.core.player.inventory.container.Container;
import net.minecraft.core.util.phys.HitResult;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;

/** Registry names always come from the running client, including entries owned by mods. */
final class Reads {
    static String id(Block<?> b) {
        return b == null ? "minecraft:air" : b.namespaceId().toString();
    }

    static int[] pos(TilePosc p) {
        return new int[] {p.x(), p.y(), p.z()};
    }

    static String type(Entity e) {
        var key = e.getDispatcherId();
        return key == null ? e.getClass().getSimpleName() : key.toString();
    }

    static String canonical(String name) {
        return name.contains(":") ? name : "minecraft:" + name;
    }

    static boolean matches(String key, String name) {
        return key.equals(canonical(name))
                || key.replace(":block/", ":").replace(":item/", ":").equals(canonical(name));
    }

    static Block<?> blockType(String name) {
        if (matches("minecraft:air", name)) return Blocks.AIR;
        if (matches("minecraft:chest", name)) return Blocks.CHEST_PLANKS_OAK;
        for (var b : Blocks.blocksList) if (b != null && matches(id(b), name)) return b;
        throw new Failure("unknown_block", name + " is not registered. Use state registry block");
    }

    static Item itemType(String name) {
        for (var item : Item.itemsList) if (item != null && matches(item.namespaceID.toString(), name)) return item;
        throw new Failure("unknown_item", name + " is not registered. Use state registry item");
    }

    static void check(TilePosc p) {
        if (p.y() < 0 || p.y() >= mc.currentWorld.getHeightBlocks())
            throw Failure.badRequest("position outside this world's height");
    }

    static JsonObject block(TilePosc p) {
        check(p);
        var w = mc.currentWorld;
        var b = w.getBlockType(p);
        var tile = w.getTileEntity(p);
        var out = json(
                "pos",
                pos(p),
                "id",
                id(b),
                "numeric_id",
                b.id(),
                "metadata",
                w.getBlockData(p),
                "powered",
                w.hasNeighborSignal(p),
                "light",
                w.getBlockLightValue(p),
                "tick",
                tick);
        if (tile != null) out.addProperty("block_entity", tile.getClass().getName());
        return out;
    }

    static JsonObject item(ItemStack s) {
        if (s == null || s.stackSize <= 0) return new JsonObject();
        return json(
                "id",
                s.getItem().namespaceID.toString(),
                "numeric_id",
                s.itemID,
                "count",
                s.stackSize,
                "metadata",
                s.getMetadata());
    }

    static JsonElement nbt(Object value) {
        if (value instanceof com.mojang.nbt.tags.Tag<?> tag) return nbt(tag.getValue());
        if (value instanceof Map<?, ?> map) {
            var obj = new JsonObject();
            map.forEach((k, v) -> obj.add(k.toString(), nbt(v)));
            return obj;
        }
        if (value instanceof Iterable<?> list) {
            var arr = new JsonArray();
            list.forEach(v -> arr.add(nbt(v)));
            return arr;
        }
        return GSON.toJsonTree(value);
    }

    static JsonObject inventory(Container c) {
        var items = new JsonArray();
        for (int i = 0; i < c.getContainerSize(); i++) {
            var stack = c.getItem(i);
            if (stack != null) items.add(json("slot", i, "item", item(stack)));
        }
        var out = json("size", c.getContainerSize(), "items", items);
        if (c == mc.thePlayer.inventory) out.addProperty("selected_slot", mc.thePlayer.inventory.getCurrentSlot());
        return out;
    }

    static Entity find(String id) {
        for (Entity e : mc.currentWorld.entities) if (String.valueOf(e.id).equals(id)) return e;
        throw new Failure("entity_not_found", "no loaded entity with runtime ID " + id);
    }

    static JsonObject entity(Entity e) {
        return json(
                "uuid",
                Integer.toString(e.id),
                "type",
                type(e),
                "pos",
                new double[] {round(e.x), round(e.y - e.heightOffset), round(e.z)},
                "velocity",
                new double[] {round(e.xd), round(e.yd), round(e.zd)},
                "yaw",
                round(e.yRot),
                "pitch",
                round(e.xRot),
                "on_ground",
                e.onGround);
    }

    static JsonObject player() {
        var p = mc.thePlayer;
        var out = entity(p);
        out.addProperty("health", p.getHealth());
        out.addProperty("gamemode", p.getGamemode().getId());
        out.addProperty("dimension", mc.currentWorld.dimension.id);
        out.addProperty("selected_slot", p.inventory.getCurrentSlot());
        out.add("held", item(p.inventory.getCurrentItem()));
        return out;
    }

    static JsonObject target() {
        if (mc.objectMouseOver instanceof HitResult.Tile tile) {
            var out = block(tile.tilePos);
            out.addProperty("type", "block");
            out.addProperty("face", tile.side.name().toLowerCase(Locale.ROOT));
            return out;
        }
        if (mc.objectMouseOver instanceof HitResult.Entity hit)
            return json("type", "entity", "entity", entity(hit.entity));
        return json("type", "miss");
    }

    static JsonObject summary() {
        var mods = new TreeMap<String, String>();
        FabricLoader.getInstance()
                .getAllMods()
                .forEach(mod -> mods.put(
                        mod.getMetadata().getId(),
                        mod.getMetadata().getVersion().getFriendlyString()));
        // Preserve mcdev's server fields for scripts. BTA single-player uses the client thread for simulation.
        var status = json(
                "ready",
                loaded() && failed == null,
                "tick",
                tick,
                "frozen",
                frozen,
                "paused",
                mc.isGamePaused,
                "session",
                Bridge.EVENTS.session());
        if (loaded()) status.add("player", player());
        var client = status.deepCopy();
        client.addProperty("screen", Screens.name());
        client.addProperty("frames", frames);
        return json(
                "kind",
                "client",
                "minecraft",
                mods.get("minecraft"),
                "mods",
                mods,
                "run",
                Bridge.runDirectory().toString(),
                "world_loaded",
                loaded(),
                "terrain",
                terrain,
                "client",
                client,
                "server",
                status,
                "java_reload",
                JavaReload.flexibleHere() ? "any change" : "method bodies");
    }

    static JsonElement state(Args a) {
        var w = mc.currentWorld;
        var p = mc.thePlayer;
        int limit = a.integer("limit", 1, 1000, 100);
        return switch (a.string("target", "summary")) {
            case "summary" -> summary();
            case "player" -> player();
            case "block" -> block(a.pos("pos"));
            case "target" -> target();
            case "inventory" -> {
                if (!a.has("pos")) yield inventory(p.inventory);
                if (!(w.getTileEntity(a.pos("pos")) instanceof Container c))
                    throw new Failure("not_container", "no inventory at pos");
                yield inventory(c);
            }
            case "entity" -> entity(find(a.string("uuid")));
            case "nearby" -> {
                var center = a.has("pos") ? a.pos("pos") : new TilePos(p);
                double r = a.number("radius", 0, 256, 8);
                var entities = new JsonArray();
                for (Entity e : w.entities) {
                    if (e == p || e.distanceTo(center.x(), center.y(), center.z()) > r) continue;
                    if (a.has("type")
                            && !matches(type(e).replace(":entity/", ":"), a.string("type"))
                            && !matches(type(e), a.string("type"))) continue;
                    entities.add(entity(e));
                    if (entities.size() == limit) break;
                }
                yield json("entities", entities);
            }
            case "region" -> {
                var from = a.pos("pos");
                var to = a.pos("to");
                int dx = Math.abs(from.x() - to.x()) + 1,
                        dy = Math.abs(from.y() - to.y()) + 1,
                        dz = Math.abs(from.z() - to.z()) + 1;
                if (dx > 4096 || dy > 4096 || dz > 4096 || (long) dx * dy * dz > 4096)
                    throw Failure.badRequest("region exceeds 4096 blocks");
                var blocks = new JsonArray();
                for (int x = 0; x < dx; x++)
                    for (int y = 0; y < dy; y++)
                        for (int z = 0; z < dz; z++)
                            blocks.add(block(new TilePos(
                                    Math.min(from.x(), to.x()) + x,
                                    Math.min(from.y(), to.y()) + y,
                                    Math.min(from.z(), to.z()) + z)));
                yield json("blocks", blocks);
            }
            case "environment" -> {
                var at = a.has("pos") ? a.pos("pos") : new TilePos(p);
                yield json(
                        "pos",
                        pos(at),
                        "dimension",
                        w.dimension.id,
                        "time",
                        w.getWorldTime(),
                        "seed",
                        w.getRandomSeed(),
                        "light",
                        w.getBlockLightValue(at),
                        "biome",
                        w.getBlockBiome(at).getRegistryKey(),
                        "weather",
                        w.getCurrentWeather().getLanguageKey(),
                        "temperature",
                        w.getBlockTemperature(at),
                        "humidity",
                        w.getBlockHumidity(at));
            }
            case "components", "nbt" -> {
                var tag = new CompoundTag();
                if ("components".equals(a.string("target"))) {
                    var stack = a.has("slot") ? Screens.slot(a).getItemStack() : p.inventory.getCurrentItem();
                    if (stack != null) stack.writeToNBT(tag);
                } else if (a.has("uuid")) find(a.string("uuid")).saveWithoutId(tag);
                else {
                    var tile = w.getTileEntity(a.pos("pos"));
                    if (tile == null) throw new Failure("no_block_entity", "no block entity at pos");
                    tile.writeToNBT(tag);
                }
                yield json("nbt", nbt(tag));
            }
            case "performance" ->
                json("client", json("frame_ms", FRAMES.summary(600, 16, 33, 50), "tick_ms", TICKS.summary(600, 50)));
            case "events" -> Bridge.EVENTS.read(a.string("event", "any"), a.string("after", null), limit);
            case "sounds" -> Bridge.EVENTS.sounds(a.string("id", null), a.string("after", null), limit);
            case "registry", "tag" -> registry(a, limit);
            case "recipe" -> {
                var key = a.string("id");
                try {
                    var r = Registries.RECIPES.getRecipeFromKey(key).recipe;
                    yield json(
                            "id",
                            key,
                            "type",
                            r.getClass().getSimpleName(),
                            "input",
                            Objects.toString(r.getInput()),
                            "output",
                            r.getOutput() instanceof ItemStack s ? item(s) : Objects.toString(r.getOutput()));
                } catch (RuntimeException bad) {
                    throw new Failure("unknown_recipe", key);
                }
            }
            case "resource" -> Assets.resource(a.string("id"));
            default -> throw Failure.badRequest("unknown state target");
        };
    }

    private static JsonObject registry(Args a, int limit) {
        String registry = a.string("registry").replace("minecraft:", "");
        var entries = new JsonArray();
        boolean block = registry.equals("block");
        if (!block && !registry.equals("item")) throw Failure.badRequest("choose block or item");
        String name = a.string("id", null);
        Tag<?> filter = null;
        if (a.string("target").equals("tag")) {
            name = a.string("id");
            for (var field : (block ? BlockTags.class : ItemTags.class).getFields()) {
                try {
                    if (field.get(null) instanceof Tag<?> t
                            && (matches(t.getName(), name) || field.getName().equalsIgnoreCase(name))) filter = t;
                } catch (IllegalAccessException ignored) {
                }
            }
            if (filter == null) throw new Failure("unknown_tag", name);
        }
        int total = 0;
        for (Object value : block ? Blocks.blocksList : (Object[]) Item.itemsList) {
            if (value == null) continue;
            String key = value instanceof Block<?> b ? id(b) : ((Item) value).namespaceID.toString();
            if (filter != null && !hasTag(value, filter)) continue;
            if (filter == null && name != null && !matches(key, name)) continue;
            if (a.has("namespace") && !key.startsWith(a.string("namespace") + ":")) continue;
            if (++total <= limit) entries.add(key);
        }
        return json("registry", registry, "entries", entries, "total", total);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static boolean hasTag(Object value, Tag tag) {
        return value instanceof Block<?> b ? b.hasTag(tag) : ((Item) value).hasTag(tag);
    }
}
