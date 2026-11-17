package org.embeddedt.embeddium.impl.mixin.features.textures.animations.tracking;

import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.ItemRenderer;
import org.embeddedt.embeddium.api.render.texture.SpriteUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Kora: an item's quads carry their coordinates baked in, so drawing an item (held, dropped, in a frame, in the GUI,
 * which redraws an animated item every frame) marks each quad's sprite as seen, and an animated one keeps animating
 * (upstream's tracking, ported to 1.21.11; SpriteAnimationStateMixin). A value injector on the quad passed to the
 * vertex consumer (decision 5).
 */
@Mixin(ItemRenderer.class)
public abstract class ItemRendererMixin {
    @ModifyArg(method = "renderQuadList", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/renderer/block/model/BakedQuad;FFFFII)V"), index = 1)
    private static BakedQuad celeritas$markSprite(BakedQuad quad) {
        SpriteUtil.markSpriteActive(quad.sprite());
        return quad;
    }
}
