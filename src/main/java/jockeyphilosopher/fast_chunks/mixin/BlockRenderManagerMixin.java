package jockeyphilosopher.fast_chunks.mixin;

import jockeyphilosopher.fast_chunks.FastChunkCompat;
import jockeyphilosopher.fast_chunks.FastChunkWorkers;
import jockeyphilosopher.fast_chunks.FastChunksState;
import net.minecraft.block.Block;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.block.BlockRenderManager;
import net.minecraft.world.BlockView;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = BlockRenderManager.class, priority = 200)
public class BlockRenderManagerMixin {

    @Shadow private BlockView blockView;
    @Shadow private boolean skipFaceCulling;
    @Shadow private int textureOverride;

    @Redirect(
            method = "*",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/client/render/Tessellator;INSTANCE:Lnet/minecraft/client/render/Tessellator;",
                    opcode = Opcodes.GETSTATIC
            )
    )
    private Tessellator fastChunks$redirectTessellator() {
        return FastChunkWorkers.getActiveTessellator();
    }

    @Redirect(
            method = "*",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/block/Block;getColorMultiplier(Lnet/minecraft/world/BlockView;III)I"
            ),
            require = 0
    )
    private int fastChunks$syncColorMultiplier(Block block, BlockView view, int x, int y, int z) {
        if (block.id == 2 || block.id == 18 || block.id == 31 || block.id == 8 || block.id == 9 || block.id >= 100) {
            synchronized (FastChunkWorkers.BIOME_COLOR_LOCK) {
                return block.getColorMultiplier(view, x, y, z);
            }
        }
        return block.getColorMultiplier(view, x, y, z);
    }

    @Inject(method = "render(Lnet/minecraft/block/Block;III)Z", at = @At("HEAD"), cancellable = true)
    private void fastChunks$blockBegin(Block block, int x, int y, int z, CallbackInfoReturnable<Boolean> cir) {
        if (FastChunkWorkers.isUploading()) {
            cir.setReturnValue(FastChunkWorkers.injectPrebuiltLayer(block.getRenderLayer()));
            return;
        }
        if (FastChunksState.cullEnclosedActive()
                && !this.skipFaceCulling
                && this.textureOverride < 0
                && FastChunksState.isEnclosed(block, this.blockView, x, y, z)) {
            FastChunksState.countSkipped();
            cir.setReturnValue(false);
            return;
        }
        FastChunkWorkers.setThreadBlockLight(this.blockView, block, x, y, z);
        if (FastChunkWorkers.isWorkerThread() && this.textureOverride < 0 && FastChunkCompat.hasCustomBlockRenderer()) {
            Boolean rendered = FastChunkCompat.renderBlockInWorker(
                    (BlockRenderManager) (Object) this, this.blockView, block, x, y, z, !this.skipFaceCulling);
            if (rendered != null) {
                FastChunkWorkers.clearThreadBlockLight();
                cir.setReturnValue(rendered);
            }
        }
    }

    @Inject(method = "render(Lnet/minecraft/block/Block;III)Z", at = @At("RETURN"))
    private void fastChunks$blockEnd(Block block, int x, int y, int z, CallbackInfoReturnable<Boolean> cir) {
        FastChunkWorkers.clearThreadBlockLight();
    }
}