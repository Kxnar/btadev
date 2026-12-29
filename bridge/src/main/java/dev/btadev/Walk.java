package dev.btadev;

import static dev.btadev.World.*;

import java.util.*;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;

/** Search loaded cells only. The controller still walks and collides normally. */
final class Walk {
    private record Cell(int x, int y, int z) {
        double distance(Cell b) {
            return Math.abs(x - b.x) + Math.abs(y - b.y) + Math.abs(z - b.z);
        }

        boolean clear() {
            var w = mc.currentWorld;
            return y > 0 && y + 1 < w.getHeightBlocks() && Reads.resident(new TilePos(x, y, z))
                    && w.isAirBlock(x, y, z) && w.isAirBlock(x, y + 1, z);
        }

        boolean ground() {
            return mc.currentWorld.isBlockNormalCube(new TilePos(x, y - 1, z));
        }
    }

    private record Path(Cell cell, Path parent, int cost, double estimate) {}

    private static List<Cell> route(TilePosc to) {
        Reads.check(to);
        var p = mc.thePlayer;
        Cell start = new Cell((int) Math.floor(p.x), (int) Math.round(p.y - p.heightOffset), (int) Math.floor(p.z));
        Cell end = new Cell(to.x(), to.y(), to.z());
        var open = new PriorityQueue<Path>(Comparator.comparingDouble(Path::estimate));
        var seen = new HashSet<Cell>();
        open.add(new Path(start, null, 0, 0));
        while (!open.isEmpty() && seen.size() < 12000) {
            Path node = open.remove();
            Cell c = node.cell;
            if (!seen.add(c)) continue;
            if (c.equals(end)) {
                var path = new LinkedList<Cell>();
                for (; node.parent != null; node = node.parent) path.addFirst(node.cell);
                return path;
            }
            for (int i = 0; i < 4; i++) {
                int x = c.x + (i == 0 ? 1 : i == 1 ? -1 : 0), z = c.z + (i == 2 ? 1 : i == 3 ? -1 : 0);
                for (int dy = 1; dy >= -3; dy--) {
                    var next = new Cell(x, c.y + dy, z);
                    if (!next.clear()) {
                        if (dy == 1) continue;
                        break;
                    }
                    if (!next.ground()) continue;
                    if (!seen.contains(next))
                        open.add(new Path(next, node, node.cost + 1, node.cost + 1 + next.distance(end)));
                    break;
                }
            }
        }
        throw new Failure("no_path", "no walkable path through loaded blocks");
    }

    static void run(Call call, boolean follow) {
        Args args = call.args;
        var path = new LinkedList<Cell>();
        if (!follow) {
            var via = args.has("via") ? new ArrayList<>(args.positions("via", 32)) : new ArrayList<TilePos>();
            via.add(args.pos("pos"));
            for (var waypoint : via) {
                path.addAll(THREAD.run(call, () -> route(waypoint)));
                walk(call, path, Math.max(60, path.size() * 35), false);
            }
        } else walk(call, path, args.integer("ticks", 1, 1200, 200), true);
    }

    private static void walk(Call call, Queue<Cell> path, int ticks, boolean follow) {
        var held = new ArrayList<Actions.Key>();
        try {
            for (int i = 0; i < ticks; i++) {
                int move = THREAD.run(call, () -> {
                    var p = mc.thePlayer;
                    if (mc.currentScreen != null) throw new Failure("screen_open", "close the current screen first");
                    double x, y, z;
                    if (follow) {
                        var e = Reads.find(call.args.string("uuid"));
                        x = e.x;
                        y = e.y - e.heightOffset;
                        z = e.z;
                    } else {
                        while (!path.isEmpty() && Math.hypot(path.peek().x + .5 - p.x, path.peek().z + .5 - p.z) < .36)
                            path.remove();
                        if (path.isEmpty()) return -1;
                        x = path.peek().x + .5;
                        y = path.peek().y;
                        z = path.peek().z + .5;
                    }
                    Actions.turn(Math.toDegrees(Math.atan2(p.x - x, z - p.z)), 0);
                    if (follow && Math.hypot(x - p.x, z - p.z) < 2) return 0;
                    return y > p.y - p.heightOffset + .5 ? 2 : 1;
                });
                if (move < 0) return;
                if (held.size() != move) {
                    Actions.release(held);
                    if (move > 0) Actions.hold(call, held, "forward");
                    if (move == 2) Actions.hold(call, held, "jump");
                }
                Router.advance(call, 1);
            }
            if (!follow) throw new Failure("stuck", "did not reach the waypoint");
        } finally {
            Actions.release(held);
        }
    }
}
