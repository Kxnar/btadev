package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.core.block.Block;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.net.command.CommandSource;
import net.minecraft.core.net.command.helpers.IntegerCoordinates;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;

final class Commands {
    private record BlockSpec(Block<?> block, Integer metadata) {
        static BlockSpec parse(String name) {
            int i = name.indexOf('[');
            if (i < 0) return new BlockSpec(Reads.blockType(name), null);
            if (!name.startsWith("[metadata=", i) || !name.endsWith("]"))
                throw Failure.badRequest("expected block[metadata=0..255]");
            int data;
            try {
                data = Integer.parseInt(name.substring(i + "[metadata=".length(), name.length() - 1));
            } catch (NumberFormatException bad) {
                throw Failure.badRequest("invalid metadata");
            }
            if (data < 0 || data > 255) throw Failure.badRequest("metadata must be 0..255");
            return new BlockSpec(Reads.blockType(name.substring(0, i)), data);
        }
    }

    static boolean matches(TilePosc pos, String block) {
        Reads.check(pos);
        var expected = BlockSpec.parse(block);
        return level().getBlockType(pos) == expected.block()
                && (expected.metadata() == null || level().getBlockData(pos) == expected.metadata());
    }

    private static TilePos coordinate(CommandContext<CommandSource> context, String key) throws CommandSyntaxException {
        var coordinate = context.getArgument(key, IntegerCoordinates.class);
        var source = context.getSource();
        return new TilePos(coordinate.getX(source), coordinate.getY(source, true), coordinate.getZ(source));
    }

    private static void checkBox(TilePosc a, TilePosc b) {
        Reads.check(a);
        Reads.check(b);
        for (int x = Math.min(a.x(), b.x()) >> 4; x <= Math.max(a.x(), b.x()) >> 4; x++)
            for (int z = Math.min(a.z(), b.z()) >> 4; z <= Math.max(a.z(), b.z()) >> 4; z++)
                Reads.check(new TilePos(x << 4, a.y(), z << 4));
    }

    // Preflight native edits too. BTA fill can otherwise touch placeholder chunks,
    // and clone can partially modify its destination before discovering a gap.
    private static void checkEdit(String command, String verb, CommandSource source) throws CommandSyntaxException {
        if (!verb.equals("setblock") && !verb.equals("fill") && !verb.equals("clone")) return;
        var parsed = level().getCommandManager().getDispatcher().parse(command, source);
        var context = parsed.getContext().build(command);
        if (parsed.getReader().canRead() || context.getCommand() == null) return;
        switch (verb) {
            case "setblock" -> Reads.check(coordinate(context, "position"));
            case "fill" -> checkBox(coordinate(context, "first"), coordinate(context, "second"));
            case "clone" -> {
                var begin = coordinate(context, "begin");
                var end = coordinate(context, "end");
                var dest = coordinate(context, "destination");
                checkBox(begin, end);
                checkBox(dest, new TilePos(dest.x() + Math.abs(end.x() - begin.x()),
                        dest.y() + Math.abs(end.y() - begin.y()), dest.z() + Math.abs(end.z() - begin.z())));
            }
        }
    }

    static JsonObject run(String command) {
        command = command.strip();
        if (command.startsWith("/")) command = command.substring(1);
        String[] words = command.split("\\s+");
        if (words.length == 6 && (words[0].equals("if") || words[0].equals("unless")) && words[1].equals("block")) {
            try {
                var at =
                        new TilePos(Integer.parseInt(words[2]), Integer.parseInt(words[3]), Integer.parseInt(words[4]));
                boolean same = matches(at, words[5]);
                return json("result", same == words[0].equals("if") ? 1 : 0);
            } catch (NumberFormatException bad) {
                throw Failure.badRequest("use integer block coordinates");
            }
        }
        try {
            var source = dedicated ? Dedicated.source : ClientWorld.commandSource();
            checkEdit(command, words[0], source);
            int result = level().getCommandManager().execute(command, source);
            return json("result", result, "changed", result != 0);
        } catch (Failure failure) {
            throw failure;
        } catch (Exception error) {
            throw new Failure("command_failed", error.getMessage());
        }
    }

    static JsonObject execute(Call call) {
        var a = call.args;
        var w = level();
        var p = localPlayer();
        return switch (a.string("action")) {
            case "command" -> run(a.string("command"));
            case "teleport" -> {
                var at = a.position("to");
                p.moveTo(at[0], at[1], at[2], (float) a.number("yaw", -36000, 36000, p.yRot), (float)
                        a.number("pitch", -90, 90, p.xRot));
                p.xd = p.yd = p.zd = 0;
                p.yRotO = p.yRot;
                p.xRotO = p.xRot;
                p.fallDistance = 0;
                p.onGround = false;
                mc.objectMouseOver = null;
                yield Reads.player();
            }
            case "setblock" -> {
                var pos = a.pos("pos");
                Reads.check(pos);
                var spec = BlockSpec.parse(a.string("block"));
                int data = spec.metadata() == null ? 0 : spec.metadata();
                var before = w.getBlockType(pos);
                int oldData = w.getBlockData(pos);
                if (before != spec.block() || oldData != data) w.setBlockTypeDataNotify(pos, spec.block(), data);
                var out = Reads.block(pos);
                if (w.getBlockType(pos) != spec.block() || (spec.metadata() != null && w.getBlockData(pos) != data))
                    throw new Failure("setblock_failed", "block did not retain the requested state", out);
                out.addProperty("changed", before != spec.block() || oldData != w.getBlockData(pos));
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
                ClientWorld.open(true);
                if (failed != null) throw failed;
                yield Reads.summary();
            }
            case "stop" -> {
                Shutdown.expectReply(call);
                boolean saved = loaded();
                if (saved) w.saveWorld(true, null, true);
                if (dedicated) Dedicated.stop();
                else mc.shutdown();
                yield json("saved", saved);
            }
            default -> throw Failure.badRequest("unknown world action");
        };
    }
}
