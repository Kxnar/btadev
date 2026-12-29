package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import com.mojang.nbt.tags.CompoundTag;
import dev.btadev.mixin.MobPathAccess;
import java.util.Locale;
import net.minecraft.client.gui.container.ScreenContainerAbstract;
import net.minecraft.core.block.BlockLogicWireRedstone;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntityTrommel;
import net.minecraft.core.entity.MobPathfinder;
import net.minecraft.core.item.tag.ItemTags;
import net.minecraft.core.player.inventory.menu.*;
import net.minecraft.core.util.helper.Side;
import net.minecraft.core.util.phys.HitResult;
import net.minecraft.core.world.pathfinder.Node;
import net.minecraft.core.world.pathfinder.Path;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;

/** Read-only snapshots taken on the local simulation thread. */
final class Inspect {
    private Inspect() {}

    static JsonElement state(Args a) {
        return switch (a.string("target")) {
            case "menu" -> menu(a);
            case "navigation" -> navigation(a);
            case "mining" -> mining(a.pos("pos"));
            case "redstone" -> redstone(a.pos("pos"));
            default -> throw Failure.badRequest("unknown inspection target");
        };
    }

    private static JsonObject observed() {
        return json("side", "server", "tick", tick, "dimension", level().dimension.id);
    }

    private static JsonObject menu(Args a) {
        String side = a.string("side", "server");
        if (!side.equals("server") && !side.equals("client")) throw Failure.badRequest("invalid menu side");
        if (a.has("revision")) Screens.verify(a);
        if (!(mc.currentScreen instanceof ScreenContainerAbstract screen))
            throw new Failure("no_menu", "no container is open");
        var menu = screen.inventorySlots;
        int size = menu.slots.size();
        int only = a.integer("slot", 0, 10_000, -1);
        if (only >= size) throw new Failure("not_found", "this menu has no slot " + only + ", it has " + size);
        var out = observed();
        out.addProperty("side", side);
        out.addProperty("type", menu.getClass().getName());
        out.addProperty("class", menu.getClass().getName());
        out.addProperty("container_id", menu.containerId);
        out.addProperty("state_id", menu.getStateId());
        out.add("revision", Screens.tree().get("revision"));
        out.add("data", GSON.toJsonTree(data(menu)));
        out.add("carried", Reads.item(mc.thePlayer.inventory.getHeldItemStack()));
        out.addProperty("size", size);
        var slots = new JsonArray();
        for (int i = only < 0 ? 0 : only; i < (only < 0 ? size : only + 1); i++) {
            var stack = menu.slots.get(i).getItemStack();
            boolean empty = stack == null || stack.stackSize <= 0;
            if (empty && only < 0) continue;
            var entry = json("slot", i, "item", Reads.item(stack));
            if (!empty && only >= 0) {
                var tag = new CompoundTag();
                stack.writeToNBT(tag);
                entry.add("nbt", Reads.nbt(tag));
                entry.add("components", entry.get("item"));
            }
            slots.add(entry);
        }
        out.add("slots", slots);
        return out;
    }

    // BTA has no data-slot list. Read the backing values in each menu's setData order.
    private static int[] data(MenuAbstract menu) {
        if (menu instanceof MenuFurnace m) {
            var f = m.furnace;
            return new int[] {f.currentCookTime, f.currentBurnTime, f.maxCookTime, f.maxBurnTime};
        }
        if (menu instanceof MenuFurnaceBlast m) {
            var f = m.furnace;
            return new int[] {f.currentCookTime, f.currentBurnTime, f.maxCookTime, f.maxBurnTime};
        }
        if (menu instanceof MenuActivator m)
            return new int[] {m.activator.stackSelector, m.activator.lockedSlotBitSet};
        if (menu instanceof MenuTrommel && menu.getSlot(0).getContainer() instanceof TileEntityTrommel t)
            return new int[] {t.itemPopTime, t.burnTime, t.currentItemBurnTime};
        return new int[0];
    }

