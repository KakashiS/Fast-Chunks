package jockeyphilosopher.fast_chunks;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import net.minecraft.client.render.chunk.ChunkBuilder;
import net.minecraft.entity.LivingEntity;
import net.minecraft.world.World;
import net.minecraft.world.WorldRegion;
import net.minecraft.world.chunk.Chunk;

public final class FastChunksDebug {
    private FastChunksDebug() {
    }

    public static final int LEVEL_OFF = 0;
    public static final int LEVEL_LIGHT = 1;
    public static final int LEVEL_VERIFY = 2;
    private static final String[] LEVEL_NAMES = {"OFF", "LIGHT", "VERIFY"};
    private static final String DEBUG_FILE = "fast_chunks_debug.log";
    private static final SimpleDateFormat TIME_FORMAT = new SimpleDateFormat("HH:mm:ss.SSS");

    private static final long[] AUDIT_DELAYS_MS = {3000L, 15000L, 60000L};
    private static final int MAX_AUDIT_QUEUE = 40000;
    private static final long AUDIT_BUDGET_NANOS = 300000L;
    private static final int MAX_AUDITS_PER_TICK = 16;
    private static final long REPORT_INTERVAL_NANOS = 10000000000L;
    private static final int DARK_VERTEX_MAX = 40;
    private static final int DARK_CHUNK_PERCENT = 40;
    private static final long[] AGE_LIMITS_MS = {500L, 2000L, 5000L, 15000L, 60000L};
    private static final int AGE_BUCKETS = AGE_LIMITS_MS.length + 1;
    private static final int MAX_UNANNOUNCED_LOGS = 30;
    private static final int MAX_UPLOAD_CHANGE_LOGS = 20;

    private static final Object SKY_LIGHT_TYPE;
    private static final Object BLOCK_LIGHT_TYPE;
    private static final Method CHUNK_GET_LIGHT;

