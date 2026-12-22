package jockeyphilosopher.fast_chunks;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import jockeyphilosopher.fast_chunks.mixin.TessellatorAccessor;
import net.minecraft.block.Block;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.block.BlockRenderManager;
import net.minecraft.client.render.chunk.ChunkBuilder;
import net.minecraft.world.BlockView;
import net.minecraft.world.World;
import net.minecraft.world.WorldRegion;
import net.minecraft.world.biome.source.BiomeSource;
import net.minecraft.world.chunk.Chunk;

public final class FastChunkWorkers {
    private FastChunkWorkers() {
    }

    public interface ChunkStampAccess {
        int fastChunks$getDirtyStamp();
        void fastChunks$incrementDirtyStamp();
        int fastChunks$getBuiltDark();
        void fastChunks$setBuiltDark(int version);
    }

    private static final class ResizableSemaphore extends Semaphore {
        private static final long serialVersionUID = 1L;

        ResizableSemaphore(int permits) {
            super(permits, true);
        }

        void shrink(int count) {
            reducePermits(count);
        }
    }

    public static final Object BIOME_COLOR_LOCK = new Object();

    private static final int WORKER_COUNT = FastChunksConfig.MAX_WORKERS;
    private static final long SLOW_UPLOAD_NANOS = 8000000L;
    private static final int WORKER_INITIAL_WORDS = 262144;
    private static final int WORKER_SHRINK_WORDS = 1 << 20;
    private static volatile int workerWordLimit = 2097152;
    private static final WorkerContext[] CONTEXTS = new WorkerContext[WORKER_COUNT + 1];
    private static final AtomicBoolean ERROR_LOGGED = new AtomicBoolean();
    private static final AtomicInteger THREAD_ID = new AtomicInteger(0);
    private static final AtomicInteger SLOW_UPLOAD_LOGS = new AtomicInteger();

    private static final AtomicInteger CATCHUP_PENDING = new AtomicInteger();
    private static final AtomicInteger CATCHUP_TOTAL = new AtomicInteger();

    private static int normalLimit() {
        int n = FastChunksConfig.resolveWorkerCount();
        return n >= 2 ? n - 1 : n;
    }

    public static boolean catchUpAvailable() {
        return FastChunksConfig.resolveWorkerCount() >= 2;
    }

    public static int catchUpPending() {
        return CATCHUP_PENDING.get();
    }

    public static int catchUpTotal() {
        return CATCHUP_TOTAL.get();
    }

    private static int appliedLimit = normalLimit();
    private static final ResizableSemaphore LIMIT = new ResizableSemaphore(appliedLimit);

    private static final ConcurrentHashMap<ChunkBuilder, Integer> IN_FLIGHT = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<CompiledChunk> READY_QUEUE = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<ChunkBuilder> FAILED_QUEUE = new ConcurrentLinkedQueue<>();
    private static final ConcurrentHashMap<ChunkBuilder, Integer> FAILED_STAMPS = new ConcurrentHashMap<>();

    private static boolean contextsInitialized;
    private static WeakReference<World> lastWorld = new WeakReference<>(null);
    private static CompiledChunk activeUpload;
    private static Block mainLightBlock;
    private static int mainLightValue;

    private static void releaseLayers(CompiledChunk c) {
        for (LayerData ld : c.layers) {
            FastChunkBufferPool.release(ld.rawBuffer);
            ld.rawBuffer = null;
        }
    }

    public static final class WorkerContext {
        public final Tessellator tessellator;
        public final Object bakedModelRenderer;
        public final Random random = new Random();
        public BiomeSource biomeSource;
        public WeakReference<World> biomeWorld = new WeakReference<>(null);
        public byte[] encloseCache = new byte[20 * 20 * 20];
        public int cacheX0, cacheY0, cacheZ0, cacheSX, cacheSY, cacheSZ;
        public Block lightBlock;
        public int lightValue;
        public boolean skyUsed;

        WorkerContext(Tessellator tessellator, Object bakedModelRenderer) {
            this.tessellator = tessellator;
            this.bakedModelRenderer = bakedModelRenderer;
        }
    }

    public static final class LayerData {
        public int[] rawBuffer;
        public int bufferPosition;
        public int vertexCount;
        public int addedVertexCount;
        public boolean hasTexture;
        public boolean hasColor;
        public boolean hasNormals;
        public boolean renderedAnything;
        public boolean started;
        public boolean uploaded;
    }

