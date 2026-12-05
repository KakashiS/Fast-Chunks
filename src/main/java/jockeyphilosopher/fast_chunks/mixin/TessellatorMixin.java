package jockeyphilosopher.fast_chunks.mixin;

import java.util.Arrays;
import jockeyphilosopher.fast_chunks.FastChunkWorkers;
import net.minecraft.client.render.Tessellator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Tessellator.class, priority = 500)
public class TessellatorMixin {

    @Shadow private int[] buffer;
    @Shadow private int bufferPosition;
    @Shadow private int bufferSize;

    @Inject(method = "vertex(DDD)V", at = @At("HEAD"))
    private void fastChunks$ensureCapacityInWorker(double x, double y, double z, CallbackInfo ci) {
        if (this.bufferPosition >= this.bufferSize - 64
                && (Object) this != Tessellator.INSTANCE
                && FastChunkWorkers.isWorkerThread()) {
            int limit = FastChunkWorkers.workerWordLimit();
            if (this.bufferSize >= limit) {
                throw new IllegalStateException("fast chunk buffer limit reached");
            }
            int newSize = Math.min(this.bufferSize * 2, limit);
            this.buffer = Arrays.copyOf(this.buffer, newSize);
            this.bufferSize = newSize;
        }
    }

    @Inject(method = "draw", at = @At("HEAD"), cancellable = true, require = 0)
    private void fastChunks$cancelDrawInWorker(CallbackInfo ci) {
        if ((Object) this != Tessellator.INSTANCE && FastChunkWorkers.isWorkerThread()) {
            ci.cancel();
        }
    }
}