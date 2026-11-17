package org.embeddedt.embeddium.api.render.texture;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.embeddedt.embeddium.impl.render.texture.SpriteContentsExtended;
import org.jetbrains.annotations.Nullable;

public class SpriteUtil {
    // Kora: upstream's tracking on 1.21.11 (mixin.features.textures.animations.tracking); the import had left these two
    // as stubs, so every animated sprite was drawn into its atlas on every tick, as vanilla does.
    public static void markSpriteActive(@Nullable TextureAtlasSprite sprite) {
        if (sprite != null && sprite.contents() instanceof SpriteContentsExtended contents) {
            contents.celeritas$markActive();
        }
    }

    public static boolean hasAnimation(TextureAtlasSprite sprite) {
        return sprite != null && sprite.contents() instanceof SpriteContentsExtended contents && contents.celeritas$hasAnimation();
    }
}
