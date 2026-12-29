package dev.btadev.mixin;

import dev.btadev.PathDetails;
import net.minecraft.core.world.pathfinder.Node;
import net.minecraft.core.world.pathfinder.Path;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.*;

@Mixin(value = Path.class, remap = false)
abstract class PathAccess implements PathDetails {
    @Shadow @Final private Node[] nodes;
    @Shadow private int index;
    @Unique private TilePosc btadev$goal;

    public Node[] btadev$nodes() {
        return nodes;
    }

    public int btadev$index() {
        return index;
    }

    public TilePosc btadev$goal() {
        return btadev$goal;
    }

    public void btadev$rememberGoal(Node goal) {
        // Keeping the search node itself would also retain its predecessor chain.
        btadev$goal = new TilePos(goal.x, goal.y, goal.z);
    }
}