    private static JsonObject navigation(Args a) {
        int limit = a.integer("limit", 1, 1000, 100);
        var entity = Reads.find(a.string("uuid"));
        if (!(entity instanceof MobPathfinder mob))
            throw new Failure("unsupported", Reads.type(entity) + " has no pathfinder");
        var path = ((MobPathAccess) mob).btadev$pathToEntity();
        var out = observed();
        out.addProperty("uuid", Integer.toString(mob.id));
        out.addProperty("type", Reads.type(mob));
        out.add("pos", Reads.entity(mob).get("pos"));
        out.addProperty("navigating", path != null && !path.isDone());
        var target = mob.getTarget();
        if (target != null) out.addProperty("attack_target", Integer.toString(target.id));
        out.add("path", path == null ? JsonNull.INSTANCE : path(path, limit));
        return out;
    }

    private static JsonObject path(Path path, int limit) {
        var access = (PathDetails) path;
        var nodes = access.btadev$nodes();
        int next = access.btadev$index();
        var out = json("done", path.isDone(), "node_count", path.length, "next_index", next);
        if (path.length > 0) {
            Node end = path.last();
            out.add("end", node(end).get("pos"));
            var goal = access.btadev$goal();
            if (goal != null) {
                out.add("target", GSON.toJsonTree(Reads.pos(goal)));
                int distance = Math.abs(end.x - goal.x()) + Math.abs(end.y - goal.y()) + Math.abs(end.z - goal.z());
                out.addProperty("distance_to_target", distance);
                out.addProperty("reaches_target", distance == 0);
            }
        }
        if (!path.isDone()) out.add("next_node", node(nodes[next]));
        var list = new JsonArray();
        for (int i = 0; i < Math.min(limit, path.length); i++) list.add(node(nodes[i]));
        out.add("nodes", list);
        if (path.length > limit) out.addProperty("truncated", true);
        return out;
    }

    private static JsonObject node(Node n) {
        return json("pos", new int[] {n.x, n.y, n.z});
    }

    private static JsonObject at(TilePosc pos) {
        Reads.check(pos);
        var out = observed();
        out.add("pos", GSON.toJsonTree(Reads.pos(pos)));
        String id = Reads.id(level().getBlockType(pos));
        out.addProperty("id", id);
        out.addProperty("state", id + "[metadata=" + level().getBlockData(pos) + "]");
        out.addProperty("metadata", level().getBlockData(pos));
        return out;
    }

    private static double gap(double v, int start) {
        return Math.max(0, Math.max(start - v, v - start - 1));
    }

    private static JsonObject mining(TilePos pos) {
        var out = at(pos);
        var world = level();
        var player = localPlayer();
        var mode = player.getGamemode();
        var block = world.getBlockType(pos);
        var tool = player.getCurrentEquippedItem();
        var eye = player.getPosition(1, true);
        double distance = Math.hypot(Math.hypot(gap(eye.x(), pos.x()), gap(eye.z(), pos.z())), gap(eye.y(), pos.y()));
        double reach = mode.getBlockReachDistance();
        boolean air = world.isAirBlock(pos);
        boolean instant = !mode.hasBlockBreakingAnimation();
        boolean restricted = !mode.canInteract() || player.getHeldObject() != null;
        Side face = mc.objectMouseOver instanceof HitResult.Tile hit && pos.equals(hit.tilePos) ? hit.side : Side.TOP;
        float progress = air ? 0 : block.getStrength(world, pos, face, player);
        var reasons = new JsonArray();
        if (air) reason(reasons, "air", "there is no block here");
        else if (!block.canCollideCheck(world.getBlockData(pos), false))
            reason(reasons, "no_outline", "the crosshair goes through this block");
        if (distance > reach) reason(reasons, "out_of_reach", "the block is beyond the player's reach");
        if (!world.canMineBlock(player, pos)) reason(reasons, "protected", "the world protects this position");
        if (restricted) reason(reasons, "restricted", "the game mode or carried object prevents mining");
        if (!air && instant && tool != null && tool.getItem().hasTag(ItemTags.PREVENT_CREATIVE_MINING))
            reason(reasons, "tool_refuses", "the held item prevents creative mining");
        if (!air && !instant && !(progress > 0)) {
            if (block.getHardness() < 0) reason(reasons, "unbreakable", "the block has negative hardness");
            else reason(reasons, "no_progress", "the player makes no progress on this block");
        }
        out.addProperty("player", Integer.toString(player.id));
        out.addProperty("game_mode", mode.getId());
        out.addProperty("possible", reasons.isEmpty());
        out.add("reasons", reasons);
        out.addProperty("restricted", restricted);
        out.addProperty("distance", round(distance));
        out.addProperty("reach", reach);
        out.addProperty("hardness", block.getHardness());
        out.addProperty("needs_correct_tool", !block.getMaterial().isAlwaysDestroyable());
        out.addProperty("harvests", !air && mode.hasItemDrops() && player.canHarvestBlock(block));
        out.add("tool", json("item", tool == null ? "minecraft:air" : tool.getItem().namespaceID.toString(),
                "speed", tool == null ? 1 : tool.getStrVsBlock(block),
                "correct", tool != null && tool.canHarvestBlock(player, block)));
        out.addProperty("player_speed", player.getCurrentPlayerStrVsBlock(block));
        out.addProperty("progress_per_tick", progress > 0 ? Math.min(progress, 1) : 0);
        if (reasons.isEmpty())
            out.addProperty("ticks", instant || progress >= 1 ? 0 : breakTicks(progress));
        var controller = (MiningDetails) mc.playerController;
        if (controller.btadev$destroyProgress() > 0 && pos.equals(controller.btadev$mining()))
            out.add("mining", json("ticks", controller.btadev$miningTicks(), "progress", controller.btadev$destroyProgress()));
        return out;
    }

