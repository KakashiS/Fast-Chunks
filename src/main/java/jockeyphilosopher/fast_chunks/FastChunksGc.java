package jockeyphilosopher.fast_chunks;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;

public final class FastChunksGc {
    private FastChunksGc() {
    }

    private static final long CHECK_INTERVAL_NANOS = 100000000L;
    private static final long MIN_PAUSE_MS = 10L;
    private static final List<GarbageCollectorMXBean> BEANS = ManagementFactory.getGarbageCollectorMXBeans();

    private static long lastCheckNanos;
    private static long lastCount = -1L;
    private static long lastTimeMs;

    public static void tick() {
        if (!FastChunksConfig.debug) {
            return;
        }
        long now = System.nanoTime();
        if (now - lastCheckNanos < CHECK_INTERVAL_NANOS) {
            return;
        }
        lastCheckNanos = now;

        long count = 0L;
        long time = 0L;
        for (GarbageCollectorMXBean bean : BEANS) {
            long c = bean.getCollectionCount();
            long t = bean.getCollectionTime();
            if (c > 0L) {
                count += c;
            }
            if (t > 0L) {
                time += t;
            }
        }
        if (lastCount < 0L) {
            lastCount = count;
            lastTimeMs = time;
            return;
        }
        long deltaCount = count - lastCount;
        long deltaTime = time - lastTimeMs;
        lastCount = count;
        lastTimeMs = time;

        if (deltaTime >= MIN_PAUSE_MS) {
            Runtime rt = Runtime.getRuntime();
            long usedMb = (rt.totalMemory() - rt.freeMemory()) >> 20;
            long maxMb = rt.maxMemory() >> 20;
            FastChunksDebug.log("GC collections=" + deltaCount + " pause=" + deltaTime + "ms heap=" + usedMb + "/" + maxMb + "MB");
        }
    }
}