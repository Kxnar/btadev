package dev.btadev;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Locale;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.entity.projectile.Projectile;
import net.minecraft.core.item.Item;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.player.inventory.menu.MenuCrafting;
import net.minecraft.core.util.phys.HitResult;
import net.minecraft.core.world.pos.TilePosc;

/** Gameplay callbacks from the local simulation. Entity IDs and dimensions follow Reads. */
public final class Gameplay {
    private Gameplay() {}

    static JsonElement record(Args a) {
        a.only("events");
        JsonElement list = a.element("events");
        if (!list.isJsonArray() || list.getAsJsonArray().size() > 16)
            throw Failure.badRequest("events must be a list of at most 16 event types");
        var kinds = new ArrayList<String>();
        for (JsonElement kind : list.getAsJsonArray()) {
            if (!kind.isJsonPrimitive() || !kind.getAsJsonPrimitive().isString())
                throw Failure.badRequest("event types must be text");
            kinds.add(kind.getAsString());
        }
        return Bridge.EVENTS.record(kinds);
    }

    private static boolean active(net.minecraft.core.world.World level) {
        return Bridge.ACTIVE && World.onGameThread() && World.loaded() && level == World.level();
    }

    private static void describe(JsonObject out, String key, Entity entity) {
        if (entity == null) return;
        out.addProperty(key, Integer.toString(entity.id));
        out.addProperty(key + "_type", Reads.type(entity));
    }

    private static void add(String kind, JsonObject out) {
        out.addProperty("dimension", World.level().dimension.id);
        Bridge.EVENTS.add(kind, World.side(), World.tick, out);
    }

    // BTA invokes these callbacks after removing the block. Direct setblock edits are not breaks.
    public static void broken(
            net.minecraft.core.world.World level, TilePosc pos, Block<?> block, String cause, Player by, Item tool) {
        if (!active(level) || block == Blocks.AIR || block.getMaterial().isLiquid()) return;
        Block<?> now = level.getBlockType(pos);
        if (now == block) return;
        var out = World.json("pos", Reads.pos(pos), "block", Reads.id(block), "to", Reads.id(now), "cause", cause);
        describe(out, "by", by);
        if (tool != null) out.addProperty("tool", tool.namespaceID.toString());
        add("block_break", out);
    }

    public static void crafted(Player by, ItemStack stack) {
        if (!active(by.world) || stack == null || stack.stackSize <= 0) return;
        var menu = by.containerMenu;
        String name = menu == null || menu == by.inventoryMenu
                ? "inventory"
                : menu instanceof MenuCrafting
                        ? "minecraft:crafting"
                        : menu.getClass().getName();
        var out = World.json("item", stack.getItem().namespaceID.toString(), "count", stack.stackSize, "menu", name);
        describe(out, "by", by);
        add("crafted", out);
    }

    public static void impact(Projectile projectile, HitResult hit) {
        boolean hits = Bridge.EVENTS.records("projectile_hit");
        boolean game = Bridge.EVENTS.records("game_event");
        if ((!hits && !game) || !active(projectile.world)) return;
        if (!(hit instanceof HitResult.Tile || hit instanceof HitResult.Entity)) return;
        var location = hit.location;
        double[] pos = {location.x(), location.y(), location.z()};
        if (hits) {
            var out = World.json("pos", pos);
            describe(out, "projectile", projectile);
            describe(out, "owner", projectile.owner);
            if (hit instanceof HitResult.Tile tile) {
                out.addProperty("hit", "block");
                out.add("block_pos", World.GSON.toJsonTree(Reads.pos(tile.tilePos)));
                out.addProperty("block", Reads.id(projectile.world.getBlockType(tile.tilePos)));
                out.addProperty(
                        "face",
                        switch (tile.side) {
                            case TOP -> "up";
                            case BOTTOM -> "down";
                            default -> tile.side.name().toLowerCase(Locale.ROOT);
                        });
            } else if (hit instanceof HitResult.Entity entity) {
                out.addProperty("hit", "entity");
                describe(out, "entity", entity.entity);
            }
            add("projectile_hit", out);
        }
        if (game) {
            var out = World.json("event", "minecraft:projectile_land", "pos", pos);
            describe(out, "source", projectile);
            add("game_event", out);
        }
    }

    /**
     * BTA 8.0.1 dispatches numeric level effects and block-specific triggers, without a vibration
     * registry. Code 2001 is the block destruction effect (which can precede actual removal).
     * Preserve both raw integers even when the effect has a familiar namespaced equivalent.
     */
    public static void levelEvent(
            net.minecraft.core.world.World level, Player source, TilePosc pos, int code, int data, boolean trigger) {
        if (!Bridge.EVENTS.records("game_event") || !active(level)) return;
        String id = trigger
                ? "bta:block_event/" + code
                : code == 2001 ? "minecraft:block_destroy" : "bta:level_event/" + code;
        var out = World.json(
                "event",
                id,
                "pos",
                Reads.pos(pos),
                "code",
                code,
                "data",
                data,
                "block",
                Reads.id(level.getBlockType(pos)));
        describe(out, "source", source);
        add("game_event", out);
    }
}
