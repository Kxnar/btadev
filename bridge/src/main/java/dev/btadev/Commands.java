package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import net.minecraft.client.net.command.ClientCommandSource;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.world.pos.TilePos;

final class Commands {
    static JsonObject run(String command) {
        if (command.startsWith("/")) command = command.substring(1);
        String[] words = command.split("\\s+");
        if (words.length == 6 && (words[0].equals("if") || words[0].equals("unless")) && words[1].equals("block")) {
            try {
                var at =
                        new TilePos(Integer.parseInt(words[2]), Integer.parseInt(words[3]), Integer.parseInt(words[4]));
                boolean same = mc.currentWorld.getBlockType(at) == Reads.blockType(words[5]);
                return json("result", same == words[0].equals("if") ? 1 : 0);
            } catch (NumberFormatException bad) {
                throw Failure.badRequest("use integer block coordinates");
            }
        }
        try {
            int result = mc.currentWorld.getCommandManager().execute(command, new ClientCommandSource(mc));
            return json("result", result, "changed", result != 0);
        } catch (Exception error) {
            throw new Failure("command_failed", error.getMessage());
        }
    }

    static JsonObject execute(Call call) {
        var a = call.args;
        var w = mc.currentWorld;
        var p = mc.thePlayer;
        return switch (a.string("action")) {
            case "command" -> run(a.string("command"));
            case "teleport" -> {
                var at = a.position("to");
                p.moveTo(at[0], at[1], at[2], (float) a.number("yaw", -36000, 36000, p.yRot), (float)
                        a.number("pitch", -90, 90, p.xRot));
                p.xd = p.yd = p.zd = 0;
                p.yRotO = p.yRot;
                p.xRotO = p.xRot;
                yield Reads.player();
            }
            case "setblock" -> {
                var pos = a.pos("pos");
                Reads.check(pos);
                String name = a.string("block");
                int data = 0;
                if (name.endsWith("]") && name.contains("[metadata=")) {
                    int i = name.indexOf("[metadata=");
                    try {
                        data = Integer.parseInt(name.substring(i + 10, name.length() - 1));
                    } catch (NumberFormatException bad) {
                        throw Failure.badRequest("invalid metadata");
                    }
                    if (data < 0 || data > 255) throw Failure.badRequest("metadata must be 0..255");
                    name = name.substring(0, i);
                }
                var b = Reads.blockType(name);
                boolean changed = w.setBlockTypeDataNotify(pos, b, data);
                var out = Reads.block(pos);
                out.addProperty("changed", changed);
                yield out;
            }
            case "give" -> {
                var item = Reads.itemType(a.string("item"));
                int n = a.integer("count", 1, 4096, 1);
                var stack = new ItemStack(item, n);
                p.inventory.insertItem(stack, true);
                yield json(
                        "id", item.namespaceID.toString(), "count", n - stack.stackSize, "remaining", stack.stackSize);
            }
            case "seed" -> {
                int seed = a.integer("seed", 0, Integer.MAX_VALUE);
                w.rand.setSeed(seed);
                yield json("seed", seed, "scope", "world random");
            }
            case "save" -> {
                w.saveWorld(true, null, true);
                yield json("saved", true, "tick", tick);
            }
            case "reset" -> {
                World.open(true);
                if (failed != null) throw failed;
                yield Reads.summary();
            }
            case "stop" -> {
                Shutdown.expectReply(call);
                boolean saved = loaded();
                if (saved) w.saveWorld(true, null, true);
                mc.shutdown();
                yield json("saved", saved);
            }
            default -> throw Failure.badRequest("unknown world action");
        };
    }
}
