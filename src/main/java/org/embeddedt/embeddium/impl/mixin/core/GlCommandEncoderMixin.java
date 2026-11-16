package org.embeddedt.embeddium.impl.mixin.core;

import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import org.embeddedt.embeddium.impl.blaze3d.CeleritasCommandEncoder;
import org.spongepowered.asm.mixin.Mixin;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Lets the terrain renderer apply a vanilla pipeline's GL state through Blaze3D's own encoder, and tell the encoder to
 * forget what it last applied after drawing with its own programs. Kora: on 1.21.11 GlCommandEncoder is the encoder
 * itself (26.1 puts a backend behind CommandEncoder, which upstream's CommandEncoderMixin forwards to), and its
 * applyPipelineState is private.
 */
@Mixin(targets = { "com/mojang/blaze3d/opengl/GlCommandEncoder"} )
public abstract class GlCommandEncoderMixin implements CeleritasCommandEncoder {
    @Shadow
    private void applyPipelineState(RenderPipeline pipeline) {
        throw new AssertionError();
    }

    @Shadow
    private @Nullable RenderPipeline lastPipeline;

    @Shadow
    private @Nullable GlProgram lastProgram;

    @Override
    public void celeritas$configureForPipeline(RenderPipeline renderPipeline) {
        this.applyPipelineState(renderPipeline);
    }

    @Override
    public void celeritas$invalidateAppliedState() {
        this.lastPipeline = null;
        this.lastProgram = null;
    }
}
