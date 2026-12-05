package jockeyphilosopher.fast_chunks;

public final class FastChunksConfig {
    private FastChunksConfig() {
    }

    public static final int MAX_WORKERS = 4;
    public static final int AUTO_WORKER_LIMIT = 3;
    public static final int DEFAULT_TARGET_FPS = 200;
    public static final int MIN_TARGET_FPS = 30;
    public static final int MAX_TARGET_FPS = 1000;
    public static final int MIN_GENERATION_SHARE = 5;
    public static final int DEFAULT_GENERATION_SHARE = 50;
    public static final int MAX_GENERATION_RATE = 500;
    public static final int DEFAULT_GENERATION_RATE = 0;
    public static final int[] FPS_VALUES = {60, 120, 144, 165, 200, 240, 300};
    public static final int[] WORKER_VALUES = {0, 1, 2, 3, 4};

    public static volatile int targetFps = DEFAULT_TARGET_FPS;
    public static volatile int workerCount = 0;
    public static volatile int generationShare = DEFAULT_GENERATION_SHARE;
    public static volatile int generationRate = DEFAULT_GENERATION_RATE;
    public static volatile boolean multithreaded = true;
    public static volatile boolean debug = false;

    public static void refresh() {
        targetFps = sanitizeFps(Config.config.targetFps);
        workerCount = sanitizeWorkers(Config.config.workerThreads);
        generationShare = sanitizeShare(Config.config.generationShare);
        generationRate = sanitizeRate(Config.config.generationRate);
        multithreaded = Config.config.multithreaded == null || Config.config.multithreaded;
        debug = Config.config.debug != null && Config.config.debug;
    }

    private static int sanitizeFps(Integer value) {
        if (value == null || value <= 0) {
            return DEFAULT_TARGET_FPS;
        }
        return Math.max(MIN_TARGET_FPS, Math.min(MAX_TARGET_FPS, value));
    }

    private static int sanitizeWorkers(Integer value) {
        if (value == null || value <= 0) {
            return 0;
        }
        return Math.min(MAX_WORKERS, value);
    }

    private static int sanitizeShare(Integer value) {
        if (value == null) {
            return DEFAULT_GENERATION_SHARE;
        }
        return Math.max(MIN_GENERATION_SHARE, Math.min(100, value));
    }

    private static int sanitizeRate(Integer value) {
        if (value == null) {
            return DEFAULT_GENERATION_RATE;
        }
        if (value <= 0) {
            return 0;
        }
        return Math.min(MAX_GENERATION_RATE, value);
    }

    public static int budgetFps() {
        return targetFps;
    }

    public static int resolveWorkerCount() {
        int configured = workerCount;
        if (configured > 0) {
            return Math.min(configured, MAX_WORKERS);
        }
        return Math.max(1, Math.min(AUTO_WORKER_LIMIT, Runtime.getRuntime().availableProcessors() - 2));
    }

    public static int cycleTargetFps() {
        int next = next(FPS_VALUES, targetFps);
        Config.config.targetFps = next;
        targetFps = next;
        return next;
    }

    public static int cycleWorkerCount() {
        int next = next(WORKER_VALUES, workerCount);
        Config.config.workerThreads = next;
        workerCount = next;
        return next;
    }

    public static String fpsName(int fps) {
        return String.valueOf(fps);
    }

    public static String workersName(int count) {
        return count > 0 ? String.valueOf(count) : "auto(" + resolveWorkerCount() + ")";
    }

    private static int next(int[] values, int current) {
        int index = -1;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == current) {
                index = i;
                break;
            }
        }
        return values[(index + 1) % values.length];
    }
}