    public static final class CompiledChunk {
        public final ChunkBuilder chunk;
        public final WorldRegion region;
        public final int x, y, z;
        public final int sizeX, sizeY, sizeZ;
        public final int renderX, renderY, renderZ;
        public final int stamp;
        public final boolean verify;
        public final LayerData[] layers = {new LayerData(), new LayerData()};
        public long buildNanos;
        public boolean skyUsed;

        public CompiledChunk(ChunkBuilder chunk, WorldRegion region, int stamp, boolean verify) {
            this.chunk = chunk;
            this.region = region;
            this.x = chunk.x;
            this.y = chunk.y;
            this.z = chunk.z;
            this.sizeX = chunk.sizeX;
            this.sizeY = chunk.sizeY;
            this.sizeZ = chunk.sizeZ;
            this.renderX = chunk.renderX;
            this.renderY = chunk.renderY;
            this.renderZ = chunk.renderZ;
            this.stamp = stamp;
            this.verify = verify;
        }
    }

    private static final class WorkerThread extends Thread {
        final int index;

        WorkerThread(Runnable task, int index) {
            super(task, "FastChunks-Worker-" + index);
            this.index = index;
        }
    }

    private static WorkerContext currentContext() {
        Thread t = Thread.currentThread();
        return t instanceof WorkerThread ? CONTEXTS[((WorkerThread) t).index] : null;
    }

    public static int workerWordLimit() {
        return workerWordLimit;
    }

    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(WORKER_COUNT, r -> {
        Thread current = Thread.currentThread();
        final int idx;
        if (current instanceof WorkerThread && ((WorkerThread) current).index < WORKER_COUNT) {
            idx = ((WorkerThread) current).index;
        } else {
            idx = THREAD_ID.getAndIncrement() % WORKER_COUNT;
        }
        Thread t = new WorkerThread(r, idx);
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });

