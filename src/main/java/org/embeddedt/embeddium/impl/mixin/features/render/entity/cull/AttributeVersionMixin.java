package org.embeddedt.embeddium.impl.mixin.features.render.entity.cull;

import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.CullInputs;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * KORA: an entity's kept scale (CullInputs) is read anew once any attribute map changes. Every change of a value in a map
 * goes through its instance's setDirty, whose consumer for an instance the map holds is the map's onAttributeModified
 * (getInstance makes each with it; the defaults an AttributeSupplier holds throw if changed): counted there, for every
 * map, client and server alike. A value injector on its argument: per change only.
 */
@Mixin(AttributeMap.class)
public abstract class AttributeVersionMixin implements CullInputs.Watched {
    @ModifyVariable(method = "onAttributeModified", at = @At("HEAD"), argsOnly = true)
    private AttributeInstance kora$attributesChanged(AttributeInstance instance) {
        CullInputs.attributesChanged();
        return instance;
    }
}
