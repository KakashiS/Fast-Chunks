package jockeyphilosopher.fast_chunks;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.render.chunk.ChunkBuilder;
import net.minecraft.entity.LivingEntity;
import net.minecraft.world.World;

public final class FastChunkScheduler {
    private FastChunkScheduler() {
    }

    private static final float NEAR_BOUNDS_DIST_SQ = 64.0F;
    private static final int MAX_FAR_PER_CALL = 64;
    private static final int MAX_IN_FLIGHT = 48;
    private static final double OUT_OF_VIEW_PENALTY = 1.0E9;
    private static final long SPIKE_NANOS = 20000000L;
    private static final int NEAR_GUARANTEED = 8;
    private static final int CATCHUP_PER_CALL = 4;
    private static final int CATCHUP_MAX_PENDING = 4;

    private static volatile int workerMode;
    private static WeakReference<World> lastWorld = new WeakReference<>(null);

    public static int cycleWorkerMode() {
        workerMode = (workerMode + 1) % 3;
        return workerMode;
    }

    private static final ChunkBuilder[] farChunks = new ChunkBuilder[MAX_FAR_PER_CALL];
    private static final double[] farKeys = new double[MAX_FAR_PER_CALL];
    private static final ChunkBuilder[] catChunks = new ChunkBuilder[CATCHUP_PER_CALL];
    private static final double[] catKeys = new double[CATCHUP_PER_CALL];
    private static ChunkBuilder[] nearChunks = new ChunkBuilder[128];
    private static double[] nearKeys = new double[128];

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static boolean compile(List dirtyChunks, LivingEntity camera, boolean force, long budgetNanos) {
        long start = System.nanoTime();
        long deadline = start + budgetNanos;
        int mode = FastChunksConfig.multithreaded ? workerMode : 2;

        World world = camera != null ? camera.world : null;
        if (world != null && world != lastWorld.get()) {
            lastWorld = new WeakReference<>(world);
            FastChunksState.onWorldChange();
        }

        FastChunkGovernor.tick();
        FastChunkWorkers.syncWorkerLimit();
        if (camera != null) {
            FastChunkGovernor.drainLighting(camera.world, start + budgetNanos * 2L / 5L);
        }
        FastChunkWorkers.uploadReadyChunks(deadline);
        long afterUpload1 = System.nanoTime();

        int size = dirtyChunks.size();
        if (size == 0 && FastChunkWorkers.inFlightCount() == 0 && !FastChunkWorkers.hasReadyChunks()) {
            return true;
        }

        int nearCount = 0;
        int farCount = 0;
        int catCount = 0;
        boolean catchUp = mode == 0 && FastChunkWorkers.catchUpAvailable();

        for (int i = 0; i < size; i++) {
            Object entry = dirtyChunks.get(i);
            if (entry == null) {
                continue;
            }
            ChunkBuilder chunk = (ChunkBuilder) entry;
            if (!chunk.dirty) {
                continue;
            }

            if (force) {
                if (chunk.inFrustum) {
                    nearCount = addNear(chunk, 0.0, nearCount);
                }
                continue;
            }

            float boundsDistSq = distSqToBounds(chunk, camera);
            if (boundsDistSq <= NEAR_BOUNDS_DIST_SQ) {
                nearCount = addNear(chunk, boundsDistSq, nearCount);
            } else if (!FastChunkWorkers.isPending(chunk)) {
                float distSq = chunk.squaredDistanceTo(camera);
                double key = distSq + (chunk.inFrustum ? 0.0 : OUT_OF_VIEW_PENALTY);
                farCount = addFar(chunk, key, farCount);
                if (catchUp) {
                    int lag = FastChunksState.darkVersion - ((FastChunkWorkers.ChunkStampAccess) chunk).fastChunks$getBuiltDark();
                    if (lag > 0) {
                        catCount = addCatchUp(chunk, lag * 1.0E9 - (chunk.inFrustum ? 0.0 : 0.9E9) - distSq, catCount);
                    }
                }
            }
        }
        long afterScan = System.nanoTime();

        int rebuiltNear = 0;
        for (int i = 0; i < nearCount; i++) {
            ChunkBuilder chunk = nearChunks[i];
            nearChunks[i] = null;
            if (!chunk.dirty) {
                continue;
            }
            boolean darkOnly = ((FastChunkWorkers.ChunkStampAccess) chunk).fastChunks$getBuiltDark() != FastChunksState.darkVersion;
            int guaranteed = darkOnly ? 1 : NEAR_GUARANTEED;
            if (!force && rebuiltNear >= guaranteed && System.nanoTime() >= deadline) {
                continue;
            }
            ((FastChunkWorkers.ChunkStampAccess) chunk).fastChunks$incrementDirtyStamp();
            ((FastChunkWorkers.ChunkStampAccess) chunk).fastChunks$setBuiltDark(FastChunksState.darkVersion);
            chunk.rebuild();
            chunk.dirty = false;
            rebuiltNear++;
            FastChunksDebug.onNearRebuild();
        }
        long afterNear = System.nanoTime();

        int slots = CATCHUP_MAX_PENDING - FastChunkWorkers.catchUpPending();
        for (int i = 0; i < catCount; i++) {
            ChunkBuilder chunk = catChunks[i];
            catChunks[i] = null;
            if (slots <= 0 || (i > 0 && System.nanoTime() >= deadline)) {
                continue;
            }
            if (!chunk.dirty || FastChunkWorkers.isPending(chunk) || !FastChunkGovernor.columnsLoaded(chunk)) {
                continue;
            }
            if (FastChunkWorkers.submitRebuild(chunk, true)) {
                slots--;
            }
        }

        int submitted = 0;
        int fallback = 0;
        int deferred = 0;
        for (int i = 0; i < farCount; i++) {
            ChunkBuilder chunk = farChunks[i];
            farChunks[i] = null;
            if (i > 0 && System.nanoTime() >= deadline) {
                deferred++;
                continue;
            }
            if (chunk.dirty && !FastChunkWorkers.isPending(chunk)) {
                if (!FastChunkGovernor.columnsLoaded(chunk)) {
                    if (System.nanoTime() >= deadline || !FastChunkGovernor.mayGenerate(chunk.world)) {
                        deferred++;
                        continue;
                    }
                    boolean generated = FastChunkGovernor.generateOne(chunk);
                    if (generated && !FastChunkGovernor.columnsLoaded(chunk)) {
                        continue;
                    }
                }
                if (mode == 2) {
                    if (System.nanoTime() < deadline) {
                        ((FastChunkWorkers.ChunkStampAccess) chunk).fastChunks$incrementDirtyStamp();
                        ((FastChunkWorkers.ChunkStampAccess) chunk).fastChunks$setBuiltDark(FastChunksState.darkVersion);
                        chunk.rebuild();
                        chunk.dirty = false;
                        fallback++;
                        FastChunksDebug.onFarFallback();
                    }
                } else if (FastChunkWorkers.inFlightCount() < (mode == 1 ? 1 : MAX_IN_FLIGHT)) {
                    if (FastChunkWorkers.submitRebuild(chunk)) {
                        submitted++;
                    } else if (System.nanoTime() < deadline) {
                        ((FastChunkWorkers.ChunkStampAccess) chunk).fastChunks$incrementDirtyStamp();
                        ((FastChunkWorkers.ChunkStampAccess) chunk).fastChunks$setBuiltDark(FastChunksState.darkVersion);
                        chunk.rebuild();
                        chunk.dirty = false;
                        fallback++;
                        FastChunksDebug.onFarFallback();
                    }
                }
            }
        }
        long afterFar = System.nanoTime();

        if (System.nanoTime() < deadline) {
            FastChunkWorkers.uploadReadyChunks(deadline);
        }
        long afterUpload2 = System.nanoTime();

        int newSize = dirtyChunks.size();
        int kept = 0;
        for (int i = 0; i < newSize; i++) {
            Object entry = dirtyChunks.get(i);
            if (entry != null && (((ChunkBuilder) entry).dirty || FastChunkWorkers.isPending((ChunkBuilder) entry))) {
                if (i != kept) {
                    dirtyChunks.set(kept, entry);
                }
                kept++;
            }
        }
        for (int i = newSize - 1; i >= kept; i--) {
            dirtyChunks.remove(i);
        }
        long end = System.nanoTime();

        if (end - start >= SPIKE_NANOS && FastChunksDebug.isEnabled()) {
            FastChunksDebug.log("COMPILE_SPIKE total=" + ms(end - start)
                    + " up1=" + ms(afterUpload1 - start)
                    + " scan=" + ms(afterScan - afterUpload1)
                    + " near=" + ms(afterNear - afterScan) + "(" + rebuiltNear + ")"
                    + " far=" + ms(afterFar - afterNear) + "(sub=" + submitted + ",fb=" + fallback + ",def=" + deferred + ")"
                    + " up2=" + ms(afterUpload2 - afterFar)
                    + " list=" + ms(end - afterUpload2)
                    + " dirty=" + size + " inFlight=" + FastChunkWorkers.inFlightCount()
                    + " ready=" + FastChunkWorkers.readyQueueCount()
                    + " lightQ=" + FastChunkGovernor.lastQueueSize() + (FastChunkGovernor.gateClosed() ? "(closed)" : ""));
        }

        return kept == 0 && FastChunkWorkers.inFlightCount() == 0 && !FastChunkWorkers.hasReadyChunks();
    }

