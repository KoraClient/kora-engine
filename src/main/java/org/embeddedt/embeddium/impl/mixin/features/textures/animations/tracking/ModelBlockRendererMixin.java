package org.embeddedt.embeddium.impl.mixin.features.textures.animations.tracking;

import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import org.embeddedt.embeddium.api.render.texture.SpriteUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Kora: blocks drawn outside the terrain (falling blocks, moving pistons, blocks in a minecart or an enderman's hands,
 * block displays) mark each quad's sprite as seen, so an animated one keeps animating (upstream's tracking, ported to
 * 1.21.11; SpriteAnimationStateMixin). Value injectors on the quad passed to the vertex consumer, in both of vanilla's
 * paths: the lit one (putQuadData) and the flat one (renderModel's quad list).
 */
@Mixin(ModelBlockRenderer.class)
public abstract class ModelBlockRendererMixin {
    @ModifyArg(method = "putQuadData", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/renderer/block/model/BakedQuad;[FFFFF[II)V"), index = 1)
    private BakedQuad celeritas$markSprite(BakedQuad quad) {
        SpriteUtil.markSpriteActive(quad.sprite());
        return quad;
    }

    @ModifyArg(method = "renderQuadList", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/renderer/block/model/BakedQuad;FFFFII)V"), index = 1)
    private static BakedQuad celeritas$markSpriteFlat(BakedQuad quad) {
        SpriteUtil.markSpriteActive(quad.sprite());
        return quad;
    }
}
