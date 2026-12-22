package jockeyphilosopher.fast_chunks;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;

public final class FastChunksDebug {
    private FastChunksDebug() {
    }

    public static final int LEVEL_OFF = 0;
    public static final int LEVEL_BASIC = 1;
    public static final int LEVEL_VERIFY = 2;
    private static final String[] LEVEL_NAMES = {"OFF", "BASIC", "VERIFY"};
    private static final String DEBUG_FILE = "fast_chunks_debug.log";
    private static final SimpleDateFormat TIME_FORMAT = new SimpleDateFormat("HH:mm:ss.SSS");
    private static final long SUMMARY_INTERVAL_NANOS = 2000000000L;

    public static volatile int level = LEVEL_OFF;
    private static final FastChunksLog LOG = new FastChunksLog(DEBUG_FILE, "================ new debug session ================");

    private static long lastSummaryNanos = System.nanoTime();
    private static final AtomicInteger submitted = new AtomicInteger();
    private static final AtomicInteger submitBusy = new AtomicInteger();
    private static final AtomicInteger submitEmpty = new AtomicInteger();
    private static final AtomicInteger submitFailedSkip = new AtomicInteger();
    private static final AtomicInteger workerDone = new AtomicInteger();
    private static final AtomicInteger workerStale = new AtomicInteger();
    private static final AtomicInteger workerFail = new AtomicInteger();
    private static final AtomicInteger uploaded = new AtomicInteger();
    private static final AtomicInteger uploadSkipDirty = new AtomicInteger();
    private static final AtomicInteger uploadSkipStamp = new AtomicInteger();
    private static final AtomicInteger nearRebuilt = new AtomicInteger();
    private static final AtomicInteger farFallback = new AtomicInteger();
    private static final AtomicInteger verifyChecked = new AtomicInteger();
    private static final AtomicInteger verifyMismatches = new AtomicInteger();
    private static final AtomicInteger verifyTick = new AtomicInteger();
    private static final AtomicInteger staleLogCount = new AtomicInteger();

    public static boolean isEnabled() {
        return level != LEVEL_OFF;
    }

    public static boolean isVerify() {
        return level == LEVEL_VERIFY;
    }

    public static String levelName() {
        return LEVEL_NAMES[level];
    }

    public static int cycleLevel() {
        level = (level + 1) % LEVEL_NAMES.length;
        verifyMismatches.set(0);
        staleLogCount.set(0);
        lastSummaryNanos = System.nanoTime();
        log("DEBUG level -> " + LEVEL_NAMES[level]);
        return level;
    }

    public static boolean shouldVerifyChunk() {
        return level == LEVEL_VERIFY
                && verifyMismatches.get() < 10
                && (verifyTick.incrementAndGet() & 3) == 0;
    }

    public static void onSubmit() {
        if (level != LEVEL_OFF) submitted.incrementAndGet();
    }

    public static void onSubmitBusy() {
        if (level != LEVEL_OFF) submitBusy.incrementAndGet();
    }

    public static void onSubmitEmpty() {
        if (level != LEVEL_OFF) submitEmpty.incrementAndGet();
    }

    public static void onSubmitFailedSkip() {
        if (level != LEVEL_OFF) submitFailedSkip.incrementAndGet();
    }

    public static void onWorkerDone() {
        if (level != LEVEL_OFF) workerDone.incrementAndGet();
    }

    public static void onWorkerStale(int x, int y, int z, int myStamp, int curStamp, boolean dirty) {
        if (level == LEVEL_OFF) return;
        workerStale.incrementAndGet();
        if (staleLogCount.incrementAndGet() <= 15) {
            log("WORKER_STALE (" + x + "," + y + "," + z + ") myStamp=" + myStamp + " curStamp=" + curStamp + " dirty=" + dirty);
        }
    }

    public static void onWorkerFail(int x, int y, int z, Throwable t) {
        if (level == LEVEL_OFF) return;
        workerFail.incrementAndGet();
        log("WORKER_FAIL (" + x + "," + y + "," + z + "): " + t);
    }

