package jockeyphilosopher.fast_chunks;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.block.Block;
import net.minecraft.client.render.chunk.ChunkBuilder;
import net.minecraft.world.BlockView;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.Display;

public final class FastChunksState {
    private FastChunksState() {
    }

    public static final int MODE_OFF = 0;
    public static final int MODE_SAFE = 1;
    public static final int MODE_FAST = 2;
    private static final String[] MODE_NAMES = {"OFF", "SAFE", "FAST"};

    public static final int MAX_REPEATS = 64;

    private static final double FRAME_SHARE = 0.9;
    private static final long MIN_BUDGET_NANOS = 500000L;
    private static final long MIN_SHARE_DIVISOR = 3L;
    private static final long MAX_BUDGET_NANOS = 12000000L;
    private static final long MAX_NON_REBUILD_NANOS = 30000000L;
    private static final long MAX_FRAME_SAMPLE_NANOS = 50000000L;
    private static final long MIN_BIAS_NANOS = -2000000L;
    private static final long MAX_BIAS_NANOS = 8000000L;
    private static final String STATS_FILE = "fast_chunks_stats.txt";

    private static final int HIST_BUCKETS = 200;
    private static final long HIST_STEP_NANOS = 250000L;

    public static int mode = MODE_FAST;
    public static boolean reentry;
    public static volatile int darkVersion;

    private static long nonRebuildEmaNanos;
    private static long frameRebuildNanos;
    private static long budgetSumNanos;
    private static long frameEmaNanos;
    private static long budgetBiasNanos;
    private static long biasSumNanos;
    private static volatile boolean cullEnabled = true;

    private static final int[] VANILLA_SOLID_IDS = {
            1, 2, 3, 4, 5, 7, 12, 13, 14, 15, 16, 17, 19, 21, 22, 24,
            35, 41, 42, 43, 45, 47, 48, 49, 56, 57, 73, 74, 80, 82, 87, 88
    };
    private static final boolean[] VANILLA_SOLID = new boolean[256];
    private static final byte[] solidState = new byte[256];

    private static final int[] BOUNDS_SAFE_IDS = {8, 9, 18, 20, 79, 89};
    private static final boolean[] BOUNDS_SAFE = new boolean[256];
    private static final byte[] boundsState = new byte[256];

    static {
        for (int id : VANILLA_SOLID_IDS) {
            VANILLA_SOLID[id] = true;
        }
        for (int id : BOUNDS_SAFE_IDS) {
            BOUNDS_SAFE[id] = true;
        }
    }

    private static boolean cullKeyWas;
    private static boolean workerKeyWas;
    private static boolean debugKeyWas;
    private static boolean snapshotKeyWas;
    private static boolean modeKeyWas;
    private static boolean fpsKeyWas;
    private static boolean threadsKeyWas;

    private static long windowStartNanos = System.nanoTime();
    private static long lastFrameNanos;
    private static int frames;
    private static long maxFrameNanos;

    private static final int[] frameHist = new int[HIST_BUCKETS];
    private static int hitch8;
    private static int hitch16;
    private static int hitch33;
    private static int hitch50;

    private static int rebuilds;
    private static long compileNanos;
    private static long maxCompileNanos;
    private static int queueSize;

    private static long renderStartNanos;
    private static long maxRenderNanos;

    private static boolean compilePending;
    private static long compileStartNanos;
    private static int compileUpdatesBefore;
    private static boolean hookAnnounced;

    private static final int MAX_LOAD_DEPTH = 64;
    private static final long[] loadStartNanos = new long[MAX_LOAD_DEPTH];
    private static final boolean[] loadFresh = new boolean[MAX_LOAD_DEPTH];
    private static int loadDepth;
    private static int loads;
    private static long loadNanos;
    private static long maxLoadNanos;

    private static int rbDepth;
    private static long rbStartNanos;
    private static int rbUpdatesBefore;
    private static int rbFast;
    private static int rbLight;
    private static int rbMedium;
    private static int rbHeavy;
    private static long rbSumNanos;
    private static long rbMaxNanos;
    private static final AtomicLong skippedBlocks = new AtomicLong();

