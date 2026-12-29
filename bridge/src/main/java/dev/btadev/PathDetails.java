package dev.btadev;

import net.minecraft.core.world.pathfinder.Node;
import net.minecraft.core.world.pos.TilePosc;

/** The route BTA chose, plus the search goal that a partial route may not reach. */
public interface PathDetails {
    Node[] btadev$nodes();
    int btadev$index();
    TilePosc btadev$goal();
    void btadev$rememberGoal(Node goal);
}
