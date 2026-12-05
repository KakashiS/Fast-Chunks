package jockeyphilosopher.fast_chunks.mixin;

import jockeyphilosopher.fast_chunks.FastChunkWorkers;
import jockeyphilosopher.fast_chunks.FastChunksState;
import net.minecraft.client.render.chunk.ChunkBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkBuilder.class)
public class ChunkBuilderMixin implements FastChunkWorkers.ChunkStampAccess {

    @Shadow public int x;
    @Shadow public int y;
    @Shadow public int z;

    @Unique
    private volatile int fastChunks$dirtyStamp;

    @Unique
    private int fastChunks$builtDark;

    @Override
    public int fastChunks$getDirtyStamp() {
        return this.fastChunks$dirtyStamp;
    }

    @Override
    public void fastChunks$incrementDirtyStamp() {
        this.fastChunks$dirtyStamp++;
    }

    @Override
    public int fastChunks$getBuiltDark() {
        return this.fastChunks$builtDark;
    }

    @Override
    public void fastChunks$setBuiltDark(int version) {
        this.fastChunks$builtDark = version;
    }

    @Inject(method = "invalidate", at = @At("HEAD"))
    private void fastChunks$onInvalidate(CallbackInfo ci) {
        this.fastChunks$dirtyStamp++;
    }

    @Inject(method = "setPosition", at = @At("HEAD"))
    private void fastChunks$onSetPosition(int x, int y, int z, CallbackInfo ci) {
        if (x != this.x || y != this.y || z != this.z) {
            this.fastChunks$dirtyStamp++;
        }
    }

    @Inject(method = "rebuild", at = @At("HEAD"))
    private void fastChunks$rebuildBegin(CallbackInfo ci) {
        FastChunksState.rebuildBegin((ChunkBuilder) (Object) this);
    }

    @Inject(method = "rebuild", at = @At("RETURN"))
    private void fastChunks$rebuildEnd(CallbackInfo ci) {
        FastChunksState.rebuildEnd();
    }
}