    static {
        Object skyType = null;
        Object blockType = null;
        Method cGetLight = null;
        try {
            for (Method m : Chunk.class.getDeclaredMethods()) {
                if (m.getReturnType() != int.class) {
                    continue;
                }
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 4 && p[0].isEnum() && p[1] == int.class && p[2] == int.class && p[3] == int.class) {
                    Object[] constants = p[0].getEnumConstants();
                    if (constants != null) {
                        for (Object c : constants) {
                            String n = ((Enum<?>) c).name();
                            if ("SKY".equals(n)) {
                                skyType = c;
                            } else if ("BLOCK".equals(n)) {
                                blockType = c;
                            }
                        }
                        if (skyType == null && constants.length >= 1) {
                            skyType = constants[0];
                        }
                        if (blockType == null && constants.length >= 2) {
                            blockType = constants[1];
                        }
                    }
                    m.setAccessible(true);
                    cGetLight = m;
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        SKY_LIGHT_TYPE = skyType;
        BLOCK_LIGHT_TYPE = blockType;
        CHUNK_GET_LIGHT = cGetLight;
    }

    public static volatile int level = LEVEL_OFF;
    private static volatile boolean snapshotRequested;
    private static final FastChunksLog LOG = new FastChunksLog(DEBUG_FILE, "================ new debug session ================");

    private static long lastSummaryNanos = System.nanoTime();
    private static long lastReportNanos = System.nanoTime();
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
    private static final AtomicInteger darkFound = new AtomicInteger();
    private static final AtomicInteger silentLightChanged = new AtomicInteger();
    private static final AtomicInteger verifyChecked = new AtomicInteger();
    private static final AtomicInteger verifyMismatches = new AtomicInteger();
    private static final AtomicInteger verifyTick = new AtomicInteger();
    private static final AtomicInteger darkLogCount = new AtomicInteger();
    private static final AtomicInteger staleLogCount = new AtomicInteger();

    private static final AtomicInteger cellSampleTick = new AtomicInteger();
    private static final AtomicInteger hashedBuilds = new AtomicInteger();
    private static final AtomicInteger changedDuringBuild = new AtomicInteger();
    private static final AtomicInteger changedBeforeUpload = new AtomicInteger();
    private static final AtomicInteger darkChunks = new AtomicInteger();
    private static final AtomicInteger auditOk = new AtomicInteger();
    private static final AtomicInteger auditUnannounced = new AtomicInteger();
    private static final AtomicInteger auditAnnounced = new AtomicInteger();
    private static final AtomicInteger auditMoved = new AtomicInteger();
    private static final AtomicInteger auditUnloaded = new AtomicInteger();
    private static final AtomicInteger auditQueueFull = new AtomicInteger();
    private static final AtomicInteger unannouncedLogCount = new AtomicInteger();
    private static final AtomicInteger uploadChangeLogCount = new AtomicInteger();
    private static final AtomicInteger winChangedBuild = new AtomicInteger();
    private static final AtomicInteger winChangedUpload = new AtomicInteger();
    private static final AtomicInteger winAuditOk = new AtomicInteger();
    private static final AtomicInteger winAuditUnannounced = new AtomicInteger();
    private static final AtomicInteger winAuditAnnounced = new AtomicInteger();
    private static final AtomicIntegerArray ageAllHist = new AtomicIntegerArray(AGE_BUCKETS);
    private static final AtomicIntegerArray ageUnannouncedHist = new AtomicIntegerArray(AGE_BUCKETS);
    private static final AtomicIntegerArray detectAgeHist = new AtomicIntegerArray(AGE_BUCKETS);

    private static final class AuditRecord {
        final ChunkBuilder chunk;
        final int x, y, z, sx, sy, sz;
        final int stamp;
        final long neighborAgeMs;
        final long uploadedMs;
        final int darkPercent;
        long hash;
        byte[] cells;
        int audits;
        long dueMs;

        AuditRecord(FastChunkWorkers.CompiledChunk c, long nowMs, int darkPercent) {
            this.chunk = c.chunk;
            this.x = c.x;
            this.y = c.y;
            this.z = c.z;
            this.sx = c.sizeX;
            this.sy = c.sizeY;
            this.sz = c.sizeZ;
            this.stamp = c.stamp;
            this.neighborAgeMs = c.neighborAgeMs;
            this.uploadedMs = nowMs;
            this.darkPercent = darkPercent;
            this.hash = c.lightHashEnd;
            this.cells = c.lightCells;
            this.dueMs = nowMs + AUDIT_DELAYS_MS[0];
        }
    }

    private static final PriorityQueue<AuditRecord> AUDIT_QUEUE =
            new PriorityQueue<>((a, b) -> Long.compare(a.dueMs, b.dueMs));

    public static final class DarkEmitter {
        public final ChunkBuilder chunk;
        public final int stamp;
        public final int blockId;
        public final int expectedRaw;
        public final int ex, ey, ez;
        public final int nx, ny, nz;
        public final int rawWorker;
        public final float natWorker;
        public int rawUpload = -1;
        public float natUpload = -1.0F;
        public long recordedAtMs;

        public DarkEmitter(ChunkBuilder chunk, int stamp, int blockId, int expectedRaw,
                           int ex, int ey, int ez, int nx, int ny, int nz,
                           int rawWorker, float natWorker) {
            this.chunk = chunk;
            this.stamp = stamp;
            this.blockId = blockId;
            this.expectedRaw = expectedRaw;
            this.ex = ex;
            this.ey = ey;
            this.ez = ez;
            this.nx = nx;
            this.ny = ny;
            this.nz = nz;
            this.rawWorker = rawWorker;
            this.natWorker = natWorker;
        }
    }

    private static final int MAX_RECENT_DARK = 40;
    private static final ConcurrentLinkedDeque<DarkEmitter> RECENT_DARK = new ConcurrentLinkedDeque<>();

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
        darkLogCount.set(0);
        staleLogCount.set(0);
        resetAudit();
        lastSummaryNanos = System.nanoTime();
        lastReportNanos = lastSummaryNanos;
        log("DEBUG level -> " + LEVEL_NAMES[level]);
        return level;
    }

    private static void resetAudit() {
        AUDIT_QUEUE.clear();
        RECENT_DARK.clear();
        cellSampleTick.set(0);
        hashedBuilds.set(0);
        changedDuringBuild.set(0);
        changedBeforeUpload.set(0);
        darkChunks.set(0);
        auditOk.set(0);
        auditUnannounced.set(0);
        auditAnnounced.set(0);
        auditMoved.set(0);
        auditUnloaded.set(0);
        auditQueueFull.set(0);
        unannouncedLogCount.set(0);
        uploadChangeLogCount.set(0);
        winChangedBuild.set(0);
        winChangedUpload.set(0);
        winAuditOk.set(0);
        winAuditUnannounced.set(0);
        winAuditAnnounced.set(0);
        for (int i = 0; i < AGE_BUCKETS; i++) {
            ageAllHist.set(i, 0);
            ageUnannouncedHist.set(i, 0);
            detectAgeHist.set(i, 0);
        }
    }

    public static void clearWorldState() {
        RECENT_DARK.clear();
        AUDIT_QUEUE.clear();
    }

    public static void requestSnapshot() {
        snapshotRequested = true;
    }

    public static boolean shouldVerifyChunk() {
        return level == LEVEL_VERIFY
                && verifyMismatches.get() < 10
                && (verifyTick.incrementAndGet() & 3) == 0;
    }

    public static boolean shouldSampleCells() {
        return (cellSampleTick.incrementAndGet() & 31) == 0;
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

    public static byte[] newLightCells(int y0, int sx, int sy, int sz) {
        int yMin = Math.max(0, y0 - 1);
        int yMax = Math.min(127, y0 + sy);
        return new byte[(sx + 2) * (sz + 2) * Math.max(0, yMax - yMin + 1)];
    }

    public static long lightHash(WorldRegion region, int x0, int y0, int z0, int sx, int sy, int sz, byte[] cells) {
        int yMin = Math.max(0, y0 - 1);
        int yMax = Math.min(127, y0 + sy);
        long h = 1469598103934665603L;
        int idx = 0;
        for (int y = yMin; y <= yMax; y++) {
            for (int z = z0 - 1; z <= z0 + sz; z++) {
                for (int x = x0 - 1; x <= x0 + sx; x++) {
                    int v = region.getRawBrightness(x, y, z);
                    h = (h ^ v) * 1099511628211L;
                    if (cells != null && idx < cells.length) {
                        cells[idx] = (byte) v;
                    }
                    idx++;
                }
            }
        }
        return h;
    }

    public static void fillDarkStats(FastChunkWorkers.CompiledChunk c) {
        int dark = 0;
        int total = 0;
        for (FastChunkWorkers.LayerData ld : c.layers) {
            if (!ld.renderedAnything || !ld.hasColor || ld.rawBuffer == null) {
                continue;
            }
            int[] b = ld.rawBuffer;
            int stride = ld.vertexCount > 0 ? ld.bufferPosition / ld.vertexCount : 8;
            if (stride < 6) {
                continue;
            }
            int end = ld.bufferPosition - stride + 1;
            for (int i = 0; i < end; i += stride) {
                int color = b[i + 5];
                int r = color & 255;
                int g = (color >> 8) & 255;
                int bl = (color >> 16) & 255;
                if (Math.max(r, Math.max(g, bl)) <= DARK_VERTEX_MAX) {
                    dark++;
                }
                total++;
            }
        }
        c.darkVerts = dark;
        c.totalVerts = total;
    }

    private static int ageBucket(long ms) {
        if (ms < 0L) {
            return AGE_BUCKETS - 1;
        }
        for (int i = 0; i < AGE_LIMITS_MS.length; i++) {
            if (ms < AGE_LIMITS_MS[i]) {
                return i;
            }
        }
        return AGE_BUCKETS - 1;
    }

    public static void onUploadCheck(FastChunkWorkers.CompiledChunk c) {
        if (c.region == null || level == LEVEL_OFF) {
            return;
        }
        hashedBuilds.incrementAndGet();
        if (c.lightHashStart != c.lightHashEnd) {
            changedDuringBuild.incrementAndGet();
            winChangedBuild.incrementAndGet();
        }
        long now = lightHash(c.region, c.x, c.y, c.z, c.sizeX, c.sizeY, c.sizeZ, null);
        if (now != c.lightHashEnd) {
            changedBeforeUpload.incrementAndGet();
            winChangedUpload.incrementAndGet();
            if (uploadChangeLogCount.incrementAndGet() <= MAX_UPLOAD_CHANGE_LOGS) {
                log("LIGHT_CHANGED_BEFORE_UPLOAD chunk=(" + c.x + "," + c.y + "," + c.z + ")"
                        + " neighborAgeAtBuildMs=" + formatAge(c.neighborAgeMs));
            }
        }
        ageAllHist.incrementAndGet(ageBucket(c.neighborAgeMs));
        int darkPercent = c.totalVerts > 0 ? (int) (c.darkVerts * 100L / c.totalVerts) : 0;
        if (darkPercent >= DARK_CHUNK_PERCENT) {
            darkChunks.incrementAndGet();
        }
        if (AUDIT_QUEUE.size() >= MAX_AUDIT_QUEUE) {
            auditQueueFull.incrementAndGet();
            return;
        }
        AUDIT_QUEUE.add(new AuditRecord(c, System.currentTimeMillis(), darkPercent));
    }

    private static String formatAge(long ms) {
        return ms >= 3600000L ? "unknown" : String.valueOf(ms);
    }

    private static void runAudit() {
        if (AUDIT_QUEUE.isEmpty()) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        long deadline = System.nanoTime() + AUDIT_BUDGET_NANOS;
        for (int i = 0; i < MAX_AUDITS_PER_TICK; i++) {
            AuditRecord r = AUDIT_QUEUE.peek();
            if (r == null || r.dueMs > nowMs) {
                break;
            }
            AUDIT_QUEUE.poll();
            auditOne(r, nowMs);
            if (System.nanoTime() >= deadline) {
                break;
            }
        }
    }

    private static void auditOne(AuditRecord r, long nowMs) {
        ChunkBuilder cb = r.chunk;
        if (cb.world == null || cb.x != r.x || cb.y != r.y || cb.z != r.z) {
            auditMoved.incrementAndGet();
            return;
        }
        int stampNow = ((FastChunkWorkers.ChunkStampAccess) cb).fastChunks$getDirtyStamp();
        if (stampNow != r.stamp || cb.dirty || FastChunkWorkers.isPending(cb)) {
            auditAnnounced.incrementAndGet();
            winAuditAnnounced.incrementAndGet();
            return;
        }
        if (!FastChunkGovernor.columnsLoaded(cb)) {
            auditUnloaded.incrementAndGet();
            return;
        }
        WorldRegion region;
        try {
            region = new WorldRegion(cb.world, r.x - 1, r.y - 1, r.z - 1, r.x + r.sx + 1, r.y + r.sy + 1, r.z + r.sz + 1);
        } catch (Throwable t) {
            auditMoved.incrementAndGet();
            return;
        }
        byte[] currentCells = r.cells != null ? new byte[r.cells.length] : null;
        long h = lightHash(region, r.x, r.y, r.z, r.sx, r.sy, r.sz, currentCells);
        r.audits++;
        if (h == r.hash) {
            auditOk.incrementAndGet();
            winAuditOk.incrementAndGet();
        } else {
            auditUnannounced.incrementAndGet();
            winAuditUnannounced.incrementAndGet();
            ageUnannouncedHist.incrementAndGet(ageBucket(r.neighborAgeMs));
            detectAgeHist.incrementAndGet(ageBucket(nowMs - r.uploadedMs));
            if (unannouncedLogCount.incrementAndGet() <= MAX_UNANNOUNCED_LOGS) {
                String detail = (r.cells != null && currentCells != null) ? describeCellDiff(r, r.cells, currentCells) : "";
                log("UNANNOUNCED_LIGHT chunk=(" + r.x + "," + r.y + "," + r.z + ")"
                        + " audit#" + r.audits
                        + " ageMs=" + (nowMs - r.uploadedMs)
                        + " neighborAgeAtBuildMs=" + formatAge(r.neighborAgeMs)
                        + " dark%=" + r.darkPercent
                        + detail);
            }
            r.hash = h;
            if (currentCells != null) {
                r.cells = currentCells;
            }
        }
        if (r.audits < AUDIT_DELAYS_MS.length) {
            r.dueMs = r.uploadedMs + AUDIT_DELAYS_MS[r.audits];
            AUDIT_QUEUE.add(r);
        }
    }

    private static String describeCellDiff(AuditRecord r, byte[] before, byte[] after) {
        int changed = 0;
        int brighter = 0;
        int darker = 0;
        int first = -1;
        for (int i = 0; i < before.length; i++) {
            if (before[i] != after[i]) {
                changed++;
                if (after[i] > before[i]) {
                    brighter++;
                } else {
                    darker++;
                }
                if (first < 0) {
                    first = i;
                }
            }
        }
        if (first < 0) {
            return " cells=identical";
        }
        int nx = r.sx + 2;
        int nz = r.sz + 2;
        int yMin = Math.max(0, r.y - 1);
        int x = r.x - 1 + first % nx;
        int z = r.z - 1 + (first / nx) % nz;
        int y = yMin + first / (nx * nz);
        return " cellsChanged=" + changed + " brighter=" + brighter + " darker=" + darker
                + " first=(" + x + "," + y + "," + z + ") " + before[first] + "->" + after[first];
    }

    private static String histString(AtomicIntegerArray hist) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < AGE_BUCKETS; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(hist.get(i));
        }
        return sb.append("]").toString();
    }