    private static byte[] cacheData = new byte[0];
    private static BlockView cacheView;
    private static int cacheX0;
    private static int cacheY0;
    private static int cacheZ0;
    private static int cacheSX;
    private static int cacheSY;
    private static int cacheSZ;

    private static final SimpleDateFormat TIME_FORMAT = new SimpleDateFormat("HH:mm:ss");
    private static final FastChunksLog LOG = new FastChunksLog(STATS_FILE, "---------------- new session ----------------");
    private static final long IDLE_NANOS = 5000000000L;
    private static long lastCompileNanos;
    private static boolean compileSeen;

    private static long frameTargetNanos() {
        return (long) (1.0E9 / FastChunksConfig.budgetFps() * FRAME_SHARE);
    }

    public static long budgetNanos() {
        long target = frameTargetNanos();
        long budget = target - nonRebuildEmaNanos - budgetBiasNanos;
        long shareBudget = nonRebuildEmaNanos / MIN_SHARE_DIVISOR;
        if (budget < shareBudget) {
            budget = shareBudget;
        }
        if (budget < MIN_BUDGET_NANOS) {
            budget = MIN_BUDGET_NANOS;
        }
        if (budget > MAX_BUDGET_NANOS) {
            budget = MAX_BUDGET_NANOS;
        }
        return budget;
    }

    public static long compileStartNanos() {
        return compileStartNanos;
    }

    public static void onFrame() {
        pollKeys();

        long now = System.nanoTime();

        rbDepth = 0;
        loadDepth = 0;
        FastChunkGovernor.resetDepth();
        if (compileSeen && now - lastCompileNanos > IDLE_NANOS) {
            compileSeen = false;
            onIdle();
        }

        if (lastFrameNanos != 0L) {
            long dt = now - lastFrameNanos;
            long nonRebuild = dt - frameRebuildNanos;
            if (nonRebuild < 0L) {
                nonRebuild = 0L;
            }
            if (nonRebuild > MAX_NON_REBUILD_NANOS) {
                nonRebuild = MAX_NON_REBUILD_NANOS;
            }
            if (nonRebuildEmaNanos == 0L) {
                nonRebuildEmaNanos = nonRebuild;
            } else {
                nonRebuildEmaNanos += (nonRebuild - nonRebuildEmaNanos) / 10L;
            }
            long sample = dt > MAX_FRAME_SAMPLE_NANOS ? MAX_FRAME_SAMPLE_NANOS : dt;
            if (frameEmaNanos == 0L) {
                frameEmaNanos = sample;
            } else {
                frameEmaNanos += (sample - frameEmaNanos) / 10L;
            }
            long error = frameEmaNanos - frameTargetNanos();
            budgetBiasNanos += error / 8L;
            if (budgetBiasNanos < MIN_BIAS_NANOS) {
                budgetBiasNanos = MIN_BIAS_NANOS;
            }
            if (budgetBiasNanos > MAX_BIAS_NANOS) {
                budgetBiasNanos = MAX_BIAS_NANOS;
            }
            budgetSumNanos += budgetNanos();
            biasSumNanos += budgetBiasNanos;
            frames++;
            recordFrameTime(dt);
            if (dt > maxFrameNanos) {
                maxFrameNanos = dt;
            }
        }
        frameRebuildNanos = 0L;
        lastFrameNanos = now;

        if (now - windowStartNanos >= 1000000000L) {
            flush(now);
        }
    }

    private static void recordFrameTime(long dt) {
        int bucket = (int) (dt / HIST_STEP_NANOS);
        if (bucket >= HIST_BUCKETS) {
            bucket = HIST_BUCKETS - 1;
        }
        frameHist[bucket]++;
        if (dt > 8000000L) {
            hitch8++;
        }
        if (dt > 16700000L) {
            hitch16++;
        }
        if (dt > 33300000L) {
            hitch33++;
        }
        if (dt > 50000000L) {
            hitch50++;
        }
    }

