package org.embeddedt.embeddium.impl.blaze3d;

import com.mojang.blaze3d.pipeline.RenderPipeline;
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
}
