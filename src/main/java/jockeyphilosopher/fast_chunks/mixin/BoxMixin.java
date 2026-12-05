package jockeyphilosopher.fast_chunks.mixin;

import jockeyphilosopher.fast_chunks.FastChunkWorkers;
import net.minecraft.util.math.Box;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Box.class)
public class BoxMixin {

    @Inject(method = "createCached", at = @At("HEAD"), cancellable = true)
    private static void fastChunks$threadSafeBox(double x1, double y1, double z1, double x2, double y2, double z2, CallbackInfoReturnable<Box> cir) {
        if (FastChunkWorkers.isWorkerThread()) {
            cir.setReturnValue(Box.create(x1, y1, z1, x2, y2, z2));
        }
    }
}