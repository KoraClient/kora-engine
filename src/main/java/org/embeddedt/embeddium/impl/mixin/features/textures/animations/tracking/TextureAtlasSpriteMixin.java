package org.embeddedt.embeddium.impl.mixin.features.textures.animations.tracking;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.embeddedt.embeddium.api.render.texture.SpriteUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Kora: whatever reads a sprite's coordinates is about to draw it (particles, an entity's fire, the GUI's sprites, a
 * model part through vanilla's sprite wrapper), so it is marked as seen and keeps animating (upstream's tracking,
 * ported to 1.21.11; SpriteAnimationStateMixin).
 */
@Mixin(TextureAtlasSprite.class)
public abstract class TextureAtlasSpriteMixin {
    @ModifyReturnValue(method = "getU0", at = @At("RETURN"))
    private float celeritas$markActive(float u0) {
        SpriteUtil.markSpriteActive((TextureAtlasSprite) (Object) this);
        return u0;
    }

    @ModifyReturnValue(method = "getU", at = @At("RETURN"))
    private float celeritas$markActiveInterpolated(float u) {
        SpriteUtil.markSpriteActive((TextureAtlasSprite) (Object) this);
        return u;
    }
}
