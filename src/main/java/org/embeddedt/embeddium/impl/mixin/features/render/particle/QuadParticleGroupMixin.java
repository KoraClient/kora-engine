package org.embeddedt.embeddium.impl.mixin.features.render.particle;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.particle.QuadParticleGroup;
import net.minecraft.client.particle.SingleQuadParticle;
import org.embeddedt.embeddium.impl.render.CeleritasWorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(QuadParticleGroup.class)
public class QuadParticleGroupMixin {
    // Particles in sections the engine found hidden (occluded) aren't extracted, on top of vanilla's frustum test.
    // Kora: a value injector on the frustum test's result, reading the particle from its local (upstream wraps the call,
    // and MixinExtras' Operation boxes the arguments into an array per particle).
    @ModifyExpressionValue(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/culling/Frustum;pointInFrustum(DDD)Z"))
    private boolean celeritas$checkSectionVisibility(boolean inFrustum, @Local SingleQuadParticle particle) {
        if (!inFrustum) {
            return false;
        }

        var renderer = CeleritasWorldRenderer.instanceNullable();

        return renderer == null || renderer.isPointVisible(particle.x, particle.y, particle.z);
    }
}
