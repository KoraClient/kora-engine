package org.embeddedt.embeddium.impl.render.frapi;

import net.minecraft.client.renderer.block.model.BlockStateModel;
import org.embeddedt.embeddium.impl.modern.render.chunk.compile.pipeline.BlockRenderContext;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildBuffers;

/**
 * Draws a block model through the Fabric Rendering API into Celeritas's chunk buffers. Kora: the 1.21.11 version of
 * upstream's handler (its modern_java one targets the API before Fabric API's 1.21.5 rework): it takes the block's
 * whole model, since the API's entry point is now BlockStateModel.emitQuads.
 */
public interface FRAPIRenderHandler {
    boolean INDIGO_PRESENT = isIndigoPresent();

    private static boolean isIndigoPresent() {
        try {
            Class.forName("net.fabricmc.fabric.impl.client.indigo.renderer.render.AbstractTerrainRenderContext");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    void reset();

    void renderEmbeddium(BlockRenderContext ctx, BlockStateModel model, ChunkBuildBuffers buffers);
}