    private static void logAuditReport() {
        log("AUDIT_REPORT hashedBuilds=" + hashedBuilds.get()
                + " changedDuringBuild=" + changedDuringBuild.get()
                + " changedBeforeUpload=" + changedBeforeUpload.get()
                + " darkChunks(>=" + DARK_CHUNK_PERCENT + "%)=" + darkChunks.get()
                + " | audit ok=" + auditOk.get()
                + " unannounced=" + auditUnannounced.get()
                + " announced=" + auditAnnounced.get()
                + " moved=" + auditMoved.get()
                + " unloaded=" + auditUnloaded.get()
                + " queue=" + AUDIT_QUEUE.size()
                + " queueFull=" + auditQueueFull.get());
        log("AUDIT_REPORT neighborAgeAtBuild buckets(<0.5s,<2s,<5s,<15s,<60s,>=60s/unknown)"
                + " allBuilds=" + histString(ageAllHist)
                + " unannounced=" + histString(ageUnannouncedHist)
                + " | detectedAfter(upload) unannounced=" + histString(detectAgeHist));
    }

    public static void recordDarkEmitter(DarkEmitter de) {
        if (de == null) return;
        de.recordedAtMs = System.currentTimeMillis();
        darkFound.incrementAndGet();
        if (de.rawUpload >= 0 && de.rawUpload != de.rawWorker) {
            silentLightChanged.incrementAndGet();
        }
        for (DarkEmitter existing : RECENT_DARK) {
            if (existing.chunk == de.chunk && existing.ex == de.ex && existing.ey == de.ey && existing.ez == de.ez) {
                RECENT_DARK.remove(existing);
                break;
            }
        }
        RECENT_DARK.addFirst(de);
        while (RECENT_DARK.size() > MAX_RECENT_DARK) {
            RECENT_DARK.pollLast();
        }
        if (darkLogCount.incrementAndGet() <= 20) {
            log("DARK_EMITTER chunk=(" + de.chunk.x + "," + de.chunk.y + "," + de.chunk.z + ")"
                    + " id=" + de.blockId + "@(" + de.ex + "," + de.ey + "," + de.ez + ")"
                    + " air@(" + de.nx + "," + de.ny + "," + de.nz + ")"
                    + " exp>=" + de.expectedRaw
                    + " rawW=" + de.rawWorker + " natW=" + round2(de.natWorker)
                    + " rawU=" + de.rawUpload + " natU=" + round2(de.natUpload));
        }
    }

