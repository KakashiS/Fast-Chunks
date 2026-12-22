package jockeyphilosopher.fast_chunks.mixin;

import jockeyphilosopher.fast_chunks.FastChunkWorkers;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Vec3d.class)
public class Vec3dMixin {

    @Inject(method = "createCached", at = @At("HEAD"), cancellable = true)
    private static void fastChunks$threadSafeVec3d(double x, double y, double z, CallbackInfoReturnable<Vec3d> cir) {
        if (FastChunkWorkers.isWorkerThread()) {
            cir.setReturnValue(Vec3d.create(x, y, z));
        }
    }
}