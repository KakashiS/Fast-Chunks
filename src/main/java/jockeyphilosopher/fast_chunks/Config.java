package jockeyphilosopher.fast_chunks;

import net.glasslauncher.mods.gcapi3.api.*;

public class Config {

    @ConfigRoot(value = "config", visibleName = "Fast Chunks")
    public static ConfigFields config = new ConfigFields();

    public static class ConfigFields {

        @ConfigEntry(name = "Multithreaded Building", description = "Builds chunk meshes on background threads. Turn off to build them on the main thread only (safe mode).")
        public Boolean multithreaded = true;

        @ConfigEntry(name = "Worker Threads", description = "Chunk building threads. 0 = auto, 1-4 = fixed count.", minValue = 0, maxValue = 4)
        public Integer workerThreads = 0;

        @ConfigEntry(name = "Target FPS", description = "Frame rate the mod aims for while it builds chunks and generates new terrain (30-1000). Lower values load the world faster but less smoothly, higher values are smoother but load slower. This is not an FPS cap.", minValue = 0, maxValue = 1000)
        public Integer targetFps = 200;

        @ConfigEntry(name = "World Generation Share", description = "Maximum percent of frame time that new chunks may take while the world fills in. 100 = no limit.", minValue = 5, maxValue = 100)
        public Integer generationShare = 50;

        @ConfigEntry(name = "World Generation Rate", description = "Optional limit of new chunks per second while the world fills in. 0 = no limit.", minValue = 0, maxValue = 500)
        public Integer generationRate = 0;

        @ConfigEntry(name = "Debug Mode", description = "Enables debug hotkeys, the statistics file and window title statistics, and diagnostic logs.", comment = "Developer option. Enables debug hotkeys, the statistics file (fast_chunks_stats.txt), the debug log (fast_chunks_debug.log) and window title statistics. Hidden from the in-game config screen.", hidden = true)
        public Boolean debug = false;
    }
}