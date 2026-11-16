package org.embeddedt.embeddium.impl.mixin.core;

import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.GpuTextureView;
import org.embeddedt.embeddium.impl.blaze3d.CeleritasCommandEncoder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.function.Supplier;

/**
 * Lets the terrain renderer apply a vanilla pipeline's GL state through Blaze3D's own encoder, and tell the encoder to
 * forget what it last applied after drawing with its own programs. Kora: on 1.21.11 GlCommandEncoder is the encoder
 * itself (26.1 puts a backend behind CommandEncoder, which upstream's CommandEncoderMixin forwards to), and its
 * applyPipelineState is private. Kora also binds the terrain's targets the way createRenderPass does, without the
 * RenderPass object it allocates per call (several per frame for the terrain).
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

    @Shadow
    @Final
    private GlDevice device;

    @Shadow
    private boolean inRenderPass;

    @Override
    public void celeritas$configureForPipeline(RenderPipeline renderPipeline) {
        this.applyPipelineState(renderPipeline);
    }

    @Override
    public void celeritas$invalidateAppliedState() {
        this.lastPipeline = null;
        this.lastProgram = null;
    }

    // As GlCommandEncoder.createRenderPass with no clear values, minus its checks of the textures (the terrain's targets
    // are the level's own) and the GlRenderPass it returns.
    @Override
    public void celeritas$beginTarget(Supplier<String> label, GpuTextureView color, @Nullable GpuTextureView depth) {
        if (this.inRenderPass) {
            throw new IllegalStateException("Close the existing render pass before creating a new one!");
        }

        this.inRenderPass = true;
        this.device.debugLabels().pushDebugGroup(label);
        int framebuffer = ((GlTextureView) color).getFbo(this.device.directStateAccess(), depth == null ? null : depth.texture());
        GlStateManager._glBindFramebuffer(36160, framebuffer);
        GlStateManager._viewport(0, 0, color.getWidth(0), color.getHeight(0));
        this.lastPipeline = null;
    }

    /**
     * Kora: the terrain's targets stay bound when the terrain ends, as Kora's own RenderPassFramebufferMixin keeps
     * vanilla's passes' (Kora's FramebufferBinds): the next pass on the same target then binds nothing, since
     * GlStateManager skips binding what's bound. {@code -Dkora.fbo=false} binds framebuffer 0 as vanilla does.
     */
    @Unique
    private static final boolean CELERITAS$KEEP_FRAMEBUFFER = !"false".equals(System.getProperty("kora.fbo"));

    // As GlCommandEncoder.finishRenderPass, which closing the GlRenderPass calls.
    @Override
    public void celeritas$endTarget() {
        this.inRenderPass = false;
        GlStateManager._glBindFramebuffer(36160, CELERITAS$KEEP_FRAMEBUFFER ? GlStateManager.getFrameBuffer(36009) : 0);
        this.device.debugLabels().popDebugGroup();
    }
}
