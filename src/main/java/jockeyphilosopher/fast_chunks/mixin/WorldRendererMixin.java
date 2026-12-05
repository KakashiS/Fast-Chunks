package jockeyphilosopher.fast_chunks.mixin;

import java.util.List;
import jockeyphilosopher.fast_chunks.FastChunkScheduler;
import jockeyphilosopher.fast_chunks.FastChunkWorkers;
import jockeyphilosopher.fast_chunks.FastChunksDebug;
import jockeyphilosopher.fast_chunks.FastChunksState;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.chunk.ChunkBuilder;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(WorldRenderer.class)
public class WorldRendererMixin {

    @SuppressWarnings("rawtypes")
    @Shadow
    private List dirtyChunks;

    @Inject(method = "compileChunks", at = @At("HEAD"), cancellable = true)
    private void fastChunks$compileHead(LivingEntity camera, boolean force, CallbackInfoReturnable<Boolean> cir) {
        if (FastChunksState.reentry) {
            return;
        }
        FastChunksDebug.tickMainThread(this.dirtyChunks, camera);
        if (FastChunksState.mode == FastChunksState.MODE_FAST) {
            long start = System.nanoTime();
            int updatesBefore = ChunkBuilder.chunkUpdates;
            boolean done = FastChunkScheduler.compile(this.dirtyChunks, camera, force, FastChunksState.budgetNanos());
            FastChunksState.recordCompile(System.nanoTime() - start, ChunkBuilder.chunkUpdates - updatesBefore, this.dirtyChunks.size());
            cir.setReturnValue(done);
        } else {
            FastChunksState.compileBegin();
        }
    }

    @Inject(method = "compileChunks", at = @At("RETURN"), cancellable = true)
    private void fastChunks$compileReturn(LivingEntity camera, boolean force, CallbackInfoReturnable<Boolean> cir) {
        if (FastChunksState.reentry) {
            return;
        }

        if (FastChunksState.mode == FastChunksState.MODE_SAFE && !force) {
            boolean done = cir.getReturnValue();
            if (!done) {
                long deadline = FastChunksState.compileStartNanos() + FastChunksState.budgetNanos();
                WorldRenderer self = (WorldRenderer) (Object) this;
                FastChunksState.reentry = true;
                try {
                    int repeats = 0;
                    while (!done && repeats < FastChunksState.MAX_REPEATS && System.nanoTime() < deadline) {
                        int updatesBefore = ChunkBuilder.chunkUpdates;
                        done = self.compileChunks(camera, false);
                        repeats++;
                        if (ChunkBuilder.chunkUpdates == updatesBefore) {
                            break;
                        }
                    }
                } finally {
                    FastChunksState.reentry = false;
                }
                cir.setReturnValue(done);
            }
        }

        FastChunksState.compileEnd(this.dirtyChunks.size());
    }

    @Inject(method = "notifyAmbientDarknessChanged", at = @At("HEAD"), require = 0)
    private void fastChunks$darknessChanged(CallbackInfo ci) {
        FastChunksState.darkVersion++;
        FastChunkWorkers.invalidateInFlight(this.dirtyChunks);
    }

    @Inject(method = "render", at = @At("HEAD"))
    private void fastChunks$renderHead(LivingEntity camera, int layer, double tickDelta, CallbackInfoReturnable<Integer> cir) {
        FastChunksState.renderBegin();
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void fastChunks$renderReturn(LivingEntity camera, int layer, double tickDelta, CallbackInfoReturnable<Integer> cir) {
        FastChunksState.renderEnd();
    }
}