package jockeyphilosopher.fast_chunks;

import jockeyphilosopher.fast_chunks.mixin.TessellatorAccessor;
import net.minecraft.block.Block;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.block.BlockRenderManager;
import net.minecraft.world.WorldRegion;

public final class FastChunkMesher {
    private FastChunkMesher() {
    }

    private static final int MIN_VERIFY_WORDS = 2097152;
    private static final int NORMAL_WORD = 6;

    private static boolean verifyingOnMain;

    public static boolean isVerifying() {
        return verifyingOnMain && !FastChunkWorkers.isWorkerThread();
    }

    static boolean buildLayer(Tessellator tess, BlockRenderManager renderManager, WorldRegion region,
                              FastChunkWorkers.CompiledChunk c, int layer, FastChunkWorkers.LayerData out)
            throws ReflectiveOperationException {
        boolean hasNextLayer = false;
        boolean renderedAny = false;

        for (int by = c.y; by < c.y + c.sizeY; by++) {
            for (int bz = c.z; bz < c.z + c.sizeZ; bz++) {
                for (int bx = c.x; bx < c.x + c.sizeX; bx++) {
                    int blockId = region.getBlockId(bx, by, bz);
                    if (blockId <= 0) {
                        continue;
                    }
                    if (!out.started) {
                        out.started = true;
                        FastChunkCompat.startTerrain(tess);
                        tess.startQuads();
                        tess.setOffset(-c.x, -c.y, -c.z);
                        FastChunkCompat.translateTerrain(tess, c.renderX, c.renderY, c.renderZ);
                    }
                    Block block = Block.BLOCKS[blockId];
                    if (block.getRenderLayer() != layer) {
                        hasNextLayer = true;
                    } else if (FastChunksState.needsBoundsLock(block)) {
                        synchronized (block) {
                            renderedAny |= renderManager.render(block, bx, by, bz);
                        }
                    } else {
                        renderedAny |= renderManager.render(block, bx, by, bz);
                    }
                }
            }
        }

        if (out.started && renderedAny) {
            TessellatorAccessor acc = (TessellatorAccessor) tess;
            int pos = acc.fastChunks$getBufferPosition();
            if (pos > 0) {
                out.bufferPosition = pos;
                out.vertexCount = acc.fastChunks$getVertexCount();
                out.addedVertexCount = acc.fastChunks$getAddedVertexCount();
                out.hasTexture = acc.fastChunks$getHasTexture();
                out.hasColor = acc.fastChunks$getHasColor();
                out.hasNormals = acc.fastChunks$getHasNormals();
                out.renderedAnything = true;
            }
        }
        return hasNextLayer;
    }

    static void verify(FastChunkWorkers.CompiledChunk compiled) {
        WorldRegion region = compiled.region;
        if (region == null) {
            return;
        }
        Tessellator tess = Tessellator.INSTANCE;
        TessellatorAccessor acc = (TessellatorAccessor) tess;
        int minSize = Math.max(MIN_VERIFY_WORDS, Math.max(compiled.layers[0].bufferPosition, compiled.layers[1].bufferPosition) * 2 + 65536);
        if (acc.fastChunks$getBuffer().length < minSize) {
            acc.fastChunks$setBuffer(new int[minSize]);
            acc.fastChunks$setBufferSize(minSize);
        }

        verifyingOnMain = true;
        String detail = null;
        try {
            BlockRenderManager renderManager = new BlockRenderManager(region);
            for (int layer = 0; layer < 2 && detail == null; layer++) {
                FastChunkWorkers.LayerData reference = new FastChunkWorkers.LayerData();
                boolean hasNextLayer;
                try {
                    hasNextLayer = buildLayer(tess, renderManager, region, compiled, layer, reference);
                    detail = difference(compiled.layers[layer], reference, acc.fastChunks$getBuffer());
                    if (detail != null) {
                        detail = "chunk=(" + compiled.x + "," + compiled.y + "," + compiled.z + ") layer=" + layer + detail;
                    }
                } finally {
                    if (reference.started) {
                        FastChunkWorkers.resetTessellator(tess);
                    }
                }
                if (!hasNextLayer) {
                    break;
                }
            }
            FastChunksDebug.onVerifyResult(detail != null, detail);
        } catch (Throwable t) {
            FastChunksDebug.log("VERIFY_ERR (" + compiled.x + "," + compiled.y + "," + compiled.z + "): " + t);
        } finally {
            verifyingOnMain = false;
        }
    }

    private static String difference(FastChunkWorkers.LayerData worker, FastChunkWorkers.LayerData main, int[] mainBuffer) {
        if (worker.bufferPosition != main.bufferPosition || worker.vertexCount != main.vertexCount) {
            return " sizeDiff wPos=" + worker.bufferPosition + " mPos=" + main.bufferPosition
                    + " wVerts=" + worker.vertexCount + " mVerts=" + main.vertexCount;
        }
        int stride = worker.vertexCount > 0 ? worker.bufferPosition / worker.vertexCount : 8;
        for (int i = 0; i < worker.bufferPosition; i++) {
            if (i % stride != NORMAL_WORD && worker.rawBuffer[i] != mainBuffer[i]) {
                return " word=" + i + "(v=" + (i / stride) + ",f=" + (i % stride) + ")"
                        + " w=0x" + Integer.toHexString(worker.rawBuffer[i])
                        + " m=0x" + Integer.toHexString(mainBuffer[i]);
            }
        }
        return null;
    }
}