package jockeyphilosopher.fast_chunks;

import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

final class FastChunkBufferPool {
    private FastChunkBufferPool() {
    }

    private static final int MIN_SHIFT = 10;
    private static final int MAX_SHIFT = 26;
    private static final long MAX_BYTES = 32L * 1024L * 1024L;
    private static final ConcurrentLinkedQueue<int[]>[] POOL = createPool();
    private static final AtomicLong BYTES = new AtomicLong();

    @SuppressWarnings("unchecked")
    private static ConcurrentLinkedQueue<int[]>[] createPool() {
        ConcurrentLinkedQueue<int[]>[] pool = new ConcurrentLinkedQueue[MAX_SHIFT + 1];
        for (int i = 0; i < pool.length; i++) {
            pool[i] = new ConcurrentLinkedQueue<>();
        }
        return pool;
    }

    static int[] copy(int[] src, int length) {
        int shift = Math.max(MIN_SHIFT, 32 - Integer.numberOfLeadingZeros(length - 1));
        if (shift > MAX_SHIFT) {
            return Arrays.copyOf(src, length);
        }
        int[] buf = POOL[shift].poll();
        if (buf != null) {
            BYTES.addAndGet(-(long) buf.length * 4L);
        } else {
            buf = new int[1 << shift];
        }
        System.arraycopy(src, 0, buf, 0, length);
        return buf;
    }

    static void release(int[] buf) {
        if (buf == null) {
            return;
        }
        int len = buf.length;
        if (len < (1 << MIN_SHIFT) || Integer.bitCount(len) != 1) {
            return;
        }
        int shift = Integer.numberOfTrailingZeros(len);
        long bytes = (long) len * 4L;
        if (shift > MAX_SHIFT || BYTES.get() + bytes > MAX_BYTES) {
            return;
        }
        BYTES.addAndGet(bytes);
        POOL[shift].offer(buf);
    }

    static void clear() {
        for (ConcurrentLinkedQueue<int[]> queue : POOL) {
            queue.clear();
        }
        BYTES.set(0L);
    }
}