package org.embeddedt.embeddium.impl.modern.render.chunk.compile.pipeline;

import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.embeddedt.embeddium.impl.Celeritas;
import org.embeddedt.embeddium.impl.model.color.ColorProviderRegistry;
import org.embeddedt.embeddium.impl.model.light.DiffuseProvider;
import org.embeddedt.embeddium.impl.model.light.LightPipelineProvider;
import org.embeddedt.embeddium.impl.model.quad.ArrayLightDataCache;
import org.embeddedt.embeddium.impl.model.quad.properties.ModelQuadFacing;
import org.embeddedt.embeddium.impl.modern.util.ModernQuadFacing;
import org.embeddedt.embeddium.impl.util.WorldUtil;
import org.embeddedt.embeddium.impl.world.WorldSlice;
import org.embeddedt.embeddium.impl.world.cloned.ChunkRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

/**
 * Holds important caches and working data structures for a single chunk meshing thread. All objects within
 * this class do not need to be thread-safe or lightweight to construct, as a separate instance is allocated per thread
 * and reused for the lifetime of that thread.
 */
public class BlockRenderCache {
    private final ArrayLightDataCache lightDataCache;

    private final BlockRenderer blockRenderer;
    private final FluidRenderer fluidRenderer;
    private final LightPipelineProvider lightPipelineProvider;

    private final BlockModelShaper blockModels;

    public BlockModelShaper getBlockModels() {
        return this.blockModels;
    }

    private final WorldSlice worldSlice;


    public BlockRenderCache(Minecraft client, ClientLevel world) {
        this.worldSlice = new WorldSlice(world);
        this.lightDataCache = new ArrayLightDataCache(this.worldSlice);

        boolean directionalShadingOff = false;

        LightPipelineProvider lightPipelineProvider = new LightPipelineProvider(this.lightDataCache,
                directionalShadingOff ? DiffuseProvider.NONE : new DiffuseProvider() {
                    @Override
                    public float getDiffuse(float normalX, float normalY, float normalZ, boolean shade) {
                        // Kora: 1.21.11 has each face's shade on the level (26.1's cardinalLighting() holds the same six).
                        if (!shade) {
                            return world.getShade(Direction.UP, false);
                        }
                        float diffuse = 0;
                        if (normalX != 0) {
                            diffuse += world.getShade(normalX > 0 ? Direction.EAST : Direction.WEST, true) * (normalX * normalX);
                        }
                        if (normalY != 0) {
                            diffuse += world.getShade(normalY > 0 ? Direction.UP : Direction.DOWN, true) * (normalY * normalY);
                        }
                        if (normalZ != 0) {
                            diffuse += world.getShade(normalZ > 0 ? Direction.SOUTH : Direction.NORTH, true) * (normalZ * normalZ);
                        }
                        return Math.min(diffuse, 1f);
                    }

                    @Override
                    public float getDiffuse(ModelQuadFacing lightFace, boolean shade) {
                        return WorldUtil.getShade(world, ModernQuadFacing.toDirection(lightFace), shade);
                    }
                },
                Celeritas.options().quality.useQuadNormalsForShading);

        var colorRegistry = new ColorProviderRegistry(client.getBlockColors());

        this.blockRenderer = new BlockRenderer(new BlockRenderer.BlockRendererConfig(colorRegistry, lightPipelineProvider
        ));
        this.fluidRenderer = new FluidRenderer(colorRegistry, lightPipelineProvider);
        this.lightPipelineProvider = lightPipelineProvider;

        this.blockModels = client.getModelManager().getBlockModelShaper();
    }

    public BlockRenderer getBlockRenderer() {
        return this.blockRenderer;
    }

    public FluidRenderer getFluidRenderer() {
        return this.fluidRenderer;
    }

    /**
     * Initialize the render cache for a new chunk.
     */
    public void init(ChunkRenderContext context) {
        this.lightDataCache.reset(context.getOrigin().minBlockX(), context.getOrigin().minBlockY(), context.getOrigin().minBlockZ());
        this.lightPipelineProvider.reset();
        this.worldSlice.copyData(context);
    }

    public WorldSlice getWorldSlice() {
        return this.worldSlice;
    }

    public void cleanup() {
        this.worldSlice.reset();
    }
}
