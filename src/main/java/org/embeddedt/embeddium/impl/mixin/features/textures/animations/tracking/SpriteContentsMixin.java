package org.embeddedt.embeddium.impl.mixin.features.textures.animations.tracking;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.embeddedt.embeddium.impl.render.texture.AnimationStateExtended;
import org.embeddedt.embeddium.impl.render.texture.SpriteContentsExtended;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Kora: a sprite remembers whether something drew it since the last animation tick (upstream's tracking, ported to
 * 1.21.11), and each of its animation states learns which sprite it animates.
 */
@Mixin(SpriteContents.class)
public abstract class SpriteContentsMixin implements SpriteContentsExtended {
    @Shadow
    @Final
    private SpriteContents.@Nullable AnimatedTexture animatedTexture;

    @Unique
    private boolean celeritas$active;

    @Override
    public boolean celeritas$hasAnimation() {
        return this.animatedTexture != null;
    }

    @Override
    public void celeritas$markActive() {
        this.celeritas$active = true;
    }

    @Override
    public boolean celeritas$takeActive() {
        boolean active = this.celeritas$active;
        this.celeritas$active = false;
        return active;
    }

    // Once per atlas load: the state the atlas animates this sprite with gets a reference back to it.
    @ModifyReturnValue(method = "createAnimationState", at = @At("RETURN"))
    private SpriteContents.@Nullable AnimationState celeritas$bindState(SpriteContents.@Nullable AnimationState state) {
        if (state != null) {
            ((AnimationStateExtended) state).celeritas$setSprite(this);
        }
        return state;
    }
}
