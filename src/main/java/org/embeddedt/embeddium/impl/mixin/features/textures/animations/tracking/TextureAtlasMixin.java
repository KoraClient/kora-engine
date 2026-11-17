package org.embeddedt.embeddium.impl.mixin.features.textures.animations.tracking;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.embeddedt.embeddium.api.render.texture.SpriteUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Kora: a sprite looked up by name is about to be drawn (a material resolved at render time), so it is marked as seen
 * and keeps animating (upstream's tracking, ported to 1.21.11; SpriteAnimationStateMixin).
 */
@Mixin(TextureAtlas.class)
public abstract class TextureAtlasMixin {
    @ModifyReturnValue(method = "getSprite", at = @At("RETURN"))
    private TextureAtlasSprite celeritas$markActive(TextureAtlasSprite sprite) {
        SpriteUtil.markSpriteActive(sprite);
        return sprite;
    }
}
