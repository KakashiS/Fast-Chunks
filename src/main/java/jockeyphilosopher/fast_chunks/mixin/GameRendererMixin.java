package jockeyphilosopher.fast_chunks.mixin;

import jockeyphilosopher.fast_chunks.FastChunksConfig;
import jockeyphilosopher.fast_chunks.FastChunksGc;
import jockeyphilosopher.fast_chunks.FastChunksState;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public class GameRendererMixin {

    @Inject(method = "onFrameUpdate", at = @At("HEAD"))
    private void fastChunks$onFrame(float tickDelta, CallbackInfo ci) {
        FastChunksConfig.refresh();
        FastChunksState.onFrame();
        FastChunksGc.tick();
    }
}