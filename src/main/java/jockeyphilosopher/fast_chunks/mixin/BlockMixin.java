package jockeyphilosopher.fast_chunks.mixin;

import jockeyphilosopher.fast_chunks.FastChunkCompat;
import jockeyphilosopher.fast_chunks.FastChunkWorkers;
import net.minecraft.block.Block;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Block.class, priority = 2000)
public class BlockMixin {

    @Inject(method = "getLuminance(Lnet/minecraft/world/BlockView;III)F", at = @At("HEAD"), cancellable = true)
    private void fastChunks$threadSafeLuminance(BlockView blockView, int x, int y, int z, CallbackInfoReturnable<Float> cir) {
        Block self = (Block) (Object) this;
        int light = FastChunkWorkers.getThreadBlockLight(self);
        if (light < 0) {
            light = FastChunkCompat.computeBlockLight(blockView, self, x, y, z);
        }
        cir.setReturnValue(blockView.getNaturalBrightness(x, y, z, light));
    }
}