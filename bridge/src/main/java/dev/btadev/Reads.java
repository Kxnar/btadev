package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import com.mojang.nbt.tags.CompoundTag;
import java.util.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.BlockLogicChest;
import net.minecraft.core.block.BlockLogicWireRedstone;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.entity.Mob;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.item.Item;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.player.inventory.container.Container;
import net.minecraft.core.util.helper.Side;
import net.minecraft.core.util.phys.HitResult;
import net.minecraft.core.world.chunk.EmptyChunk;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import net.minecraft.core.world.weather.IPrecipitation;
import net.minecraft.core.world.weather.Weathers;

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

    // The threaded provider returns a shared mutable placeholder for queued chunks.
    // Never request the chunk until it is resident, even for a read.
    static boolean resident(TilePosc p) {
        var world = level();
        if (!world.isBlockLoaded(p)) return false;
        var chunk = world.getChunk(p);
        return chunk != null && !(chunk instanceof EmptyChunk) && chunk.isLoaded
                && chunk.isAtLocation(p.x() >> 4, p.z() >> 4);
    }

    static void check(TilePosc p) {
        if (p.y() < 0 || p.y() >= level().getHeightBlocks())
            throw Failure.badRequest("position outside this world's height");
        if (!resident(p)) throw new Failure("not_loaded", "chunk is not loaded at " + Arrays.toString(pos(p)));
    }

    private static JsonObject observed(JsonObject out) {
        out.addProperty("side", side());
        out.addProperty("tick", tick);
        out.addProperty("dimension", level().dimension.id);
        return out;
    }

    private static String stateId(Block<?> block, int data) {
        return id(block) + "[metadata=" + data + "]";
    }

    static JsonObject block(TilePosc p) {
        check(p);
        var w = level();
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
                "state",
                stateId(b, w.getBlockData(p)));
        if (tile != null) out.addProperty("block_entity", tile.getClass().getName());
        return observed(out);
    }

    static JsonObject item(ItemStack s) {
        if (s == null || s.stackSize <= 0) return new JsonObject();
        var out = json(
                "id",
                s.getItem().namespaceID.toString(),
                "numeric_id",
                s.itemID,
                "count",
                s.stackSize,
                "metadata",
                s.getMetadata(),
                "max_stack_size", s.getMaxStackSize(),
                "max_damage", s.getMaxDamage());
        if (s.getData() != null) out.add("nbt", nbt(s.getData()));
        return out;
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
            if (stack != null && stack.stackSize > 0) items.add(json("slot", i, "item", item(stack)));
        }
        var out = json("size", c.getContainerSize(), "items", items,
                "name", c.getNameTranslationKey(), "max_stack_size", c.getMaxStackSize());
        if (!dedicated && c == localPlayer().inventory) out.addProperty("selected_slot", mc.thePlayer.inventory.getCurrentSlot());
        return observed(out);
    }

    static Entity find(String id) {
        for (Entity e : level().entities) if (!e.removed && String.valueOf(e.id).equals(id)) return e;
        throw new Failure("entity_not_found", "no loaded entity with runtime ID " + id);
    }

    static JsonObject entity(Entity e) {
        var out = json(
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
        if (e.vehicle instanceof Entity vehicle) out.addProperty("vehicle", Integer.toString(vehicle.id));
        out.addProperty("name", Entity.getNameFromEntity(e, true));
        if (e instanceof Mob mob) {
            out.addProperty("health", mob.getHealth());
            out.addProperty("max_health", mob.getMaxHealth());
        }
        if (e instanceof EntityItem drop) out.add("item", item(drop.item));
        return observed(out);
    }

    static JsonObject player() {
        var p = localPlayer();
        var out = entity(p);
        out.addProperty("name", p.username);
        var position = feet(p);
        out.add("block_pos", GSON.toJsonTree(pos(position)));
        out.addProperty("chunk_loaded", resident(position));
        out.addProperty("sneaking", p.isSneaking());
        out.addProperty("sprinting", p.isSprinting());
        out.addProperty("game_mode", p.getGamemode().getId().replaceFirst("^minecraft:gamemode/", ""));
        out.addProperty("gamemode", p.getGamemode().getId());
        out.addProperty("selected_slot", p.inventory.getCurrentSlot());
        out.add("held", item(p.inventory.getCurrentItem()));
        out.add("main_hand", p.inventory.getCurrentItem() == null ? JsonNull.INSTANCE : out.get("held"));
        return out;
    }

    private static TilePos feet(Entity e) {
        return new TilePos((int) Math.floor(e.x), (int) Math.floor(e.y - e.heightOffset), (int) Math.floor(e.z));
    }

    static JsonObject target() {
        if (mc.objectMouseOver instanceof HitResult.Tile tile) {
            var out = block(tile.tilePos);
            out.addProperty("type", "block");
            out.addProperty("face", Actions.face(tile.side));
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
        if (dedicated) {
            var spawn = level().getSpawnPoint();
            return json("kind", "server", "minecraft", mods.get("minecraft"), "mods", mods,
                    "run", Bridge.runDirectory().toString(), "world_loaded", loaded(), "terrain", terrain,
                    "server", json("ready", ready(), "tick", tick, "frozen", frozen, "paused", false,
                            "spawn", pos(spawn), "dimension", level().dimension.id, "session", Bridge.EVENTS.session()),
                    "java_reload", JavaReload.flexibleHere() ? "any change" : "method bodies");
        }
        // Preserve mcdev's server fields for scripts. BTA single-player uses the client thread for simulation.
        var status = json(
                "ready",
                World.ready(),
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
        client.add("screen", Screens.describe());
        client.addProperty("screen_name", Screens.name());
        client.add("revision", Screens.tree().get("revision"));
        client.addProperty("frame", frames);
        client.addProperty("framebuffer_width", mc.gameWindow.getWidthPixels());
        client.addProperty("framebuffer_height", mc.gameWindow.getHeightPixels());
        if ("demand".equals(System.getProperty("btadev.render")) && Boolean.getBoolean("btadev.hidden"))
            client.addProperty("rendering", "on_demand");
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
        var w = level();
        var p = localPlayer();
        String target = a.string("target", "summary");
        boolean registry = target.equals("registry") || target.equals("tag");
        int limit = registry ? a.integer("limit", 1, 100000, 1000) : a.integer("limit", 1, 1000, 100);
        return switch (target) {
            case "summary" -> summary();
            case "player" -> player();
            case "block" -> block(a.pos("pos"));
            case "target" -> target();
            case "inventory" -> {
                if (!a.has("pos")) yield inventory(p.inventory);
                var at = a.pos("pos");
                check(at);
                if (!(w.getTileEntity(at) instanceof Container c))
                    throw new Failure("not_container", "no inventory at pos");
                if (BlockLogicChest.isChest(w, at)) {
                    int data = w.getBlockData(at);
                    var half = BlockLogicChest.getTypeFromMeta(data);
                    if (half != BlockLogicChest.Type.SINGLE) {
                        var facing = BlockLogicChest.getDirectionFromMeta(data);
                        int sign = half == BlockLogicChest.Type.LEFT ? 1 : -1;
                        check(new TilePos(at.x() + sign * facing.offsetZ(), at.y(), at.z() - sign * facing.offsetX()));
                        c = BlockLogicChest.getInventory(w, at);
                    }
                }
                var out = inventory(c);
                out.add("pos", GSON.toJsonTree(pos(at)));
                yield out;
            }
            case "entity" -> entity(find(a.string("uuid")));
            case "nearby" -> nearby(a, limit);
            case "region" -> region(a.pos("pos"), a.pos("to"));
            case "environment" -> environment(a.has("pos") ? a.pos("pos") : dedicated ? w.getSpawnPoint() : feet(p));
            case "components", "nbt" -> {
                var tag = new CompoundTag();
                var out = observed(new JsonObject());
                if (target.equals("components")) {
                    var stack = a.has("slot") ? Screens.slot(a).getItemStack() : p.inventory.getCurrentItem();
                    var components = item(stack);
                    out.add("item", components.get("id"));
                    out.addProperty("count", stack == null ? 0 : stack.stackSize);
                    out.add("components", components);
                    if (stack != null) stack.writeToNBT(tag);
                } else if (a.has("uuid")) {
                    var e = find(a.string("uuid"));
                    out.addProperty("uuid", Integer.toString(e.id));
                    out.addProperty("type", type(e));
                    e.saveWithoutId(tag);
                } else {
                    var at = a.pos("pos");
                    check(at);
                    var tile = w.getTileEntity(at);
                    if (tile == null) throw new Failure("no_block_entity", "no block entity at pos");
                    out.add("pos", GSON.toJsonTree(pos(at)));
                    out.addProperty("type", tile.getClass().getName());
                    tile.writeToNBT(tag);
                }
                out.add("nbt", nbt(tag));
                yield out;
            }
            case "registry", "tag" -> RegistryReads.read(a, limit);
            case "resource" -> Assets.resource(a.string("id"));
            default -> throw Failure.badRequest("unknown state target");
        };
    }

    private static JsonObject nearby(Args a, int limit) {
        var p = localPlayer();
        double[] center;
        if (a.has("pos")) center = a.position("pos");
        else if (dedicated) {
            var spawn = level().getSpawnPoint();
            center = new double[] {spawn.x(), spawn.y(), spawn.z()};
        } else center = new double[] {p.x, p.y - p.heightOffset, p.z};
        double radius = a.number("radius", 0, 256, 8);
        String filter = a.string("type", null);
        record Found(Entity entity, double distance) {}
        var found = new ArrayList<Found>();
        for (Entity e : level().entities) {
            if (e == p || e.removed) continue;
            if (filter != null && !matches(type(e).replace(":entity/", ":"), filter) && !matches(type(e), filter))
                continue;
            double dx = e.x - center[0], dy = e.y - e.heightOffset - center[1], dz = e.z - center[2];
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (distance <= radius) found.add(new Found(e, distance));
        }
        found.sort(Comparator.comparingDouble(Found::distance).thenComparingInt(v -> v.entity().id));
        var entities = new JsonArray();
        for (var match : found.subList(0, Math.min(limit, found.size()))) {
            var out = entity(match.entity());
            out.addProperty("distance", round(match.distance()));
            entities.add(out);
        }
        return observed(json("count", found.size(), "entities", entities));
    }

    private static JsonObject region(TilePosc a, TilePosc b) {
        var from = new TilePos(Math.min(a.x(), b.x()), Math.min(a.y(), b.y()), Math.min(a.z(), b.z()));
        var to = new TilePos(Math.max(a.x(), b.x()), Math.max(a.y(), b.y()), Math.max(a.z(), b.z()));
        long volume = (1L + to.x() - from.x()) * (1L + to.y() - from.y()) * (1L + to.z() - from.z());
        if (volume > 4096) throw Failure.badRequest("region exceeds 4096 blocks");
        var w = level();
        var palette = new LinkedHashMap<String, Integer>();
        var blocks = new JsonArray();
        var tiles = new JsonArray();
        int unloaded = 0;
        for (int y = from.y(); y <= to.y(); y++) {
            for (int z = from.z(); z <= to.z(); z++) {
                for (int x = from.x(); x <= to.x(); x++) {
                    var at = new TilePos(x, y, z);
                    if (!resident(at)) {
                        blocks.add(-1);
                        unloaded++;
                        continue;
                    }
                    String state = stateId(w.getBlockType(at), w.getBlockData(at));
                    blocks.add(palette.computeIfAbsent(state, key -> palette.size()));
                    var tile = w.getTileEntity(at);
                    if (tile != null) tiles.add(json("pos", pos(at), "type", tile.getClass().getName()));
                }
            }
        }
        return observed(json("from", pos(from), "to", pos(to), "order", "x fastest, then z, then y",
                "palette", palette.keySet(), "blocks", blocks, "unloaded", unloaded, "block_entities", tiles));
    }

    private static int neighborPower(TilePosc at) {
        var w = level();
        int power = 0;
        for (Side side : Side.sides) {
            var neighbor = new TilePos(at).add(side);
            if (!resident(neighbor) || !w.hasSignal(neighbor, side)) continue;
            if (w.getBlockType(neighbor) != Blocks.WIRE_REDSTONE) return BlockLogicWireRedstone.SIGNAL_MAX;
            power = Math.max(power, w.getBlockData(neighbor) & BlockLogicWireRedstone.MASK_POWER);
        }
        return power;
    }

    private static JsonObject environment(TilePosc at) {
        check(at);
        var w = level();
        var weather = w.getCurrentWeather();
        var chunk = w.getChunk(at);
        boolean powered = w.hasNeighborSignal(at);
        String precipitation = weather instanceof IPrecipitation rain && w.isBlockBeingRainedOn(at)
                ? rain.getPrecipitationType().name().toLowerCase(Locale.ROOT) : "none";
        return observed(json("pos", pos(at), "time", w.getWorldTime(), "seed", w.getRandomSeed(),
                "light", w.getBlockLightValue(at), "block_light", w.getSavedLightValue(LightLayer.Block, at),
                "sky_light", w.getSavedLightValue(LightLayer.Sky, at), "sees_sky", w.canLoadedBlockSeeSky(at),
                "biome", w.getBlockBiome(at).getRegistryKey(), "weather", weather == null ? null : weather.getLanguageKey(),
                "raining", weather instanceof IPrecipitation, "thundering", weather == Weathers.OVERWORLD_STORM,
                "precipitation_here", precipitation, "redstone_power", neighborPower(at), "powered", powered,
                "direct_powered", w.hasDirectSignal(at), "chunk", "loaded", "chunk_pos", new int[] {chunk.pos.x, chunk.pos.z},
                "populated", chunk.isTerrainPopulated, "temperature", w.getBlockTemperature(at), "humidity", w.getBlockHumidity(at)));
    }
}
