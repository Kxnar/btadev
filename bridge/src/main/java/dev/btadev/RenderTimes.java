package dev.btadev;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33;

/** Render thread CPU time and asynchronous OpenGL timestamps around the same draw. */
final class RenderTimes {
    static final Timings CPU = new Timings(1200), GPU = new Timings(1200);
    private static final ThreadMXBean THREAD = ManagementFactory.getThreadMXBean();
    private static final int[] queries = new int[16];
    private static int read, pending;
    private static long start;
    private static boolean measuring;
    private static final boolean NATIVE_VULKAN = "vulkan".equalsIgnoreCase(System.getProperty("btaopt.renderer"))
            || "vulkan".equalsIgnoreCase(System.getProperty("btadev.renderer"));
    private static boolean enabled = !NATIVE_VULKAN;

    private RenderTimes() {}

    // Results already submitted belong to earlier frames, even if they arrive during a new sample.
    static long submitted() {
        return GPU.count() + pending;
    }

    static void begin() {
        start = THREAD.isCurrentThreadCpuTimeSupported() ? THREAD.getCurrentThreadCpuTime() : -1;
        if (!enabled) return;
        if (queries[0] == 0) {
            if (!GL.getCapabilities().OpenGL33) {
                enabled = false;
                return;
            }
            GL33.glGenQueries(queries);
        }
        // Never stall the game for results. Leave a gap if all query pairs are in flight.
        while (pending > 0 && GL33.glGetQueryObjecti(queries[read + 1], GL33.GL_QUERY_RESULT_AVAILABLE) != 0) {
            long from = GL33.glGetQueryObjectui64(queries[read], GL33.GL_QUERY_RESULT);
            long to = GL33.glGetQueryObjectui64(queries[read + 1], GL33.GL_QUERY_RESULT);
            if (to > from) GPU.add(to - from);
            read = (read + 2) % queries.length;
            pending--;
        }
        measuring = pending < queries.length / 2;
        if (measuring) GL33.glQueryCounter(queries[(read + pending * 2) % queries.length], GL33.GL_TIMESTAMP);
    }

    static void end() {
        if (measuring) {
            GL33.glQueryCounter(queries[(read + pending * 2) % queries.length + 1], GL33.GL_TIMESTAMP);
            pending++;
            measuring = false;
        }
        if (start >= 0) {
            long end = THREAD.getCurrentThreadCpuTime();
            if (end >= start) CPU.add(end - start);
        }
    }

    static void reset() {
        CPU.clear();
        GPU.clear();
        pending = 0;
        measuring = false;
    }
}
