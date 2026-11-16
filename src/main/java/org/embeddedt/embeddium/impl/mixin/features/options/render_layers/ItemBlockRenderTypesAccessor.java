package org.embeddedt.embeddium.impl.mixin.features.options.render_layers;

import net.minecraft.client.renderer.ItemBlockRenderTypes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Kora: whether leaves draw as cutout (the Cutout Leaves option), as upstream read it on 1.21.11 (a0c0a9e4f). */
@Mixin(ItemBlockRenderTypes.class)
public interface ItemBlockRenderTypesAccessor {
    @Accessor("cutoutLeaves")
    static boolean celeritas$areLeavesFancy() {
        throw new AssertionError();
    }
}
