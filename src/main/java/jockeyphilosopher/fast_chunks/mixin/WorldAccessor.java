package jockeyphilosopher.fast_chunks.mixin;

import java.util.List;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(World.class)
public interface WorldAccessor {

    @Accessor("lightingQueue")
    List fastChunks$getLightingQueue();

    @Invoker("doLightingUpdates")
    boolean fastChunks$doLightingUpdates();
}