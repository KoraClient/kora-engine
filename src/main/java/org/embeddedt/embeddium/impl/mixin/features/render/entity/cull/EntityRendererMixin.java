package org.embeddedt.embeddium.impl.mixin.features.render.entity.cull;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.embeddedt.embeddium.impl.render.CeleritasWorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin {
    // KORA: the renderer's shadow radius, for the box that must hold what the entity draws (CeleritasWorldRenderer).
    @Shadow
    protected float shadowRadius;

    // An entity whose culling box is in the frustum but only in sections the engine found hidden (occluded) isn't drawn.
    // Kora: a value injector on the first frustum test (the entity's own box, held in a local) instead of upstream's
    // wrapper on all three, whose Operation boxes the arguments into an array per entity per frame. The two leash tests
    // stay vanilla's, which can only draw more than upstream would, never less than vanilla. Kora: the renderer's shadow
    // radius goes with it, and the occlusion culling's verdict (EntityOcclusion) is taken here too.
    @ModifyExpressionValue(method = "shouldRender", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/culling/Frustum;isVisible(Lnet/minecraft/world/phys/AABB;)Z", ordinal = 0))
    private boolean celeritas$checkSectionVisibility(boolean inFrustum, @Local(argsOnly = true) Entity entity, @Local(ordinal = 0) AABB box) {
        if (!inFrustum) {
            return false;
        }

        var renderer = CeleritasWorldRenderer.instanceNullable();

        return renderer == null || renderer.isEntityVisible(entity, box, this.shadowRadius);
    }
}