    // The controller adds floats and breaks strictly above 1. Limit work for extreme modded hardness.
    private static int breakTicks(float strength) {
        float progress = 0;
        for (int ticks = 1; ticks <= 100_000; ticks++) {
            progress += strength;
            if (progress > 1) return ticks;
        }
        return (int) (1.0 / strength + 1);
    }

    private static void reason(JsonArray reasons, String code, String message) {
        reasons.add(json("code", code, "message", message));
    }

    private static JsonObject redstone(TilePos pos) {
        var out = at(pos);
        var world = level();
        var block = world.getBlockType(pos);
        boolean known = settled(pos);
        out.addProperty("signal_source", block.isSignalSource());
        if (known) out.addProperty("conductor", world.isBlockNormalCube(pos) && block != Blocks.BLOCK_REDSTONE
                && block != Blocks.PUMPKIN_REDSTONE && block != Blocks.MATCHER && block != Blocks.MATCHER_ACTIVE);
        out.addProperty("directions", "received comes from the neighbour, given goes to it. BTA signals are binary except for wire power");
        out.addProperty("has_analog_output", false);
        var faces = new JsonObject();
        for (Side side : Side.sides) {
            var neighbour = pos.add(side, new TilePos());
            var face = json("neighbour", Reads.pos(neighbour));
            // World.hasNeighborSignal passes the direction from reader to source.
            if (settled(neighbour)) face.add("received", signal(neighbour, side));
            else face.addProperty("received_unavailable", "position is outside the world or a nearby chunk is not loaded");
            if (known) face.add("given", signal(pos, side.opposite()));
            else face.addProperty("given_unavailable", "a neighbouring chunk is not loaded");
            String name = switch (side) {
                case TOP -> "up";
                case BOTTOM -> "down";
                default -> side.name().toLowerCase(Locale.ROOT);
            };
            faces.add(name, face);
        }
        out.add("faces", faces);
        return out;
    }

    private static boolean settled(TilePos pos) {
        var world = level();
        if (pos.y() < 0 || pos.y() >= world.getHeightBlocks()) return false;
        // A conductor may check a neighbouring wire, which looks one block further.
        for (int x : new int[] {-2, 2})
            for (int z : new int[] {-2, 2})
                if (!Reads.resident(new TilePos(pos.x() + x, pos.y(), pos.z() + z))) return false;
        Reads.check(pos);
        return true;
    }

    private static JsonObject signal(TilePos pos, Side direction) {
        var world = level();
        int level = world.getBlockType(pos) == Blocks.WIRE_REDSTONE
                ? world.getBlockData(pos) & BlockLogicWireRedstone.MASK_POWER
                : BlockLogicWireRedstone.SIGNAL_MAX;
        return json("weak", world.hasSignal(pos, direction) ? level : 0,
                "strong", world.hasDirectSignal(pos, direction) ? level : 0);
    }
}
