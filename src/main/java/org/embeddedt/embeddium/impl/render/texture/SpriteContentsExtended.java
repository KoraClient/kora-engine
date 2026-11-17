package org.embeddedt.embeddium.impl.render.texture;

/**
 * Kora: what the engine adds to vanilla's {@code SpriteContents} (mixin.features.textures.animations.tracking), so an
 * animated sprite is drawn into its atlas only on the ticks after something drew it (the engine's
 * {@code animate_only_visible_textures}, upstream's tracking ported to 1.21.11's sprite animation on the GPU).
 */
public interface SpriteContentsExtended {
    /** Whether the sprite has an animation (vanilla's {@code animatedTexture}). */
    boolean celeritas$hasAnimation();

    /** Something drew the sprite this frame: a visible section, an item, a particle, the GUI. */
    void celeritas$markActive();

    /** Whether the sprite was marked since the last call; clears the mark. */
    boolean celeritas$takeActive();
}
