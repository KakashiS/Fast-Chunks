package jockeyphilosopher.fast_chunks;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.block.Block;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.block.BlockRenderManager;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockView;

public final class FastChunkCompat {
    private FastChunkCompat() {
    }

    private static final byte[] MODEL_KIND = new byte[4096];
    private static final AtomicBoolean ERROR_LOGGED = new AtomicBoolean();

    private static final Method SB_START_TERRAIN;
    private static final Method SB_STOP_TERRAIN;
    private static final boolean HAS_TERRAIN_HOOK;

    private static final boolean HAS_FLATTENING_LIGHT;
    private static final Class<?> BLOCK_STATE_VIEW_CLASS;
    private static final Method GET_BLOCK_STATE_METHOD;
    private static final Method GET_STATE_LUMINANCE_METHOD;

    private static volatile boolean hasArsenic;
    private static Constructor<?> bakedRendererCtor;
    private static Field bakedRendererTessField;
    private static Method renderBlockMethod;
    private static Method getModelMethod;
    private static Method isBuiltinMethod;
    private static Object blockModelsInstance;
    private static Class<?> blockWithWorldRendererClass;
    private static Method renderWorldMethod;

    static {
        Method start = null;
        Method stop = null;
        try {
            for (Method m : Tessellator.class.getMethods()) {
                if (m.getName().equals("smoothbeta_startRenderingTerrain") && m.getParameterCount() == 1) {
                    start = m;
                } else if (m.getName().equals("smoothbeta_stopRenderingTerrain") && m.getParameterCount() == 0) {
                    stop = m;
                }
            }
        } catch (Throwable ignored) {
        }
        SB_START_TERRAIN = start;
        SB_STOP_TERRAIN = stop;
        HAS_TERRAIN_HOOK = start != null && stop != null;

        Class<?> bsvClass = null;
        Method getBs = null;
        Method getLum = null;
        boolean flatOk = false;
        try {
            bsvClass = Class.forName("net.modificationstation.stationapi.api.world.BlockStateView");
            getBs = bsvClass.getMethod("getBlockState", int.class, int.class, int.class);
            Class<?> bsClass = Class.forName("net.modificationstation.stationapi.api.block.BlockState");
            getLum = bsClass.getMethod("getLuminance");
            flatOk = true;
        } catch (Throwable ignored) {
        }
        BLOCK_STATE_VIEW_CLASS = bsvClass;
        GET_BLOCK_STATE_METHOD = getBs;
        GET_STATE_LUMINANCE_METHOD = getLum;
        HAS_FLATTENING_LIGHT = flatOk;
    }

    static void init() {
        try {
            Class<?> rendererClass = Class.forName("net.modificationstation.stationapi.impl.client.arsenic.renderer.render.BakedModelRendererImpl");
            Constructor<?> ctor = rendererClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            Field tessField = rendererClass.getDeclaredField("tessellator");
            tessField.setAccessible(true);

            Class<?> blockStateClass = Class.forName("net.modificationstation.stationapi.api.block.BlockState");
            Method renderBlock = rendererClass.getMethod("renderBlock", blockStateClass, BlockPos.class, BlockView.class, boolean.class, Random.class);

            Class<?> srApiClass = Class.forName("net.modificationstation.stationapi.api.client.StationRenderAPI");
            Object bmm = srApiClass.getMethod("getBakedModelManager").invoke(null);
            Object blockModels = bmm.getClass().getMethod("getBlockModels").invoke(bmm);
            Method getModel = blockModels.getClass().getMethod("getModel", blockStateClass);

            Class<?> bakedModelClass = Class.forName("net.modificationstation.stationapi.api.client.render.model.BakedModel");
            Method isBuiltin = bakedModelClass.getMethod("isBuiltin");

            Class<?> bwwrClass = Class.forName("net.modificationstation.stationapi.api.client.model.block.BlockWithWorldRenderer");
            Method renderWorld = bwwrClass.getMethod("renderWorld", BlockRenderManager.class, BlockView.class, int.class, int.class, int.class);

            bakedRendererCtor = ctor;
            bakedRendererTessField = tessField;
            renderBlockMethod = renderBlock;
            getModelMethod = getModel;
            isBuiltinMethod = isBuiltin;
            blockModelsInstance = blockModels;
            blockWithWorldRendererClass = bwwrClass;
            renderWorldMethod = renderWorld;
            hasArsenic = true;
        } catch (Throwable t) {
            hasArsenic = false;
        }
    }

