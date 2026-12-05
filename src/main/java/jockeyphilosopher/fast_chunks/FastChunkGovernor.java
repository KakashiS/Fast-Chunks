package jockeyphilosopher.fast_chunks;

import java.util.HashMap;
import java.util.List;
import jockeyphilosopher.fast_chunks.mixin.WorldAccessor;
import net.minecraft.client.render.chunk.ChunkBuilder;
import net.minecraft.world.World;

public final class FastChunkGovernor {
    private FastChunkGovernor() {
    }

    public interface LoadedAccess {
        boolean fastChunks$isLoaded(int chunkX, int chunkZ);
    }

    private static final long MAX_CREDIT_NANOS = 8000000L;
    private static final long MAX_DEBT_NANOS = 40000000L;
    private static final long MAX_TICK_NANOS = 50000000L;
    private static final double MAX_RATE_CREDIT = 3.0;
    private static final double MAX_RATE_DEBT = 6.0;
    private static final int MAX_LOAD_DEPTH = 64;
    private static final long UNKNOWN_AGE_MS = 3600000L;
    private static final int GATE_HIGH = 200000;
    private static final int GATE_LOW = 60000;
    private static final int MAX_DRAIN_CALLS = 8;
    private static final int MAX_GATE_LOGS = 40;
    private static final int MAX_TRACKED_COLUMNS = 65536;

    private static volatile LoadedAccess source;
    private static long creditNanos;
    private static double rateCredit;
    private static long lastTickNanos;

    private static int loadDepth;
    private static boolean rootFresh;
    private static long rootStartNanos;
    private static long loadedNanosTotal;
    private static long freshLoadsTotal;

    private static final int[] loadStackX = new int[MAX_LOAD_DEPTH];
    private static final int[] loadStackZ = new int[MAX_LOAD_DEPTH];
    private static final boolean[] loadStackFresh = new boolean[MAX_LOAD_DEPTH];
    private static final HashMap<Long, Long> columnLoadedMs = new HashMap<>();

    private static boolean gateClosed;
    private static boolean gateInitLogged;
    private static boolean drainDisabled;
    private static long gateClosedSinceMs;
    private static int gateCloseCount;
    private static int gateLogs;
    private static int lastQueueSize = -1;

    public static void register(LoadedAccess access) {
        if (FastChunkWorkers.isWorkerThread()) {
            return;
        }
        if (source != access) {
            columnLoadedMs.clear();
            source = access;
        }
    }

    public static void resetDepth() {
        loadDepth = 0;
    }

    public static void clearWorldState() {
        columnLoadedMs.clear();
        loadDepth = 0;
        gateClosed = false;
        lastQueueSize = -1;
    }

    public static void releaseSource() {
        source = null;
    }

    public static void noteLoadBegin(boolean fresh, int chunkX, int chunkZ) {
        if (FastChunkWorkers.isWorkerThread()) {
            return;
        }
        if (loadDepth == 0) {
            rootFresh = fresh;
            rootStartNanos = System.nanoTime();
        }
        if (loadDepth < MAX_LOAD_DEPTH) {
            loadStackX[loadDepth] = chunkX;
            loadStackZ[loadDepth] = chunkZ;
            loadStackFresh[loadDepth] = fresh;
        }
        loadDepth++;
    }

    public static void noteLoadEnd() {
        if (FastChunkWorkers.isWorkerThread()) {
            return;
        }
        if (loadDepth <= 0) {
            loadDepth = 0;
            return;
        }
        loadDepth--;
        if (loadDepth < MAX_LOAD_DEPTH && loadStackFresh[loadDepth] && FastChunksDebug.isEnabled()) {
            if (columnLoadedMs.size() >= MAX_TRACKED_COLUMNS) {
                columnLoadedMs.clear();
            }
            columnLoadedMs.put(columnKey(loadStackX[loadDepth], loadStackZ[loadDepth]), System.currentTimeMillis());
        }
        if (loadDepth == 0 && rootFresh) {
            loadedNanosTotal += System.nanoTime() - rootStartNanos;
            freshLoadsTotal++;
        }
    }

