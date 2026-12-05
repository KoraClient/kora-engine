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

    // Kora: any other thread extracting particles gets one of its own, made once (Kora's particle threads extract
    // particles that override extract() through it, a quaternion per particle otherwise).
    @Unique
    private static final ThreadLocal<Quaternionf> celeritas$threadRotation = ThreadLocal.withInitial(Quaternionf::new);

    // Kora: a redirect of the allocation itself (a value injector would still allocate).
    @Redirect(method = "extract", at = @At(value = "NEW", target = "()Lorg/joml/Quaternionf;", remap = false))
    private Quaternionf celeritas$useScratchRotation() {
        return (RenderSystem.isOnRenderThread() ? celeritas$scratchRotation : celeritas$threadRotation.get()).identity();
    }
}