    private static final ExecutorService CATCHUP_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new WorkerThread(r, WORKER_COUNT);
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });

    public static int workerLimit() {
        return appliedLimit;
    }

    public static void syncWorkerLimit() {
        int desired = normalLimit();
        if (desired == appliedLimit) {
            return;
        }
        if (desired > appliedLimit) {
            LIMIT.release(desired - appliedLimit);
        } else {
            LIMIT.shrink(appliedLimit - desired);
        }
        appliedLimit = desired;
    }

    private static void ensureContextsOnMainThread() {
        if (!contextsInitialized) {
            contextsInitialized = true;
            FastChunkCompat.init();
            workerWordLimit = Math.max(WORKER_INITIAL_WORDS, ((TessellatorAccessor) Tessellator.INSTANCE).fastChunks$getBufferSize());
            for (int i = 0; i <= WORKER_COUNT; i++) {
                Tessellator tess = TessellatorAccessor.fastChunks$create(WORKER_INITIAL_WORDS);
                CONTEXTS[i] = new WorkerContext(tess, FastChunkCompat.createModelRenderer(tess));
            }
        }
    }

    static void resetTessellator(Tessellator tess) {
        TessellatorAccessor acc = (TessellatorAccessor) tess;
        acc.fastChunks$setDrawing(false);
        acc.fastChunks$setVertexCount(0);
        acc.fastChunks$setBufferPosition(0);
        acc.fastChunks$setAddedVertexCount(0);
        tess.setOffset(0.0, 0.0, 0.0);
        if (tess != Tessellator.INSTANCE && acc.fastChunks$getBufferSize() > WORKER_SHRINK_WORDS) {
            acc.fastChunks$setBuffer(new int[WORKER_INITIAL_WORDS]);
            acc.fastChunks$setBufferSize(WORKER_INITIAL_WORDS);
        }
        FastChunkCompat.stopTerrain(tess);
    }

    public static void setThreadBlockLight(BlockView view, Block block, int x, int y, int z) {
        int light = FastChunkCompat.computeBlockLight(view, block, x, y, z);
        WorkerContext ctx = currentContext();
        if (ctx != null) {
            ctx.lightBlock = block;
            ctx.lightValue = light;
        } else {
            mainLightBlock = block;
            mainLightValue = light;
        }
    }

    public static void clearThreadBlockLight() {
        WorkerContext ctx = currentContext();
        if (ctx != null) {
            ctx.lightBlock = null;
        } else {
            mainLightBlock = null;
        }
    }

    public static int getThreadBlockLight(Block block) {
        WorkerContext ctx = currentContext();
        if (ctx != null) {
            if (ctx.lightBlock == block && block != null) {
                return ctx.lightValue;
            }
            return -1;
        }
        if (mainLightBlock == block && block != null) {
            return mainLightValue;
        }
        return -1;
    }

    public static boolean isWorkerThread() {
        return Thread.currentThread() instanceof WorkerThread;
    }

    public static WorkerContext getContext() {
        return currentContext();
    }

    public static Tessellator getActiveTessellator() {
        WorkerContext ctx = currentContext();
        return ctx != null ? ctx.tessellator : Tessellator.INSTANCE;
    }

    public static BiomeSource getWorkerBiomeSource(World world) {
        WorkerContext ctx = currentContext();
        BiomeSource shared = world.method_1781();
        if (ctx == null || shared == null || shared.getClass() != BiomeSource.class) {
            return shared;
        }
        BiomeSource own = ctx.biomeSource;
        if (own == null || ctx.biomeWorld.get() != world) {
            own = new BiomeSource(world);
            ctx.biomeSource = own;
            ctx.biomeWorld = new WeakReference<>(world);
        }
        return own;
    }

    public static boolean isPending(ChunkBuilder chunk) {
        return IN_FLIGHT.containsKey(chunk);
    }

    public static int inFlightCount() {
        return IN_FLIGHT.size();
    }

    public static int readyQueueCount() {
        return READY_QUEUE.size();
    }

    public static int failedStampsCount() {
        return FAILED_STAMPS.size();
    }

    public static boolean hasReadyChunks() {
        return !READY_QUEUE.isEmpty();
    }

    public static boolean isUploading() {
        return activeUpload != null && !isWorkerThread();
    }

    public static boolean injectPrebuiltLayer(int layer) {
        if (isWorkerThread()) {
            return false;
        }
        if (activeUpload == null || layer < 0 || layer >= 2) {
            return false;
        }
        LayerData ld = activeUpload.layers[layer];
        if (!ld.renderedAnything || ld.bufferPosition == 0) {
            return false;
        }
        if (ld.uploaded) {
            return true;
        }
        TessellatorAccessor tessAcc = (TessellatorAccessor) Tessellator.INSTANCE;
        int[] mainBuf = tessAcc.fastChunks$getBuffer();
        if (mainBuf.length < ld.bufferPosition) {
            return false;
        }
        ld.uploaded = true;
        System.arraycopy(ld.rawBuffer, 0, mainBuf, 0, ld.bufferPosition);
        tessAcc.fastChunks$setBufferPosition(ld.bufferPosition);
        tessAcc.fastChunks$setVertexCount(ld.vertexCount);
        tessAcc.fastChunks$setAddedVertexCount(ld.addedVertexCount);
        tessAcc.fastChunks$setHasTexture(ld.hasTexture);
        tessAcc.fastChunks$setHasColor(ld.hasColor);
        tessAcc.fastChunks$setHasNormals(ld.hasNormals);
        return true;
    }

    public static boolean submitRebuild(ChunkBuilder chunk) {
        return submitRebuild(chunk, false);
    }

    public static boolean submitRebuild(ChunkBuilder chunk, final boolean catchUp) {
        if (chunk.world == null || !chunk.dirty) {
            return false;
        }
        if (lastWorld.get() != chunk.world) {
            lastWorld = new WeakReference<>(chunk.world);
            FAILED_STAMPS.clear();
        }

        final int x0 = chunk.x;
        final int y0 = chunk.y;
        final int z0 = chunk.z;
        final int x1 = x0 + chunk.sizeX;
        final int y1 = y0 + chunk.sizeY;
        final int z1 = z0 + chunk.sizeZ;

        int minCX = (x0 - 1) >> 4;
        int minCZ = (z0 - 1) >> 4;
        int maxCX = (x1 + 1) >> 4;
        int maxCZ = (z1 + 1) >> 4;
        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                Chunk wc = chunk.world.getChunk(cx, cz);
                if (wc == null || wc.isEmpty()) {
                    FastChunksDebug.onSubmitEmpty();
                    return false;
                }
            }
        }

        Integer failedStamp = FAILED_STAMPS.get(chunk);
        if (failedStamp != null) {
            if (failedStamp == ((ChunkStampAccess) chunk).fastChunks$getDirtyStamp()) {
                FastChunksDebug.onSubmitFailedSkip();
                return false;
            }
            FAILED_STAMPS.remove(chunk);
        }

        ensureContextsOnMainThread();
        final int stamp = ((ChunkStampAccess) chunk).fastChunks$getDirtyStamp();
        if (IN_FLIGHT.putIfAbsent(chunk, stamp) != null) {
            FastChunksDebug.onSubmitBusy();
            return false;
        }

        final int renderX = chunk.renderX;
        final int renderY = chunk.renderY;
        final int renderZ = chunk.renderZ;

        final WorldRegion region;
        try {
            region = new WorldRegion(chunk.world, x0 - 1, y0 - 1, z0 - 1, x1 + 1, y1 + 1, z1 + 1);
        } catch (RuntimeException e) {
            IN_FLIGHT.remove(chunk);
            throw e;
        }

        final boolean verifyThis = FastChunksDebug.shouldVerifyChunk();
        chunk.dirty = false;
        ((ChunkStampAccess) chunk).fastChunks$setBuiltDark(FastChunksState.darkVersion);
        final boolean dedicated = catchUp || (CATCHUP_PENDING.get() == 0 && LIMIT.availablePermits() <= 0 && catchUpAvailable());
        if (dedicated) {
            CATCHUP_PENDING.incrementAndGet();
            if (catchUp) {
                CATCHUP_TOTAL.incrementAndGet();
            }
        }
        FastChunksDebug.onSubmit();

        (dedicated ? CATCHUP_EXECUTOR : EXECUTOR).execute(() -> {
            if (!dedicated) {
                LIMIT.acquireUninterruptibly();
            }
            long start = System.nanoTime();
            boolean queued = false;
            boolean failed = false;
            WorkerContext ctx = currentContext();
            try {
                if (chunk.dirty || chunk.x != x0 || chunk.y != y0 || chunk.z != z0 || chunk.world == null) {
                    return;
                }
                int curStamp = ((ChunkStampAccess) chunk).fastChunks$getDirtyStamp();
                if (curStamp != stamp) {
                    FastChunksDebug.onWorkerStale(x0, y0, z0, stamp, curStamp, chunk.dirty);
                    return;
                }

                ctx.lightBlock = null;
                initWorkerEncloseCache(ctx, x0, y0, z0, chunk.sizeX, chunk.sizeY, chunk.sizeZ);

                CompiledChunk result = new CompiledChunk(chunk, verifyThis ? region : null, stamp, verifyThis);
                ctx.skyUsed = false;
                BlockRenderManager renderManager = new BlockRenderManager(region);
                Tessellator tess = ctx.tessellator;

                for (int layer = 0; layer < 2; layer++) {
                    LayerData ld = result.layers[layer];
                    boolean hasNextLayer = FastChunkMesher.buildLayer(tess, renderManager, region, result, layer, ld);
                    if (ld.renderedAnything) {
                        ld.rawBuffer = FastChunkBufferPool.copy(((TessellatorAccessor) tess).fastChunks$getBuffer(), ld.bufferPosition);
                    }
                    if (ld.started) {
                        resetTessellator(tess);
                    }
                    if (!hasNextLayer) {
                        break;
                    }
                }

                result.skyUsed = ctx.skyUsed;

                curStamp = ((ChunkStampAccess) chunk).fastChunks$getDirtyStamp();
                if (curStamp == stamp) {
                    result.buildNanos = System.nanoTime() - start;
                    READY_QUEUE.offer(result);
                    queued = true;
                    FastChunksDebug.onWorkerDone();
                } else {
                    releaseLayers(result);
                    FastChunksDebug.onWorkerStale(x0, y0, z0, stamp, curStamp, chunk.dirty);
                }
            } catch (Throwable t) {
                failed = true;
                if (ctx != null) {
                    resetTessellator(ctx.tessellator);
                }
                FAILED_QUEUE.add(chunk);
                FastChunksDebug.onWorkerFail(x0, y0, z0, t);
                if (ERROR_LOGGED.compareAndSet(false, true)) {
                    t.printStackTrace();
                }
            } finally {
                if (dedicated) {
                    CATCHUP_PENDING.decrementAndGet();
                } else {
                    LIMIT.release();
                }
                if (ctx != null) {
                    ctx.lightBlock = null;
                }
                if (!queued && !failed) {
                    IN_FLIGHT.remove(chunk, stamp);
                }
            }
        });

        return true;
    }

    private static void initWorkerEncloseCache(WorkerContext ctx, int x, int y, int z, int sx, int sy, int sz) {
        ctx.cacheX0 = x - 1;
        ctx.cacheY0 = y - 1;
        ctx.cacheZ0 = z - 1;
        ctx.cacheSX = sx + 2;
        ctx.cacheSY = sy + 2;
        ctx.cacheSZ = sz + 2;
        int needed = ctx.cacheSX * ctx.cacheSY * ctx.cacheSZ;
        if (ctx.encloseCache.length < needed) {
            ctx.encloseCache = new byte[needed];
        } else {
            Arrays.fill(ctx.encloseCache, 0, needed, (byte) 0);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static void invalidateInFlight(List dirtyChunks) {
        for (ChunkBuilder chunk : IN_FLIGHT.keySet()) {
            if (!chunk.dirty) {
                chunk.invalidate();
                if (!dirtyChunks.contains(chunk)) {
                    dirtyChunks.add(chunk);
                }
            }
        }
    }

    public static void abandonAll() {
        for (ChunkBuilder chunk : IN_FLIGHT.keySet()) {
            ((ChunkStampAccess) chunk).fastChunks$incrementDirtyStamp();
            chunk.dirty = true;
        }
        IN_FLIGHT.clear();
        CompiledChunk compiled;
        while ((compiled = READY_QUEUE.poll()) != null) {
            ((ChunkStampAccess) compiled.chunk).fastChunks$incrementDirtyStamp();
            compiled.chunk.dirty = true;
            releaseLayers(compiled);
        }
        ChunkBuilder failed;
        while ((failed = FAILED_QUEUE.poll()) != null) {
            failed.dirty = true;
        }
    }

    public static void clearWorldState() {
        abandonAll();
        FAILED_STAMPS.clear();
        lastWorld = new WeakReference<>(null);
        mainLightBlock = null;
        for (WorkerContext ctx : CONTEXTS) {
            if (ctx != null) {
                ctx.biomeSource = null;
                ctx.biomeWorld = new WeakReference<>(null);
            }
        }
        FastChunkBufferPool.clear();
    }

    public static int uploadReadyChunks(long deadlineNanos) {
        int uploaded = 0;
        ChunkBuilder failedChunk;
        while ((failedChunk = FAILED_QUEUE.poll()) != null) {
            IN_FLIGHT.remove(failedChunk);
            failedChunk.dirty = true;
            FAILED_STAMPS.put(failedChunk, ((ChunkStampAccess) failedChunk).fastChunks$getDirtyStamp());
        }
        CompiledChunk compiled;
        while ((compiled = READY_QUEUE.poll()) != null) {
            ChunkBuilder chunk = compiled.chunk;
            IN_FLIGHT.remove(chunk, compiled.stamp);

            if (chunk.world == null || chunk.dirty || chunk.x != compiled.x || chunk.y != compiled.y || chunk.z != compiled.z) {
                FastChunksDebug.onUploadSkipDirty(compiled.x, compiled.y, compiled.z, chunk.dirty);
                releaseLayers(compiled);
                continue;
            }
            int curStamp = ((ChunkStampAccess) chunk).fastChunks$getDirtyStamp();
            if (curStamp != compiled.stamp) {
                FastChunksDebug.onUploadSkipStamp(compiled.x, compiled.y, compiled.z, compiled.stamp, curStamp);
                releaseLayers(compiled);
                continue;
            }

            chunk.dirty = true;
            activeUpload = compiled;
            long rebuildStart = System.nanoTime();
            try {
                chunk.rebuild();
            } finally {
                activeUpload = null;
            }
            long rebuildNanos = System.nanoTime() - rebuildStart;
            if (rebuildNanos >= SLOW_UPLOAD_NANOS && FastChunksDebug.isEnabled() && SLOW_UPLOAD_LOGS.incrementAndGet() <= 40) {
                FastChunksDebug.log("SLOW_UPLOAD chunk=(" + compiled.x + "," + compiled.y + "," + compiled.z + ")"
                        + " ms=" + Math.round(rebuildNanos / 1.0E5) / 10.0
                        + " verts=" + compiled.layers[0].vertexCount + "/" + compiled.layers[1].vertexCount
                        + " words=" + compiled.layers[0].bufferPosition + "/" + compiled.layers[1].bufferPosition
                        + " buildMs=" + Math.round(compiled.buildNanos / 1.0E5) / 10.0);
            }
            chunk.hasSkyLight = compiled.skyUsed;
            FastChunksState.recordWorkerRebuild(compiled.buildNanos);
            if (((ChunkStampAccess) chunk).fastChunks$getDirtyStamp() == compiled.stamp) {
                chunk.dirty = false;
            }
            FastChunksDebug.onUpload();
            if (compiled.verify && FastChunksDebug.isVerify()) {
                FastChunkMesher.verify(compiled);
                mainLightBlock = null;
            }
            releaseLayers(compiled);
            uploaded++;

            if (System.nanoTime() >= deadlineNanos) {
                break;
            }
        }
        return uploaded;
    }
}