    private static long columnKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }

    public static long neighborAgeMs(ChunkBuilder chunk) {
        int cx = chunk.x >> 4;
        int cz = chunk.z >> 4;
        long newest = Long.MIN_VALUE;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Long t = columnLoadedMs.get(columnKey(cx + dx, cz + dz));
                if (t != null && t > newest) {
                    newest = t;
                }
            }
        }
        if (newest == Long.MIN_VALUE) {
            return UNKNOWN_AGE_MS;
        }
        return System.currentTimeMillis() - newest;
    }

    public static boolean enabled() {
        return FastChunksConfig.generationShare < 100 || FastChunksConfig.generationRate > 0;
    }

    public static void tick() {
        long now = System.nanoTime();
        if (lastTickNanos != 0L) {
            long dt = now - lastTickNanos;
            if (dt > MAX_TICK_NANOS) {
                dt = MAX_TICK_NANOS;
            }
            creditNanos += dt * FastChunksConfig.generationShare / 100L;
            if (creditNanos > MAX_CREDIT_NANOS) {
                creditNanos = MAX_CREDIT_NANOS;
            }
            int rate = FastChunksConfig.generationRate;
            if (rate > 0) {
                rateCredit += dt / 1.0E9 * rate;
                if (rateCredit > MAX_RATE_CREDIT) {
                    rateCredit = MAX_RATE_CREDIT;
                }
            } else {
                rateCredit = MAX_RATE_CREDIT;
            }
        }
        lastTickNanos = now;
    }

    private static void gateLog(String message) {
        if (FastChunksConfig.debug && gateLogs++ < MAX_GATE_LOGS) {
            FastChunksDebug.log(message);
        }
    }

    private static int lightQueueSize(World world) {
        if (world == null) {
            return -1;
        }
        List q = ((WorldAccessor) world).fastChunks$getLightingQueue();
        if (q == null) {
            return -1;
        }
        lastQueueSize = q.size();
        return lastQueueSize;
    }

    private static void logGateInit() {
        if (!gateInitLogged) {
            gateInitLogged = true;
            gateLog("LIGHT_GATE init: high=" + GATE_HIGH + " low=" + GATE_LOW);
        }
    }

    public static boolean lightGateOpen(World world) {
        logGateInit();
        int size = lightQueueSize(world);
        if (size < 0) {
            return true;
        }
        if (gateClosed) {
            if (size <= GATE_LOW) {
                gateClosed = false;
                gateLog("LIGHT_GATE open queue=" + size + " closedMs=" + (System.currentTimeMillis() - gateClosedSinceMs) + " closes=" + gateCloseCount);
            }
        } else if (size >= GATE_HIGH) {
            gateClosed = true;
            gateClosedSinceMs = System.currentTimeMillis();
            gateCloseCount++;
            gateLog("LIGHT_GATE closed queue=" + size + " closes=" + gateCloseCount);
        }
        return !gateClosed;
    }

    public static void drainLighting(World world, long deadlineNanos) {
        if (world == null || lightGateOpen(world) || drainDisabled) {
            return;
        }
        try {
            WorldAccessor accessor = (WorldAccessor) world;
            for (int i = 0; i < MAX_DRAIN_CALLS && System.nanoTime() < deadlineNanos; i++) {
                if (!accessor.fastChunks$doLightingUpdates()) {
                    break;
                }
            }
        } catch (Throwable t) {
            drainDisabled = true;
            gateLog("LIGHT_GATE drain disabled: " + t);
        }
    }

    public static boolean gateClosed() {
        return gateClosed;
    }

    public static int lastQueueSize() {
        return lastQueueSize;
    }

    public static boolean mayGenerate(World world) {
        if (!lightGateOpen(world)) {
            return false;
        }
        return !enabled() || (creditNanos > 0L && rateCredit >= 1.0);
    }

    public static boolean columnsLoaded(ChunkBuilder chunk) {
        LoadedAccess access = source;
        if (access == null) {
            return true;
        }
        int minCX = (chunk.x - 1) >> 4;
        int minCZ = (chunk.z - 1) >> 4;
        int maxCX = (chunk.x + chunk.sizeX + 1) >> 4;
        int maxCZ = (chunk.z + chunk.sizeZ + 1) >> 4;
        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                if (!access.fastChunks$isLoaded(cx, cz)) {
                    return false;
                }
            }
        }
        return true;
    }

    public static boolean generateOne(ChunkBuilder chunk) {
        LoadedAccess access = source;
        if (access == null || chunk.world == null) {
            return false;
        }
        int minCX = (chunk.x - 1) >> 4;
        int minCZ = (chunk.z - 1) >> 4;
        int maxCX = (chunk.x + chunk.sizeX + 1) >> 4;
        int maxCZ = (chunk.z + chunk.sizeZ + 1) >> 4;
        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                if (!access.fastChunks$isLoaded(cx, cz)) {
                    long loadsBefore = freshLoadsTotal;
                    long nanosBefore = loadedNanosTotal;
                    chunk.world.getChunk(cx, cz);
                    long fresh = freshLoadsTotal - loadsBefore;
                    creditNanos -= loadedNanosTotal - nanosBefore;
                    if (creditNanos < -MAX_DEBT_NANOS) {
                        creditNanos = -MAX_DEBT_NANOS;
                    }
                    rateCredit -= fresh;
                    if (rateCredit < -MAX_RATE_DEBT) {
                        rateCredit = -MAX_RATE_DEBT;
                    }
                    return fresh > 0L;
                }
            }
        }
        return false;
    }
}