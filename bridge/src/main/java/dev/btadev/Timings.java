package dev.btadev;

import com.google.gson.JsonObject;
import java.util.Arrays;

/** The most recent durations of something that repeats. Written by one thread, read by any. */
public final class Timings {
    private final long[] ring;
    private long count;
    private final long[] completed = new long[100];

    public Timings(int size) {
        this.ring = new long[size];
    }

    public synchronized void add(long nanos) {
        completed[(int) (count % completed.length)] = System.nanoTime();
        this.ring[(int) (this.count++ % this.ring.length)] = nanos;
    }

    public synchronized void clear() {
        this.count = 0;
    }

    public synchronized long count() {
        return this.count;
    }

    /** The newest ones, at most this many, sorted. */
    private synchronized long[] newest(long limit) {
        int have = (int) Math.min(limit, Math.min(this.count, this.ring.length));
        long[] out = new long[have];
        for (int i = 0; i < have; i++) out[i] = this.ring[(int) ((this.count - 1 - i) % this.ring.length)];
        Arrays.sort(out);
        return out;
    }

    record Window(int count, long elapsed) {}

    /** Newest complete intervals spanning a second, or all we have on a fast renderer. */
    synchronized Window rate() {
        long elapsed = 0;
        int n = 0;
        while (n < Math.min(count, ring.length) && elapsed < 1_000_000_000L)
            elapsed += ring[(int) ((count - 1 - n++) % ring.length)];
        return elapsed > 0 && (elapsed >= 1_000_000_000L || n == ring.length) ? new Window(n, elapsed) : null;
    }

    // Also used in a dedicated server process, where the client World class cannot load.
    private static double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }

    public synchronized JsonObject report(float targetRate, boolean frozen, boolean paused) {
        JsonObject out = new JsonObject();
        int size = (int) Math.min(count, completed.length);
        long end = size == 0 ? 0 : completed[(int) ((count - 1) % completed.length)];
        long start = completed[(int) ((count - size) % completed.length)];
        long elapsed = size < 2 ? 0 : end - start;
        out.addProperty("window_ticks", Math.max(0, size - 1));
        out.addProperty("window_ms", Math.round(elapsed / 1e6));
        if (elapsed > 0) out.addProperty("ticks_per_second", round((size - 1) * 1e9 / elapsed));
        out.addProperty("last_tick_ms_ago", size == 0 ? -1 : (System.nanoTime() - end) / 1_000_000);
        out.addProperty("target_ticks_per_second", targetRate);
        JsonObject times = summary(1200, 50);
        if (times != null) {
            out.add("average_tick_ms", times.get("mean"));
            out.add("tick_ms", times);
        }
        out.addProperty("frozen", frozen);
        out.addProperty("paused", paused);
        return out;
    }

    private static double at(long[] sorted, double share) {
        return round(sorted[(int) Math.min(sorted.length - 1, Math.ceil(share * sorted.length) - 1)] / 1e6);
    }

    /** Null when there is nothing to report. The limits, in milliseconds, count how many took longer. */
    public JsonObject summary(long newest, int... limits) {
        long[] sorted = this.newest(newest);
        if (sorted.length == 0) return null;
        JsonObject out = new JsonObject();
        out.addProperty("count", sorted.length);
        out.addProperty("min", round(sorted[0] / 1e6));
        out.addProperty("mean", round(Arrays.stream(sorted).average().orElse(0) / 1e6));
        out.addProperty("p50", at(sorted, 0.5));
        out.addProperty("p95", at(sorted, 0.95));
        out.addProperty("p99", at(sorted, 0.99));
        out.addProperty("max", round(sorted[sorted.length - 1] / 1e6));
        for (int limit : limits)
            out.addProperty(
                    "over_" + limit,
                    Arrays.stream(sorted)
                            .filter(nanos -> nanos > limit * 1_000_000L)
                            .count());
        return out;
    }
}
