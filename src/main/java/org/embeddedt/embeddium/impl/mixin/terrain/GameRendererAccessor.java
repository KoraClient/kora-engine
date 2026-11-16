package org.embeddedt.embeddium.impl.mixin.terrain;

import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Kora: the FogRenderer that FogHelper reads the frame's fog from, as upstream had it on 1.21.11 (a0c0a9e4f). */
@Mixin(GameRenderer.class)
public interface GameRendererAccessor {
    @Accessor("fogRenderer")
    FogRenderer celeritas$getFogRenderer();
}
