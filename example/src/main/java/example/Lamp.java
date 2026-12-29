package example;

import net.minecraft.client.Minecraft;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.pos.TilePosc;

/** The mod works on its own. The L key switches the block the player is pointing at. */
public final class Lamp {
    public static Block<?> light() {
        return Blocks.GLOWSTONE;
    }

    public static void toggle(Minecraft game, TilePosc pos) {
        var world = game.currentWorld;
        var block = world.getBlockType(pos);
        if (block == Blocks.STONE || block == light()) {
            world.setBlockTypeNotify(pos, block == Blocks.STONE ? light() : Blocks.STONE);
        }
    }
}
