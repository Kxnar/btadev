package dev.btadev;

import com.google.gson.JsonObject;
import java.util.function.IntPredicate;

/** A condition runs on the game thread, once initially and once per simulated tick.
 * This also covers several accelerated ticks inside a single rendered frame. */
abstract class Simulation {
    private final GameThread thread;
    private final GameThread probes = new GameThread("simulation", () -> null);

    Simulation(GameThread thread) {
        this.thread = thread;
    }

    abstract long tick();
    abstract boolean paused();
    abstract boolean frozen();
    abstract void freeze(boolean frozen);
    abstract void steps(int count);
    abstract float rate();
    abstract void rate(float rate);
    abstract JsonObject command(String text);

    void boundary() {
        probes.boundary();
    }

    JsonObject control(Call call) {
        Args args = call.args;
        String what = args.string("for");
        boolean until = what.equals("until");
        boolean step = what.equals("step");
        boolean speed = what.equals("tick_rate") || args.has("rate");
        boolean change = what.equals("pause") || what.equals("resume");
        int count = change ? 0 : until && !args.has("ticks") ? Integer.MAX_VALUE : args.integer("ticks", 1, 1_000_000);
        String query = until ? args.string("command") : null;
        IntPredicate matches = Validation.result(args);
        float requested = speed ? (float) args.number("rate", 1, 10000) : 0;
        var probe = new GameThread.Probe<JsonObject>() {
            long before = -1, last = -1, start;
            float original;
            boolean adjusted, stepping;

            public JsonObject call() {
                long now = tick();
                if (last == now) return null;
                last = now;
                if (before < 0) {
                    before = now;
                    start = System.nanoTime();
                    if (change || step) freeze(!what.equals("resume"));
                }
                long ran = now - before;
                JsonObject out = until ? command(query) : new JsonObject();
                if (until ? matches.test(out.get("result").getAsInt()) : ran >= count) {
                    restore();
                    out.addProperty("tick", now);
                    out.addProperty("before", before);
                    out.addProperty("ran", ran);
                    out.addProperty("frozen", frozen());
                    out.addProperty("paused", paused());
                    if (speed) {
                        double elapsed = (System.nanoTime() - start) / 1e6;
                        out.addProperty("elapsed_ms", elapsed);
                        out.addProperty("rate", requested);
                        if (elapsed > 0) out.addProperty("tps", ran * 1000 / elapsed);
                    }
                    return out;
                }
                if (ran >= count) throw new Failure("not_met", "condition did not match after " + ran + " ticks", out);
                if (paused() || (frozen() && (until || speed))) throw new Failure("paused", "resume the world first");
                if (ran == 0) {
                    if (frozen()) {
                        steps(count);
                        stepping = true;
                    }
                    if (speed) {
                        original = rate();
                        adjusted = true;
                        rate(requested);
                    }
                }
                return null;
            }

            void restore() {
                if (adjusted) rate(original);
                if (stepping) steps(0);
                adjusted = stepping = false;
            }
        };
        try {
            return probes.await(call, () -> "waiting for " + what, probe);
        } finally {
            if (speed || step || what.equals("ticks")) thread.cleanUp(probe::restore);
        }
    }
}