    public static boolean hasCustomBlockRenderer() {
        return hasArsenic && HAS_FLATTENING_LIGHT;
    }

    public static Boolean renderBlockInWorker(BlockRenderManager brm, BlockView view, Block block, int x, int y, int z, boolean cull) {
        int id = block.id;
        if (id >= 0 && id < MODEL_KIND.length && MODEL_KIND[id] == 1) {
            return null;
        }
        FastChunkWorkers.WorkerContext ctx = FastChunkWorkers.getContext();
        if (ctx == null || ctx.bakedModelRenderer == null || GET_BLOCK_STATE_METHOD == null) {
            return null;
        }
        try {
            Object state = GET_BLOCK_STATE_METHOD.invoke(view, x, y, z);
            Object model = getModelMethod.invoke(blockModelsInstance, state);
            boolean builtin = (Boolean) isBuiltinMethod.invoke(model);
            if (!builtin) {
                if (id >= 0 && id < MODEL_KIND.length) {
                    MODEL_KIND[id] = 2;
                }
                return (Boolean) renderBlockMethod.invoke(ctx.bakedModelRenderer, state, new BlockPos(x, y, z), view, cull, ctx.random);
            } else if (blockWithWorldRendererClass.isInstance(block)) {
                if (id >= 0 && id < MODEL_KIND.length) {
                    MODEL_KIND[id] = 2;
                }
                block.updateBoundingBox(view, x, y, z);
                return (Boolean) renderWorldMethod.invoke(block, brm, view, x, y, z);
            }
            if (id >= 0 && id < 256 && block.getClass().getName().startsWith("net.minecraft.")) {
                MODEL_KIND[id] = 1;
            }
            return null;
        } catch (Throwable t) {
            if (ERROR_LOGGED.compareAndSet(false, true)) {
                t.printStackTrace();
            }
            return null;
        }
    }

    public static int computeBlockLight(BlockView view, Block block, int x, int y, int z) {
        if (block == null) {
            return 0;
        }
        if (HAS_FLATTENING_LIGHT && view != null
                && (block.id >= 256 || !block.getClass().getName().startsWith("net.minecraft."))
                && BLOCK_STATE_VIEW_CLASS.isInstance(view)) {
            try {
                Object state = GET_BLOCK_STATE_METHOD.invoke(view, x, y, z);
                if (state != null) {
                    return (Integer) GET_STATE_LUMINANCE_METHOD.invoke(state);
                }
            } catch (Throwable ignored) {
            }
        }
        return (block.id >= 0 && block.id < Block.BLOCKS_LIGHT_LUMINANCE.length)
                ? Block.BLOCKS_LIGHT_LUMINANCE[block.id] : 0;
    }

    static Object createModelRenderer(Tessellator tess) {
        if (!hasArsenic) {
            return null;
        }
        try {
            Object renderer = bakedRendererCtor.newInstance();
            bakedRendererTessField.set(renderer, tess);
            return renderer;
        } catch (Throwable t) {
            t.printStackTrace();
            return null;
        }
    }

    static void startTerrain(Tessellator tess) throws ReflectiveOperationException {
        if (HAS_TERRAIN_HOOK) {
            SB_START_TERRAIN.invoke(tess, new Object[]{null});
        }
    }

    static void translateTerrain(Tessellator tess, int x, int y, int z) {
        if (HAS_TERRAIN_HOOK) {
            tess.translate(x, y, z);
        }
    }

    static void stopTerrain(Tessellator tess) {
        if (HAS_TERRAIN_HOOK) {
            try {
                SB_STOP_TERRAIN.invoke(tess);
            } catch (Throwable ignored) {
            }
        }
    }
}