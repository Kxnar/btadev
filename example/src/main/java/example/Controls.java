package example;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.pos.TilePos;

/** An optional test fixture. The release build needs neither this file nor a bridge dependency. */
public final class Controls implements Supplier<List<Map<String, Object>>> {
    public List<Map<String, Object>> get() {
        var pos = new TilePos(0, 7, 2);
        return List.of(Map.of(
                "id", "lamp:lit",
                "thread", "client",
                "get", (Supplier<Boolean>) () -> Minecraft.getMinecraft().currentWorld.getBlockType(pos) == Lamp.light(),
                "set", (Consumer<Boolean>) on -> Minecraft.getMinecraft().currentWorld
                        .setBlockTypeNotify(pos, on ? Lamp.light() : Blocks.STONE)));
    }
}
