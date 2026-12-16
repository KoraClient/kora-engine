package org.embeddedt.embeddium.impl.blaze3d;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import org.jetbrains.annotations.Nullable;

import java.util.function.Supplier;

public interface CeleritasCommandEncoder {
    void celeritas$configureForPipeline(RenderPipeline renderPipeline);

    /**
     * Forgets the program and pipeline state the encoder last applied, so that the next draw applies its own. Must be
     * called after changing GL state without the encoder, since it skips state it believes is already applied.
     */
    void celeritas$invalidateAppliedState();

    /**
     * Kora: what createRenderPass does for a pass that clears nothing (the encoder marked in a pass, the label's debug
     * group pushed, the targets' framebuffer bound, the viewport set), without the RenderPass object it allocates each
     * time (with two hash maps), which the terrain draw never uses. Ended by {@link #celeritas$endTarget()}.
     */
    void celeritas$beginTarget(Supplier<String> label, GpuTextureView color, @Nullable GpuTextureView depth);

    /** Kora: what closing that RenderPass does (createRenderPass's counterpart, finishRenderPass). */
    void celeritas$endTarget();

    /**
     * Kora: binds a texture view and a sampler to a texture unit for the engine's own programs (the terrain's atlas at
     * unit 0, its lightmap at 2), with the view's levels applied to its texture, leaving the active unit at 0. The
     * terrain pass did this through GlStateManager itself; since docs/vulkan/PHASE3.md it asks the encoder, whose
     * counterpart on Kora's Vulkan device is Kora's.
     */
    void celeritas$bindTexture(int unit, GpuTextureView view, GpuSampler sampler);

    /** Kora: unbinds the texture and the sampler at a unit, leaving the active unit at 0. */
    void celeritas$unbindTexture(int unit);

    /**
     * Kora: the name the engine's LWJGL service knows a Blaze3D texture by (OpenGL's own name; on Kora's Vulkan device,
     * one its layer gives it), or 0 where it has none. The GPU culler reads the terrain's depth through it.
     */
    int celeritas$textureName(GpuTexture texture);
}
