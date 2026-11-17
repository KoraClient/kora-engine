package org.embeddedt.embeddium.impl.mixin.features.textures.animations.tracking;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.embeddedt.embeddium.impl.Celeritas;
import org.embeddedt.embeddium.impl.render.texture.AnimationStateExtended;
import org.embeddedt.embeddium.impl.render.texture.SpriteContentsExtended;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Kora: an animated sprite is drawn into its atlas only on the ticks after something drew it (the engine's
 * {@code animate_only_visible_textures}, on by default). 1.21.11 animates sprites on the GPU: each client tick,
 * TextureAtlas opens a render pass per mip level and draws every sprite whose frame changed, and every interpolated
 * one, which cost the render thread about 0.35 ms and the GPU 0.2 ms per tick in the terrain scenes (docs/PHASE2.md 3).
 * Every state still ticks as vanilla's does, so a sprite's frame is always vanilla's; a sprite nobody drew skips only
 * the drawing, and is drawn on the first tick after it is seen again (the frame it should show, even if it didn't
 * change on that tick). Upstream (pre-1.21.11, CPU uploads) kept the frame counters the same way.
 */
@Mixin(SpriteContents.AnimationState.class)
public abstract class SpriteAnimationStateMixin implements AnimationStateExtended {
    @Unique
    private SpriteContentsExtended celeritas$sprite;

    /** Ticked at least once: the atlas's first upload, before any tick, draws as vanilla does. */
    @Unique
    private boolean celeritas$ticked;

    /** Whether the sprite was seen is settled for this tick (its mark is taken once; the atlas asks again per mip level). */
    @Unique
    private boolean celeritas$decided;

    /** Something drew the sprite between the last tick and this one. */
    @Unique
    private boolean celeritas$seen;

    /** A change was skipped while nobody drew the sprite: draw it when it's seen again. */
    @Unique
    private boolean celeritas$stale;

    /** This tick draws a stale sprite whose frame didn't change: drawToAtlas takes its blit path all the same. */
    @Unique
    private boolean celeritas$redraw;

    @Override
    public void celeritas$setSprite(SpriteContentsExtended sprite) {
        this.celeritas$sprite = sprite;
    }

    // A new tick: tick() looks its frame up once per call, so a variable injector on that local starts the tick's
    // decision afresh (decision 5: no @Inject on a per-tick path).
    @ModifyVariable(method = "tick", at = @At("STORE"), ordinal = 0)
    private SpriteContents.FrameInfo celeritas$startTick(SpriteContents.FrameInfo frameInfo) {
        this.celeritas$ticked = true;
        this.celeritas$decided = false;
        this.celeritas$redraw = false;
        return frameInfo;
    }

    // Whether the sprite was seen is settled once per tick; the answer itself follows vanilla's on every call, so a draw
    // asked for outside the tick (anything that sets a frame and redraws the atlas, as the bench's frozen shots do) is
    // drawn for a sprite seen at the last tick, and remembered as stale for one that wasn't.
    @ModifyReturnValue(method = "needsToDraw", at = @At("RETURN"))
    private boolean celeritas$onlyWhenSeen(boolean needsToDraw) {
        if (!this.celeritas$ticked || this.celeritas$sprite == null || !Celeritas.options().performance.animateOnlyVisibleTextures) {
            return needsToDraw;
        }

        if (!this.celeritas$decided) {
            this.celeritas$decided = true;
            this.celeritas$seen = this.celeritas$sprite.celeritas$takeActive();

            if (this.celeritas$seen) {
                this.celeritas$redraw = this.celeritas$stale && !needsToDraw;
                this.celeritas$stale = false;
            }
        }

        if (this.celeritas$seen) {
            return needsToDraw || this.celeritas$redraw;
        }

        this.celeritas$stale |= needsToDraw;
        return false;
    }

    // drawToAtlas picks the blit pipeline only for a frame that changed this tick (isDirty); a stale sprite drawn again
    // takes it too, with the frame it is on.
    @ModifyExpressionValue(method = "drawToAtlas", at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/texture/SpriteContents$AnimationState;isDirty:Z"))
    private boolean celeritas$redrawStale(boolean isDirty) {
        return isDirty || this.celeritas$redraw;
    }
}
