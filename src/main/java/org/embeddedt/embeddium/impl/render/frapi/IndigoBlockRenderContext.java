package org.embeddedt.embeddium.impl.render.frapi;

import com.mojang.blaze3d.vertex.VertexConsumer;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.fabricmc.fabric.impl.client.indigo.renderer.mesh.MutableQuadViewImpl;
import net.fabricmc.fabric.impl.client.indigo.renderer.render.AbstractTerrainRenderContext;
import net.fabricmc.fabric.impl.client.indigo.renderer.render.BlockRenderInfo;
import net.fabricmc.fabric.impl.client.indigo.renderer.render.LightDataProvider;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.embeddedt.embeddium.impl.model.light.data.LightDataAccess;
import org.embeddedt.embeddium.impl.modern.render.chunk.MojangVertexConsumer;
import org.embeddedt.embeddium.impl.modern.render.chunk.compile.pipeline.BlockRenderContext;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildBuffers;
import org.embeddedt.embeddium.impl.render.chunk.terrain.material.Material;

/**
 * Runs a block model through Indigo's terrain pipeline (the Fabric Rendering API's reference renderer: emitQuads,
 * the API's quad transforms, tinting, its ambient occlusion and shading) and sends the result into Celeritas's chunk
 * buffers. Kora: the 1.21.11 version of upstream's adapter of Indigo's block context, rebuilt on Indigo's
 * AbstractTerrainRenderContext (Fabric API 0.141): light and AO come from Celeritas's light cache, the vertices go
 * through a MojangVertexConsumer per material. One per meshing thread, like the BlockRenderer that owns it.
 */
public class IndigoBlockRenderContext extends AbstractTerrainRenderContext implements FRAPIRenderHandler {
    private final LightDataAccess lightDataAccess;
    private final Reference2ObjectOpenHashMap<Material, MojangVertexConsumer> vertexConsumers = new Reference2ObjectOpenHashMap<>();

    private BlockRenderContext currentContext;
    private ChunkBuildBuffers currentBuffers;

    public IndigoBlockRenderContext(LightDataAccess lightDataAccess) {
        // The superclass asks for the light provider before this constructor runs; the provider reads the field later.
        super();
        this.lightDataAccess = lightDataAccess;
        this.overlay = OverlayTexture.NO_OVERLAY;
    }

    @Override
    protected LightDataProvider createLightDataProvider(BlockRenderInfo blockInfo) {
        return new LightDataProvider() {
            @Override
            public int light(BlockPos pos, BlockState state) {
                return LightDataAccess.getLightmap(lightDataAccess.get(pos.getX(), pos.getY(), pos.getZ()));
            }

            @Override
            public float ao(BlockPos pos, BlockState state) {
                return LightDataAccess.unpackAO(lightDataAccess.get(pos.getX(), pos.getY(), pos.getZ()));
            }
        };
    }

    @Override
    protected VertexConsumer getVertexConsumer(ChunkSectionLayer layer) {
        var buffers = this.currentBuffers;
        var material = buffers.getRenderPassConfiguration().getMaterialForRenderType(layer);
        var consumer = this.vertexConsumers.get(material);
        if (consumer == null) {
            consumer = new MojangVertexConsumer();
            this.vertexConsumers.put(material, consumer);
        }
        consumer.initialize(buffers.get(material), material, this.currentContext);
        consumer.embeddium$setOffset(this.currentContext.origin());
        return consumer;
    }

    @Override
    protected void bufferQuad(MutableQuadViewImpl quad, VertexConsumer vertexConsumer) {
        super.bufferQuad(quad, vertexConsumer);
        if (vertexConsumer instanceof MojangVertexConsumer modelConsumer) {
            modelConsumer.close();
        }
    }

    @Override
    public void reset() {
    }

    @Override
    public void renderEmbeddium(BlockRenderContext ctx, BlockStateModel model, ChunkBuildBuffers buffers) {
        this.currentContext = ctx;
        this.currentBuffers = buffers;
        var pos = ctx.pos();
        var state = ctx.state();
        var stack = ctx.stack();
        stack.pushPose();
        try {
            // The block's own offset (flowers, grass): Celeritas adds the block's place in the section.
            Vec3 offset = state.getOffset(pos);
            stack.translate(offset.x, offset.y, offset.z);
            this.matrices = stack.last();

            this.blockInfo.prepareForWorld(ctx.localSlice(), true);
            this.prepare(pos, state);
            ctx.random().setSeed(ctx.seed());
            model.emitQuads(this.getEmitter(), ctx.localSlice(), pos, state, ctx.random(), this.blockInfo::shouldCullSide);
        } finally {
            this.blockInfo.release();
            this.matrices = null;
            stack.popPose();
            this.currentContext = null;
            this.currentBuffers = null;
        }
    }
}
