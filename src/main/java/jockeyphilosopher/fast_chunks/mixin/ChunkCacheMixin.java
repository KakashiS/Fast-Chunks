package jockeyphilosopher.fast_chunks.mixin;

import jockeyphilosopher.fast_chunks.FastChunkGovernor;
import jockeyphilosopher.fast_chunks.FastChunksState;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ChunkCache.class)
public abstract class ChunkCacheMixin implements FastChunkGovernor.LoadedAccess {

    @Shadow
    public abstract boolean isChunkLoaded(int x, int z);

    @Override
    public boolean fastChunks$isLoaded(int chunkX, int chunkZ) {
        return this.isChunkLoaded(chunkX, chunkZ);
    }

    @Inject(method = "loadChunk", at = @At("HEAD"))
    private void fastChunks$loadBegin(int chunkX, int chunkZ, CallbackInfoReturnable<Chunk> cir) {
        boolean fresh = !this.isChunkLoaded(chunkX, chunkZ);
        FastChunkGovernor.register(this);
        FastChunksState.loadBegin(fresh);
        FastChunkGovernor.noteLoadBegin(fresh, chunkX, chunkZ);
    }

    @Inject(method = "loadChunk", at = @At("RETURN"))
    private void fastChunks$loadEnd(int chunkX, int chunkZ, CallbackInfoReturnable<Chunk> cir) {
        FastChunksState.loadEnd();
        FastChunkGovernor.noteLoadEnd();
    }
}