package dev.btadev;

import static dev.btadev.World.*;

import java.io.IOException;
import java.nio.file.Files;
import net.minecraft.core.net.command.CommandSource;

/** Adapter for BTA's server thread. The client JAR used to build the bridge contains only common types. */
public final class Dedicated {
    static net.minecraft.core.world.World world;
    static CommandSource source;
    static float rate = 20;
    private static Runnable shutdown;
    private static long previous;
    private static double time;

    private Dedicated() {}

    public static void start(Object server, Runnable stop) {
        Bridge.init();
        try {
            terrain = Files.readString(Bridge.runDirectory().resolve("server/terrain")).trim();
            source = (CommandSource) Class.forName("net.minecraft.server.net.command.ConsoleCommandSource")
                    .getConstructor(server.getClass()).newInstance(server);
        } catch (ReflectiveOperationException | IOException e) {
            throw new IllegalStateException("could not initialize the BTA server bridge", e);
        }
        shutdown = stop;
        gameThread = Thread.currentThread();
        ModEvents.connect();
    }

    // Scale only the server's tick accumulator, leaving network timeouts and wall clocks alone.
    public static long now() {
        long nano = System.nanoTime();
        if (previous != 0) time += (nano - previous) * (double) rate / 20_000_000;
        previous = nano;
        return (long) time;
    }

    public static boolean before(net.minecraft.core.world.World level) {
        if (world == null) {
            world = level;
            Bridge.EVENTS.reset();
            Bridge.listen(Router::handle);
        }
        drain();
        if (frozen && steps == 0) return false;
        Trace.serverTick(true);
        started = System.nanoTime();
        return true;
    }

    public static void after() {
        if (started == 0) return;
        TICKS.add(System.nanoTime() - started);
        started = 0;
        tick++;
        if (steps > 0) steps--;
        Trace.serverTick(false);
        Router.afterTick();
        THREAD.boundary();
    }

    static void stop() {
        shutdown.run();
    }

    static void validate(Call call) {
        Args a = call.args;
        boolean client = switch (call.tool) {
            case "mc_world" -> switch (a.string("action")) {
                case "reset" -> throw new Failure("restart_required", "use start --server --fresh after stopping");
                case "teleport", "give" -> true;
                default -> false;
            };
            case "mc_act", "mc_tree", "mc_screenshot" -> true;
            case "mc_wait" -> switch (a.string("for")) {
                case "sound", "screen", "frames" -> true;
                default -> false;
            };
            case "mc_reload" -> a.string("action").equals("assets");
            case "mc_state" -> switch (a.string("target", "summary")) {
                case "player", "components", "menu", "mining", "target", "sounds", "options", "keys", "resource" -> true;
                case "inventory" -> !a.has("pos");
                default -> false;
            };
            default -> false;
        };
        if (client || a.string("side", "server").equals("client"))
            throw new Failure("no_client", "this operation needs a BTA client");
    }
}
