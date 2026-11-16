package org.embeddedt.embeddium.impl.mixin.features.render.particle;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.particle.SingleQuadParticle;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(SingleQuadParticle.class)
public class SingleQuadParticleMixin {
    // The rotation extract() builds is read into the render state right away (extractRotatedQuad copies its four
    // components), so on the render thread, where particles are extracted, one quaternion serves every particle.
    @Unique
    private static final Quaternionf celeritas$scratchRotation = new Quaternionf();

    // Kora: a redirect of the allocation itself (a value injector would still allocate), and only on the render thread,
    // in case a mod extracts particles elsewhere.
    @Redirect(method = "extract", at = @At(value = "NEW", target = "()Lorg/joml/Quaternionf;", remap = false))
    private Quaternionf celeritas$useScratchRotation() {
        return RenderSystem.isOnRenderThread() ? celeritas$scratchRotation.identity() : new Quaternionf();
    }
}
