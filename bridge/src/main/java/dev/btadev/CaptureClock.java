package dev.btadev;

/** Shared media timeline. Resume from the last fixed frame without a jump in either direction. */
final class CaptureClock {
    private static long offset, held;
    private static boolean fixed;

    private CaptureClock() {}

    static synchronized long now() {
        return fixed ? held : System.nanoTime() + offset;
    }

    static synchronized long hold() {
        held = now();
        fixed = true;
        return held;
    }

    static synchronized void advance(long nanos) {
        held += nanos;
    }

    static synchronized void release() {
        if (fixed) offset = held - System.nanoTime();
        fixed = false;
    }
}
