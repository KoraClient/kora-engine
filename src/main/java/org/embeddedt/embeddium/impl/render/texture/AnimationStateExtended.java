package org.embeddedt.embeddium.impl.render.texture;

/**
 * Kora: what the engine adds to vanilla's {@code SpriteContents.AnimationState}: the sprite it animates, so it can ask
 * whether the sprite was drawn since the last tick (SpriteContentsExtended).
 */
public interface AnimationStateExtended {
    void celeritas$setSprite(SpriteContentsExtended sprite);
}
