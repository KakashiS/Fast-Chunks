package jockeyphilosopher.fast_chunks.mixin;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL31;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.mine_diver.smoothbeta.client.render.VboPool", remap = false)
public abstract class VboPoolMixin {

    @Shadow private int capacity;
    @Shadow private int vertexBufferId;
    @Shadow private IntBuffer bufferIndirect;
    @Final @Shadow private int vertexBytes;

    @Unique
    private boolean fastChunks$growOnDemand;

    @Inject(method = "expandVbo", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void fastChunks$expand(int sizeMin, CallbackInfo ci) {
        int newCapacity = this.capacity * 6 / 4;
        while (newCapacity < sizeMin) {
            newCapacity = newCapacity * 6 / 4;
        }
        long oldBytes = (long) this.capacity * this.vertexBytes;
        long newBytes = (long) newCapacity * this.vertexBytes;
        int buffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, newBytes, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, this.vertexBufferId);
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, buffer);
        GL31.glCopyBufferSubData(GL31.GL_COPY_READ_BUFFER, GL31.GL_COPY_WRITE_BUFFER, 0L, 0L, oldBytes);
        GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, 0);
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
        GL15.glDeleteBuffers(this.vertexBufferId);
        if (!this.fastChunks$growOnDemand) {
            this.bufferIndirect = ByteBuffer.allocateDirect((newCapacity / 4 + 1) * 5 * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
        }
        this.vertexBufferId = buffer;
        this.capacity = newCapacity;
        ci.cancel();
    }

    @Inject(method = "upload", at = @At("HEAD"), remap = false, require = 0)
    private void fastChunks$ensureIndirect(@Coerce Object drawMode, @Coerce Object range, CallbackInfo ci) {
        this.fastChunks$growOnDemand = true;
        IntBuffer current = this.bufferIndirect;
        if (current.remaining() < 5) {
            IntBuffer grown = ByteBuffer.allocateDirect(Math.max(current.capacity() * 2, 20480) * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
            current.flip();
            grown.put(current);
            this.bufferIndirect = grown;
        }
    }
}