    private static long percentile99Nanos() {
        long total = 0L;
        for (int count : frameHist) {
            total += count;
        }
        if (total == 0L) {
            return 0L;
        }
        long need = (total * 99L + 99L) / 100L;
        long cumulative = 0L;
        for (int i = 0; i < HIST_BUCKETS; i++) {
            cumulative += frameHist[i];
            if (cumulative >= need) {
                return (i + 1) * HIST_STEP_NANOS;
            }
        }
        return HIST_BUCKETS * HIST_STEP_NANOS;
    }

    private static void pollKeys() {
        if (!FastChunksConfig.debug) {
            return;
        }
        try {
            boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);

            boolean debugKey = ctrl && Keyboard.isKeyDown(Keyboard.KEY_F6);
            if (debugKey && !debugKeyWas) {
                FastChunksDebug.cycleLevel();
                appendToFile("debug level " + FastChunksDebug.levelName());
            }
            debugKeyWas = debugKey;

            boolean snapshotKey = ctrl && Keyboard.isKeyDown(Keyboard.KEY_F7);
            if (snapshotKey && !snapshotKeyWas) {
                FastChunksDebug.requestSnapshot();
                appendToFile("debug snapshot requested");
            }
            snapshotKeyWas = snapshotKey;

            boolean modeKey = ctrl && Keyboard.isKeyDown(Keyboard.KEY_F8);
            if (modeKey && !modeKeyWas) {
                int previousMode = mode;
                mode = (mode + 1) % MODE_NAMES.length;
                if (previousMode == MODE_FAST) {
                    FastChunkWorkers.abandonAll();
                }
                appendToFile("mode switched to " + MODE_NAMES[mode]);
            }
            modeKeyWas = modeKey;

            boolean fpsKey = ctrl && Keyboard.isKeyDown(Keyboard.KEY_F9);
            if (fpsKey && !fpsKeyWas) {
                int fps = FastChunksConfig.cycleTargetFps();
                appendToFile("target fps " + FastChunksConfig.fpsName(fps));
            }
            fpsKeyWas = fpsKey;

            boolean threadsKey = ctrl && Keyboard.isKeyDown(Keyboard.KEY_F4);
            if (threadsKey && !threadsKeyWas) {
                int count = FastChunksConfig.cycleWorkerCount();
                appendToFile("workers " + FastChunksConfig.workersName(count));
            }
            threadsKeyWas = threadsKey;

            boolean cullKey = ctrl && Keyboard.isKeyDown(Keyboard.KEY_F10);
            if (cullKey && !cullKeyWas) {
                cullEnabled = !cullEnabled;
                appendToFile("enclosed skip " + (cullEnabled ? "on" : "off"));
            }
            cullKeyWas = cullKey;

            boolean workerKey = ctrl && Keyboard.isKeyDown(Keyboard.KEY_F12);
            if (workerKey && !workerKeyWas) {
                int workerMode = FastChunkScheduler.cycleWorkerMode();
                appendToFile("worker mode " + (workerMode == 0 ? "all" : workerMode == 1 ? "serial" : "off"));
            }
            workerKeyWas = workerKey;
        } catch (RuntimeException ignored) {
        }
    }

    private static void markCompile() {
        lastCompileNanos = System.nanoTime();
        compileSeen = true;
    }

    public static void onWorldChange() {
        FastChunkWorkers.clearWorldState();
        FastChunkGovernor.clearWorldState();
        FastChunksDebug.clearWorldState();
        cacheView = null;
        rbDepth = 0;
        loadDepth = 0;
    }

    private static void onIdle() {
        onWorldChange();
        FastChunkGovernor.releaseSource();
    }

    private static void announceHook() {
        if (!hookAnnounced) {
            hookAnnounced = true;
            System.out.println("[FastChunks] compileChunks hook is active");
            appendToFile("compileChunks hook is active");
        }
    }

    public static void compileBegin() {
        announceHook();
        markCompile();
        compilePending = true;
        compileStartNanos = System.nanoTime();
        compileUpdatesBefore = ChunkBuilder.chunkUpdates;
    }

    public static void compileEnd(int queue) {
        if (!compilePending) {
            return;
        }
        compilePending = false;
        recordCompile(System.nanoTime() - compileStartNanos, ChunkBuilder.chunkUpdates - compileUpdatesBefore, queue);
    }

    public static void recordCompile(long nanos, int rebuilt, int queue) {
        announceHook();
        markCompile();
        frameRebuildNanos += nanos;
        compileNanos += nanos;
        if (nanos > maxCompileNanos) {
            maxCompileNanos = nanos;
        }
        rebuilds += rebuilt;
        queueSize = queue;
    }

    public static void rebuildBegin(ChunkBuilder builder) {
        if (FastChunkWorkers.isWorkerThread()) {
            return;
        }
        if (rbDepth == 0 && FastChunkWorkers.isUploading()) {
            cacheSX = 0;
            cacheSY = 0;
            cacheSZ = 0;
            cacheView = null;
            rbStartNanos = System.nanoTime();
            rbUpdatesBefore = ChunkBuilder.chunkUpdates;
        } else if (rbDepth == 0) {
            cacheX0 = builder.x - 1;
            cacheY0 = builder.y - 1;
            cacheZ0 = builder.z - 1;
            cacheSX = builder.sizeX + 2;
            cacheSY = builder.sizeY + 2;
            cacheSZ = builder.sizeZ + 2;
            int needed = cacheSX * cacheSY * cacheSZ;
            if (needed < 0 || needed > 1000000) {
                cacheSX = 0;
                cacheSY = 0;
                cacheSZ = 0;
                needed = 0;
            }
            if (cacheData.length < needed) {
                cacheData = new byte[needed];
            } else {
                Arrays.fill(cacheData, 0, needed, (byte) 0);
            }
            cacheView = null;
            rbStartNanos = System.nanoTime();
            rbUpdatesBefore = ChunkBuilder.chunkUpdates;
        }
        rbDepth++;
    }

    public static boolean cullEnclosedActive() {
        return (rbDepth > 0 || FastChunkWorkers.isWorkerThread() || FastChunkWorkers.isVerifying())
                && mode != MODE_OFF && cullEnabled;
    }

    public static void countSkipped() {
        if (FastChunksConfig.debug) {
            skippedBlocks.incrementAndGet();
        }
    }

    private static boolean boundsSafe(Block block) {
        int id = block.id;
        if (id <= 0 || id >= 256 || !BOUNDS_SAFE[id]) {
            return false;
        }
        byte state = boundsState[id];
        if (state == 0) {
            boolean ok = Block.BLOCKS[id] == block && block.getClass().getName().startsWith("net.minecraft.");
            state = ok ? (byte) 1 : (byte) 2;
            boundsState[id] = state;
        }
        return state == 1;
    }

    public static boolean needsBoundsLock(Block block) {
        if (block == null || boundsSafe(block)) {
            return false;
        }
        return !vanillaSolid(block.id) || block.getRenderType() != 0;
    }

    public static boolean isEnclosed(Block block, BlockView view, int x, int y, int z) {
        if (!vanillaSolid(block.id) || Block.BLOCKS[block.id] != block) {
            return false;
        }
        FastChunkWorkers.WorkerContext ctx = FastChunkWorkers.getContext();
        if (ctx != null) {
            return opaqueNeighborWorker(ctx, view, x - 1, y, z)
                    && opaqueNeighborWorker(ctx, view, x + 1, y, z)
                    && opaqueNeighborWorker(ctx, view, x, y - 1, z)
                    && opaqueNeighborWorker(ctx, view, x, y + 1, z)
                    && opaqueNeighborWorker(ctx, view, x, y, z - 1)
                    && opaqueNeighborWorker(ctx, view, x, y, z + 1);
        }
        if (FastChunkWorkers.isVerifying()) {
            return computeOpaque(view, x - 1, y, z)
                    && computeOpaque(view, x + 1, y, z)
                    && computeOpaque(view, x, y - 1, z)
                    && computeOpaque(view, x, y + 1, z)
                    && computeOpaque(view, x, y, z - 1)
                    && computeOpaque(view, x, y, z + 1);
        }
        if (cacheView == null) {
            cacheView = view;
        }
        return opaqueNeighborMain(view, x - 1, y, z)
                && opaqueNeighborMain(view, x + 1, y, z)
                && opaqueNeighborMain(view, x, y - 1, z)
                && opaqueNeighborMain(view, x, y + 1, z)
                && opaqueNeighborMain(view, x, y, z - 1)
                && opaqueNeighborMain(view, x, y, z + 1);
    }

    private static boolean opaqueNeighborWorker(FastChunkWorkers.WorkerContext ctx, BlockView view, int x, int y, int z) {
        int dx = x - ctx.cacheX0;
        int dy = y - ctx.cacheY0;
        int dz = z - ctx.cacheZ0;
        if (dx >= 0 && dy >= 0 && dz >= 0 && dx < ctx.cacheSX && dy < ctx.cacheSY && dz < ctx.cacheSZ) {
            int index = (dy * ctx.cacheSZ + dz) * ctx.cacheSX + dx;
            byte state = ctx.encloseCache[index];
            if (state == 0) {
                state = computeOpaque(view, x, y, z) ? (byte) 2 : (byte) 1;
                ctx.encloseCache[index] = state;
            }
            return state == 2;
        }
        return computeOpaque(view, x, y, z);
    }

    private static boolean opaqueNeighborMain(BlockView view, int x, int y, int z) {
        if (cacheView == view) {
            int dx = x - cacheX0;
            int dy = y - cacheY0;
            int dz = z - cacheZ0;
            if (dx >= 0 && dy >= 0 && dz >= 0 && dx < cacheSX && dy < cacheSY && dz < cacheSZ) {
                int index = (dy * cacheSZ + dz) * cacheSX + dx;
                byte state = cacheData[index];
                if (state == 0) {
                    state = computeOpaque(view, x, y, z) ? (byte) 2 : (byte) 1;
                    cacheData[index] = state;
                }
                return state == 2;
            }
        }
        return computeOpaque(view, x, y, z);
    }

    private static boolean computeOpaque(BlockView view, int x, int y, int z) {
        return vanillaSolid(view.getBlockId(x, y, z));
    }

    private static boolean vanillaSolid(int id) {
        if (id <= 0 || id >= 256 || !VANILLA_SOLID[id]) {
            return false;
        }
        byte state = solidState[id];
        if (state == 0) {
            Block block = Block.BLOCKS[id];
            boolean ok = block != null
                    && block.id == id
                    && block.getClass().getName().startsWith("net.minecraft.")
                    && block.isOpaque()
                    && block.isFullCube();
            state = ok ? (byte) 1 : (byte) 2;
            solidState[id] = state;
        }
        return state == 1;
    }

    public static void rebuildEnd() {
        if (FastChunkWorkers.isWorkerThread()) {
            return;
        }
        if (rbDepth <= 0) {
            rbDepth = 0;
            return;
        }
        if (--rbDepth != 0) {
            return;
        }
        cacheView = null;
        if (FastChunkWorkers.isUploading() || ChunkBuilder.chunkUpdates == rbUpdatesBefore) {
            return;
        }
        recordRebuildStats(System.nanoTime() - rbStartNanos);
    }

    public static void recordWorkerRebuild(long dt) {
        recordRebuildStats(dt);
    }

    private static void recordRebuildStats(long dt) {
        rbSumNanos += dt;
        if (dt > rbMaxNanos) {
            rbMaxNanos = dt;
        }
        if (dt < 200000L) {
            rbFast++;
        } else if (dt < 1000000L) {
            rbLight++;
        } else if (dt < 3000000L) {
            rbMedium++;
        } else {
            rbHeavy++;
        }
    }

    public static void renderBegin() {
        renderStartNanos = System.nanoTime();
    }

    public static void renderEnd() {
        long dt = System.nanoTime() - renderStartNanos;
        if (dt > maxRenderNanos) {
            maxRenderNanos = dt;
        }
    }

    public static void loadBegin(boolean fresh) {
        if (FastChunkWorkers.isWorkerThread()) {
            return;
        }
        if (loadDepth < MAX_LOAD_DEPTH) {
            loadStartNanos[loadDepth] = System.nanoTime();
            loadFresh[loadDepth] = fresh;
        }
        loadDepth++;
    }

    public static void loadEnd() {
        if (FastChunkWorkers.isWorkerThread()) {
            return;
        }
        if (loadDepth <= 0) {
            loadDepth = 0;
            return;
        }
        loadDepth--;
        if (loadDepth == 0 && loadFresh[0]) {
            long dt = System.nanoTime() - loadStartNanos[0];
            loads++;
            loadNanos += dt;
            if (dt > maxLoadNanos) {
                maxLoadNanos = dt;
            }
        }
    }

    private static void flush(long now) {
        long totalSkipped = skippedBlocks.getAndSet(0L);

        if (FastChunksConfig.debug) {
            double secs = (now - windowStartNanos) / 1.0E9;
            double fps = frames / secs;
            double compilePerFrameMs = frames > 0 ? compileNanos / 1.0E6 / frames : 0.0;

            int rbTotal = rbFast + rbLight + rbMedium + rbHeavy;
            double rbAvgMs = rbTotal > 0 ? rbSumNanos / 1.0E6 / rbTotal : 0.0;
            double skippedPerRebuild = rbTotal > 0 ? (double) totalSkipped / rbTotal : 0.0;
            long p99 = percentile99Nanos();

            String line = "FastChunks " + MODE_NAMES[mode]
                    + " | target " + FastChunksConfig.fpsName(FastChunksConfig.targetFps)
                    + " | threads " + (FastChunksConfig.multithreaded ? String.valueOf(FastChunkWorkers.workerLimit()) : "off")
                    + " | FPS " + Math.round(fps)
                    + " | frame max " + ms(maxFrameNanos) + "ms p99 " + ms(p99) + "ms"
                    + " | hitches>8/16/33/50ms " + hitch8 + "/" + hitch16 + "/" + hitch33 + "/" + hitch50
                    + " | rebuilt/s " + Math.round(rebuilds / secs)
                    + " | rebuild " + round1(compilePerFrameMs) + "ms/frame (max " + ms(maxCompileNanos) + "ms)"
                    + " | queue " + queueSize + " (in flight " + FastChunkWorkers.inFlightCount() + ")"
                    + " | new chunks " + loads + " (" + ms(loadNanos) + "ms total, max " + ms(maxLoadNanos) + "ms)"
                    + " | render max " + ms(maxRenderNanos) + "ms"
                    + " | budget avg " + ms(frames > 0 ? budgetSumNanos / frames : 0L) + "ms bias " + ms(frames > 0 ? biasSumNanos / frames : 0L) + "ms"
                    + " | rb<0.2ms " + rbFast + " rb<1ms " + rbLight + " rb<3ms " + rbMedium + " rb>=3ms " + rbHeavy
                    + " rb avg " + round2(rbAvgMs) + "ms rb max " + ms(rbMaxNanos) + "ms"
                    + " | skipped/rb " + round1(skippedPerRebuild) + " | skip " + (cullEnabled ? "on" : "off")
                    + " | dbg " + FastChunksDebug.levelName();

            try {
                Display.setTitle(line);
            } catch (RuntimeException ignored) {
            }

            appendToFile(line);
        }

        windowStartNanos = now;
        frames = 0;
        budgetSumNanos = 0L;
        biasSumNanos = 0L;
        maxFrameNanos = 0L;
        Arrays.fill(frameHist, 0);
        hitch8 = 0;
        hitch16 = 0;
        hitch33 = 0;
        hitch50 = 0;
        rebuilds = 0;
        compileNanos = 0L;
        maxCompileNanos = 0L;
        maxRenderNanos = 0L;
        loads = 0;
        loadNanos = 0L;
        maxLoadNanos = 0L;
        rbFast = 0;
        rbLight = 0;
        rbMedium = 0;
        rbHeavy = 0;
        rbSumNanos = 0L;
        rbMaxNanos = 0L;
    }

    private static void appendToFile(String line) {
        if (!FastChunksConfig.debug) {
            return;
        }
        LOG.write(TIME_FORMAT.format(new Date()) + " | " + line);
    }

    private static String ms(long nanos) {
        return round1(nanos / 1.0E6);
    }

    private static String round1(double value) {
        return String.valueOf(Math.round(value * 10.0) / 10.0);
    }

    private static String round2(double value) {
        return String.valueOf(Math.round(value * 100.0) / 100.0);
    }
}