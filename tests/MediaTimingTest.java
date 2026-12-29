package dev.btadev;

/**
 * No game or GL context required. With CP="$BTA_JAR:dist/btadev-bridge.jar:dist/runtime/*" run
 * javac -proc:none -d "$OUT" -cp "$CP" tests/MediaTimingTest.java
 * java -ea -cp "$OUT:$CP" dev.btadev.MediaTimingTest
 */
public final class MediaTimingTest {
    public static void main(String[] args) throws InterruptedException {
        assert Frames.videoFrames(0.2f, 20) == 4;
        assert Frames.videoFrames(0.05, 1) == 1;
        assert Frames.videoFrames(0.125, 20) == 3;

        Timings times = new Timings(1200);
        assert times.report(20, false, false).get("last_tick_ms_ago").getAsLong() == -1;
        for (int i = 0; i < 1207; i++) times.add(10_000_000);
        var report = times.report(20, true, false);
        assert report.get("window_ticks").getAsInt() == 99;
        assert report.get("average_tick_ms").getAsDouble() == 10;
        assert report.getAsJsonObject("tick_ms").get("count").getAsInt() == 1200;
        assert times.rate().count() == 100;
        assert times.rate().elapsed() == 1_000_000_000L;
        times.clear();
        assert times.summary(1200) == null;
        assert times.rate() == null;

        long start = CaptureClock.hold();
        Thread.sleep(20);
        assert CaptureClock.now() == start;
        for (int i = 0; i < 29; i++)
            CaptureClock.advance((i + 1) * 1_000_000_000L / 29 - i * 1_000_000_000L / 29);
        assert CaptureClock.now() - start == 1_000_000_000L;
        CaptureClock.release();
        assert CaptureClock.now() >= start + 1_000_000_000L;

        System.setProperty("btaopt.renderer", "vulkan");
        RenderTimes.begin();
        RenderTimes.end();
        assert RenderTimes.GPU.count() == 0;
    }
}
