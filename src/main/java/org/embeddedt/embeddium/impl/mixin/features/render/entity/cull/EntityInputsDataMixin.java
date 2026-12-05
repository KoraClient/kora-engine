package org.embeddedt.embeddium.impl.mixin.features.render.entity.cull;

import net.minecraft.network.syncher.SyncedDataHolder;
import net.minecraft.network.syncher.SynchedEntityData;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.CullInputs;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.EntityCullData;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * KORA: an entity's kept inputs to the culling test (CullInputs) are read anew once its synched data changes. Every value
 * changes through DataItem.setValue, called by set (only for a value that differs, or forced) and assignValue (a
 * packet's values); the flags kept on the entity are cleared there. A value injector on the value set: per change only.
 */
@Mixin(SynchedEntityData.class)
public abstract class EntityInputsDataMixin implements CullInputs.Watched {
    @Shadow
    @Final
    private SyncedDataHolder entity;

    @ModifyArg(method = {"set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V", "assignValue"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/network/syncher/SynchedEntityData$DataItem;setValue(Ljava/lang/Object;)V"))
    private Object kora$inputsChanged(Object value) {
        if (this.entity instanceof EntityCullData data) {
            data.kora$inputsChanged();
        }

        return value;
    }
}
