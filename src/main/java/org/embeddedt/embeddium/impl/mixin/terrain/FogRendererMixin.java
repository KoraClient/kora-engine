package org.embeddedt.embeddium.impl.mixin.terrain;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.embeddedt.embeddium.impl.gl.compat.FogHelper;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Kora: keeps the frame's fog for the terrain shader (FogHelper), as upstream did on 1.21.11 (a0c0a9e4f), but with a
 * variable and a return-value injector instead of two @Injects: setupFog runs every frame, and an @Inject allocates
 * its callback info each time.
 */
@Mixin(FogRenderer.class)
public class FogRendererMixin implements FogHelper.FogDataGetter {
    @Unique
    private FogData celeritas$lastFogData = new FogData();
    @Unique
    private Vector4f celeritas$lastFogColor = new Vector4f();

    @Override
    public FogData celeritas$getLastFogData() {
        return celeritas$lastFogData;
    }

    @Override
    public Vector4f celeritas$getLastFogColor() {
        return celeritas$lastFogColor;
    }

    /** The FogData setupFog fills this frame, kept as it's stored (setupFog fills it in place afterwards). */
    @ModifyVariable(method = "setupFog", at = @At("STORE"), ordinal = 0)
    private FogData celeritas$captureFogData(FogData fogData) {
        this.celeritas$lastFogData = fogData;
        return fogData;
    }

    /** The fog colour setupFog returns. */
    @ModifyReturnValue(method = "setupFog", at = @At("RETURN"))
    private Vector4f celeritas$captureFogColor(Vector4f color) {
        this.celeritas$lastFogColor = color;
        return color;
    }
}
