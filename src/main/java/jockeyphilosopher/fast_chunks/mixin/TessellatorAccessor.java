package jockeyphilosopher.fast_chunks.mixin;

import net.minecraft.client.render.Tessellator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Tessellator.class)
public interface TessellatorAccessor {

    @Invoker("<init>")
    static Tessellator fastChunks$create(int bufferSize) {
        throw new AssertionError();
    }

    @Accessor("buffer")
    int[] fastChunks$getBuffer();

    @Accessor("buffer")
    void fastChunks$setBuffer(int[] buffer);

    @Accessor("bufferSize")
    int fastChunks$getBufferSize();

    @Accessor("bufferSize")
    void fastChunks$setBufferSize(int size);

    @Accessor("bufferPosition")
    int fastChunks$getBufferPosition();

    @Accessor("bufferPosition")
    void fastChunks$setBufferPosition(int pos);

    @Accessor("vertexCount")
    int fastChunks$getVertexCount();

    @Accessor("vertexCount")
    void fastChunks$setVertexCount(int count);

    @Accessor("addedVertexCount")
    int fastChunks$getAddedVertexCount();

    @Accessor("addedVertexCount")
    void fastChunks$setAddedVertexCount(int count);

    @Accessor("hasTexture")
    boolean fastChunks$getHasTexture();

    @Accessor("hasTexture")
    void fastChunks$setHasTexture(boolean v);

    @Accessor("hasColor")
    boolean fastChunks$getHasColor();

    @Accessor("hasColor")
    void fastChunks$setHasColor(boolean v);

    @Accessor("hasNormals")
    boolean fastChunks$getHasNormals();

    @Accessor("hasNormals")
    void fastChunks$setHasNormals(boolean v);

    @Accessor("drawing")
    boolean fastChunks$isDrawing();

    @Accessor("drawing")
    void fastChunks$setDrawing(boolean drawing);
}