    @SuppressWarnings("rawtypes")
    public static void tickMainThread(List dirtyChunks, LivingEntity camera) {
        if (snapshotRequested) {
            snapshotRequested = false;
            runSnapshot(dirtyChunks, camera);
        }
        if (level == LEVEL_OFF) {
            return;
        }
        runAudit();
        long now = System.nanoTime();
        if (now - lastSummaryNanos >= 2000000000L) {
            lastSummaryNanos = now;
            flushSummary(dirtyChunks != null ? dirtyChunks.size() : 0);
        }
        if (now - lastReportNanos >= REPORT_INTERVAL_NANOS) {
            lastReportNanos = now;
            logAuditReport();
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
        int df = darkFound.getAndSet(0);
        int slc = silentLightChanged.getAndSet(0);
        int wcb = winChangedBuild.getAndSet(0);
        int wcu = winChangedUpload.getAndSet(0);
        int wao = winAuditOk.getAndSet(0);
        int wau = winAuditUnannounced.getAndSet(0);
        int waa = winAuditAnnounced.getAndSet(0);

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
                .append(" catchup=").append(FastChunkWorkers.catchUpTotal())
                .append(" | darkEmit=").append(df)
                .append(" silentLight=").append(slc)
                .append(" | lightChg build=").append(wcb)
                .append(" upload=").append(wcu)
                .append(" | audit ok=").append(wao)
                .append(" unann=").append(wau)
                .append(" annc=").append(waa)
                .append(" pend=").append(AUDIT_QUEUE.size());
        if (level == LEVEL_VERIFY) {
            sb.append(" | verify=").append(verifyChecked.getAndSet(0))
                    .append(" err=").append(verifyMismatches.get());
        }
        log(sb.toString());
    }

    @SuppressWarnings("rawtypes")
    private static void runSnapshot(List dirtyChunks, LivingEntity camera) {
        darkLogCount.set(0);
        staleLogCount.set(0);
        log("================ SNAPSHOT ================");
        log("level=" + LEVEL_NAMES[level]
                + " mode=" + FastChunksState.mode
                + " dirtyChunks=" + (dirtyChunks != null ? dirtyChunks.size() : 0)
                + " inFlight=" + FastChunkWorkers.inFlightCount()
                + " ready=" + FastChunkWorkers.readyQueueCount()
                + " failCache=" + FastChunkWorkers.failedStampsCount()
                + " trackedDarkEmitters=" + RECENT_DARK.size());
        logAuditReport();

        World world = (camera != null) ? camera.world : null;
        if (world == null) {
            for (DarkEmitter de : RECENT_DARK) {
                if (de.chunk != null && de.chunk.world != null) {
                    world = de.chunk.world;
                    break;
                }
            }
        }
        if (world == null && dirtyChunks != null) {
            for (int i = 0; i < dirtyChunks.size(); i++) {
                Object o = dirtyChunks.get(i);
                if (o instanceof ChunkBuilder && ((ChunkBuilder) o).world != null) {
                    world = ((ChunkBuilder) o).world;
                    break;
                }
            }
        }
        if (world != null) {
            dumpWorldLightState(world);
        }
        if (camera != null && camera.world != null) {
            dumpCameraLight(camera);
        }

        if (RECENT_DARK.isEmpty()) {
            log("No dark emitters tracked yet. Enable Ctrl+F6 (LIGHT) before flying to capture them.");
        } else {
            int worldUnlit = 0;
            int missedRebuild = 0;
            int pendingOrDirty = 0;
            int rebuiltOk = 0;
            int unloaded = 0;
            int printed = 0;

            for (DarkEmitter de : RECENT_DARK) {
                ChunkBuilder cb = de.chunk;
                if (cb == null || cb.world == null) {
                    unloaded++;
                    continue;
                }
                int curStamp = ((FastChunkWorkers.ChunkStampAccess) cb).fastChunks$getDirtyStamp();
                boolean pending = FastChunkWorkers.isPending(cb);
                boolean inDirtyList = dirtyChunks != null && dirtyChunks.contains(cb);
                int rawNow = -1;
                float natNow = -1.0F;
                int blockNow = -1;

                if (isAreaLoaded(cb.world, de.nx, de.nz)) {
                    try {
                        WorldRegion reg = new WorldRegion(cb.world, de.nx - 1, de.ny - 1, de.nz - 1, de.nx + 1, de.ny + 1, de.nz + 1);
                        rawNow = reg.getRawBrightness(de.nx, de.ny, de.nz);
                        natNow = reg.getNaturalBrightness(de.nx, de.ny, de.nz, 0);
                        blockNow = reg.getBlockId(de.ex, de.ey, de.ez);
                    } catch (Throwable ignored) {
                    }
                } else {
                    unloaded++;
                    continue;
                }

                String status;
                if (rawNow < de.expectedRaw - 1) {
                    status = "WORLD_UNLIT";
                    worldUnlit++;
                } else if (curStamp != de.stamp) {
                    status = "REBUILT_OK";
                    rebuiltOk++;
                } else if (cb.dirty || pending || inDirtyList) {
                    status = "PENDING_OR_DIRTY";
                    pendingOrDirty++;
                } else {
                    status = "MISSED_REBUILD";
                    missedRebuild++;
                }

                if (printed < 20) {
                    printed++;
                    log("  [" + status + "] chunk=(" + cb.x + "," + cb.y + "," + cb.z + ")"
                            + " id=" + de.blockId + "(now=" + blockNow + ")@(" + de.ex + "," + de.ey + "," + de.ez + ")"
                            + " raw(W=" + de.rawWorker + ",U=" + de.rawUpload + ",NOW=" + rawNow + "/exp>=" + de.expectedRaw + ")"
                            + " natNow=" + round2(natNow)
                            + " stamp=" + de.stamp + "->" + curStamp
                            + " dirty=" + cb.dirty + " pend=" + pending + " inList=" + inDirtyList);
                }
            }
            log("DARK_SUMMARY: WORLD_UNLIT=" + worldUnlit
                    + " MISSED_REBUILD=" + missedRebuild
                    + " PENDING_OR_DIRTY=" + pendingOrDirty
                    + " REBUILT_OK=" + rebuiltOk
                    + " UNLOADED=" + unloaded);
        }
        log("============== END SNAPSHOT ==============");
    }

    private static void dumpCameraLight(LivingEntity camera) {
        World world = camera.world;
        int px = (int) Math.floor(camera.x);
        int py = (int) Math.floor(camera.y);
        int pz = (int) Math.floor(camera.z);
        int feetY = py - 1;
        if (feetY < 1 || feetY > 126 || !isAreaLoaded(world, px, pz)) {
            log("CAMERA_PROBE: out of bounds or unloaded at (" + px + "," + py + "," + pz + ")");
            return;
        }
        try {
            WorldRegion reg = new WorldRegion(world, px - 2, Math.max(0, feetY - 2), pz - 2, px + 2, Math.min(127, py + 1), pz + 2);
            int roofY = -1;
            int roofId = 0;
            for (int y = 127; y > feetY; y--) {
                int id = world.getBlockId(px, y, pz);
                if (id != 0) {
                    roofY = y;
                    roofId = id;
                    break;
                }
            }
            log("CAMERA_PROBE pos=(" + px + "," + feetY + "," + pz + ") roofY=" + roofY + "(id=" + roofId + ")");
            log("  EYE   " + formatPointLight(world, reg, px, py, pz));
            log("  FEET  " + formatPointLight(world, reg, px, feetY, pz));
            log("  FLOOR " + formatPointLight(world, reg, px, feetY - 1, pz));
            log("  N(+X) " + formatPointLight(world, reg, px + 1, feetY, pz)
                    + " | N(-X) " + formatPointLight(world, reg, px - 1, feetY, pz));
            log("  N(+Z) " + formatPointLight(world, reg, px, feetY, pz + 1)
                    + " | N(-Z) " + formatPointLight(world, reg, px, feetY, pz - 1));
        } catch (Throwable t) {
            log("CAMERA_PROBE err: " + t);
        }
    }

    private static String formatPointLight(World world, WorldRegion reg, int x, int y, int z) {
        int id = reg.getBlockId(x, y, z);
        int sky = readChunkLight(world, SKY_LIGHT_TYPE, x, y, z);
        int blk = readChunkLight(world, BLOCK_LIGHT_TYPE, x, y, z);
        int raw = reg.getRawBrightness(x, y, z);
        float nat = reg.getNaturalBrightness(x, y, z, 0);
        return "id=" + id + " sky=" + sky + " blk=" + blk + " raw=" + raw + " nat=" + round2(nat);
    }

    private static int readChunkLight(World world, Object lightType, int x, int y, int z) {
        if (CHUNK_GET_LIGHT == null || lightType == null || y < 0 || y > 127) {
            return -1;
        }
        try {
            Chunk c = world.getChunk(x >> 4, z >> 4);
            if (c != null && !c.isEmpty()) {
                return (Integer) CHUNK_GET_LIGHT.invoke(c, lightType, x & 15, y, z & 15);
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static boolean isAreaLoaded(World world, int x, int z) {
        int minCX = (x - 1) >> 4;
        int maxCX = (x + 1) >> 4;
        int minCZ = (z - 1) >> 4;
        int maxCZ = (z + 1) >> 4;
        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                Chunk c = world.getChunk(cx, cz);
                if (c == null || c.isEmpty()) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void dumpWorldLightState(World world) {
        StringBuilder sb = new StringBuilder("WORLD_LIGHT_STATE:");
        for (Field f : World.class.getDeclaredFields()) {
            String name = f.getName();
            if (!name.toLowerCase().contains("light") && !name.toLowerCase().contains("dark")) {
                continue;
            }
            try {
                f.setAccessible(true);
                Object val = f.get(world);
                if (val instanceof Collection) {
                    sb.append(" ").append(name).append(".size=").append(((Collection<?>) val).size());
                } else if (val instanceof Number || val instanceof Boolean) {
                    sb.append(" ").append(name).append("=").append(val);
                }
            } catch (Throwable ignored) {
            }
        }
        log(sb.toString());
    }

    public static void log(String message) {
        System.out.println("[FastChunks-DBG] " + message);
        synchronized (FastChunksDebug.class) {
            LOG.write(TIME_FORMAT.format(new Date()) + " | " + message);
        }
    }

    private static String round2(float value) {
        return String.valueOf(Math.round(value * 100.0F) / 100.0F);
    }
}