    private static float distSqToBounds(ChunkBuilder c, LivingEntity cam) {
        double dx = cam.x < c.x ? c.x - cam.x : (cam.x > c.x + c.sizeX ? cam.x - (c.x + c.sizeX) : 0.0);
        double dy = cam.y < c.y ? c.y - cam.y : (cam.y > c.y + c.sizeY ? cam.y - (c.y + c.sizeY) : 0.0);
        double dz = cam.z < c.z ? c.z - cam.z : (cam.z > c.z + c.sizeZ ? cam.z - (c.z + c.sizeZ) : 0.0);
        return (float) (dx * dx + dy * dy + dz * dz);
    }

    private static String ms(long nanos) {
        return String.valueOf(Math.round(nanos / 1.0E5) / 10.0) + "ms";
    }

    private static int addNear(ChunkBuilder chunk, double key, int count) {
        if (count == nearChunks.length) {
            nearChunks = Arrays.copyOf(nearChunks, count * 2);
            nearKeys = Arrays.copyOf(nearKeys, count * 2);
        }
        int pos = count;
        while (pos > 0 && nearKeys[pos - 1] > key) {
            nearKeys[pos] = nearKeys[pos - 1];
            nearChunks[pos] = nearChunks[pos - 1];
            pos--;
        }
        nearKeys[pos] = key;
        nearChunks[pos] = chunk;
        return count + 1;
    }

    private static int addCatchUp(ChunkBuilder chunk, double key, int count) {
        int pos;
        if (count < CATCHUP_PER_CALL) {
            pos = count;
            count++;
        } else if (key > catKeys[CATCHUP_PER_CALL - 1]) {
            pos = CATCHUP_PER_CALL - 1;
        } else {
            return count;
        }
        while (pos > 0 && catKeys[pos - 1] < key) {
            catKeys[pos] = catKeys[pos - 1];
            catChunks[pos] = catChunks[pos - 1];
            pos--;
        }
        catKeys[pos] = key;
        catChunks[pos] = chunk;
        return count;
    }

    private static int addFar(ChunkBuilder chunk, double key, int count) {
        int pos;
        if (count < MAX_FAR_PER_CALL) {
            pos = count;
            count++;
        } else if (key < farKeys[MAX_FAR_PER_CALL - 1]) {
            pos = MAX_FAR_PER_CALL - 1;
        } else {
            return count;
        }
        while (pos > 0 && farKeys[pos - 1] > key) {
            farKeys[pos] = farKeys[pos - 1];
            farChunks[pos] = farChunks[pos - 1];
            pos--;
        }
        farKeys[pos] = key;
        farChunks[pos] = chunk;
        return count;
    }
}