package jockeyphilosopher.fast_chunks.mixin;

import jockeyphilosopher.fast_chunks.FastChunkWorkers;
import net.minecraft.world.LightType;
import net.minecraft.world.World;
import net.minecraft.world.WorldRegion;
import net.minecraft.world.biome.source.BiomeSource;
import net.minecraft.world.chunk.Chunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(WorldRegion.class)
public class WorldRegionMixin {

    @Shadow private int chunkX;
    @Shadow private int chunkZ;
    @Shadow private Chunk[][] chunks;
    @Shadow private World world;

    @Inject(method = "method_1781", at = @At("HEAD"), cancellable = true)
    private void fastChunks$workerBiomeSource(CallbackInfoReturnable<BiomeSource> cir) {
        if (FastChunkWorkers.isWorkerThread()) {
            cir.setReturnValue(FastChunkWorkers.getWorkerBiomeSource(this.world));
        }
    }

    @Inject(method = "getRawBrightness(IIIZ)I", at = @At("HEAD"))
    private void fastChunks$trackSkyLight(int x, int y, int z, boolean useNeighborLight, CallbackInfoReturnable<Integer> cir) {
        if (!FastChunkWorkers.isWorkerThread()) {
            return;
        }
        FastChunkWorkers.WorkerContext ctx = FastChunkWorkers.getContext();
        if (ctx == null || ctx.skyUsed || y < 0) {
            return;
        }
        if (y >= 128) {
            ctx.skyUsed = true;
            return;
        }
        int cx = (x >> 4) - this.chunkX;
        int cz = (z >> 4) - this.chunkZ;
        if (cx < 0 || cx >= this.chunks.length || cz < 0 || cz >= this.chunks[cx].length) {
            return;
        }
        Chunk chunk = this.chunks[cx][cz];
        if (chunk != null && chunk.getLight(LightType.SKY, x & 15, y, z & 15) > 0) {
            ctx.skyUsed = true;
        }
    }
}