    public static void onUpload() {
        if (level != LEVEL_OFF) uploaded.incrementAndGet();
    }

    public static void onUploadSkipDirty(int x, int y, int z, boolean dirty) {
        if (level == LEVEL_OFF) return;
        uploadSkipDirty.incrementAndGet();
        if (staleLogCount.incrementAndGet() <= 15) {
            log("UPLOAD_SKIP_DIRTY (" + x + "," + y + "," + z + ") dirty=" + dirty);
        }
    }

    public static void onUploadSkipStamp(int x, int y, int z, int myStamp, int curStamp) {
        if (level == LEVEL_OFF) return;
        uploadSkipStamp.incrementAndGet();
        if (staleLogCount.incrementAndGet() <= 15) {
            log("UPLOAD_SKIP_STAMP (" + x + "," + y + "," + z + ") myStamp=" + myStamp + " curStamp=" + curStamp);
        }
    }

    public static void onNearRebuild() {
        if (level != LEVEL_OFF) nearRebuilt.incrementAndGet();
    }

    public static void onFarFallback() {
        if (level != LEVEL_OFF) farFallback.incrementAndGet();
    }

    public static void onVerifyResult(boolean mismatch, String detail) {
        verifyChecked.incrementAndGet();
        if (mismatch) {
            int n = verifyMismatches.incrementAndGet();
            log("VERIFY_MISMATCH #" + n + " " + detail);
        }
    }

    public static void tickMainThread(int dirtySize) {
        if (level == LEVEL_OFF) {
            return;
        }
        long now = System.nanoTime();
        if (now - lastSummaryNanos >= SUMMARY_INTERVAL_NANOS) {
            lastSummaryNanos = now;
            flushSummary(dirtySize);
        }
    }

    private static void flushSummary(int dirtySize) {
        int sub = submitted.getAndSet(0);
        int busy = submitBusy.getAndSet(0);
        int emp = submitEmpty.getAndSet(0);
        int fskip = submitFailedSkip.getAndSet(0);
        int wd = workerDone.getAndSet(0);
        int ws = workerStale.getAndSet(0);
        int wf = workerFail.getAndSet(0);
        int up = uploaded.getAndSet(0);
        int usd = uploadSkipDirty.getAndSet(0);
        int uss = uploadSkipStamp.getAndSet(0);
        int nr = nearRebuilt.getAndSet(0);
        int ff = farFallback.getAndSet(0);

        StringBuilder sb = new StringBuilder();
        sb.append("SUMMARY(2s) [").append(LEVEL_NAMES[level]).append("]")
                .append(" mode=").append(FastChunksState.mode)
                .append(" qDirty=").append(dirtySize)
                .append(" inFlight=").append(FastChunkWorkers.inFlightCount())
                .append(" ready=").append(FastChunkWorkers.readyQueueCount())
                .append(" failCache=").append(FastChunkWorkers.failedStampsCount())
                .append(" | sub=").append(sub)
                .append(" busy=").append(busy)
                .append(" empty=").append(emp)
                .append(" failSkip=").append(fskip)
                .append(" | wDone=").append(wd)
                .append(" wStale=").append(ws)
                .append(" wFail=").append(wf)
                .append(" | up=").append(up)
                .append(" skipD=").append(usd)
                .append(" skipS=").append(uss)
                .append(" | near=").append(nr)
                .append(" farFb=").append(ff)
                .append(" catchup=").append(FastChunkWorkers.catchUpTotal());
        if (level == LEVEL_VERIFY) {
            sb.append(" | verify=").append(verifyChecked.getAndSet(0))
                    .append(" err=").append(verifyMismatches.get());
        }
        log(sb.toString());
    }

    public static void log(String message) {
        System.out.println("[FastChunks-DBG] " + message);
        synchronized (FastChunksDebug.class) {
            LOG.write(TIME_FORMAT.format(new Date()) + " | " + message);
        }
    }
}