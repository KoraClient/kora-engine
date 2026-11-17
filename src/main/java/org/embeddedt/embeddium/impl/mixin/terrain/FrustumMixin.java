package org.embeddedt.embeddium.impl.mixin.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.culling.Frustum;
import org.embeddedt.embeddium.impl.render.viewport.Viewport;
import org.embeddedt.embeddium.impl.render.viewport.ViewportProvider;
import org.embeddedt.embeddium.impl.render.viewport.frustum.SimpleFrustum;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(Frustum.class)
public class FrustumMixin implements ViewportProvider {
    @Shadow
    @Final
    private FrustumIntersection intersection;

    @Shadow
    private double camX, camY, camZ;

    /**
     * Kora: the frustum's view-projection matrix (projection times the camera's rotation, without its position), which
     * the engine's raster occlusion culling draws its occluders with. Upstream passes it for the versions before 26.1,
     * not for the later code this port follows, so the raster never ran here (docs/PHASE2.md 2).
     */
    @Shadow
    @Final
    private Matrix4f matrix;

    /**
     * Kora: the render thread's viewports, handed out in turn instead of one allocated per frame (CLAUDE.md decision 3).
     * The terrain pass makes one per frame and gives it to that frame's searches, which the next frame joins before
     * starting its own (SimpleWorldRenderer.setupTerrain); with three in turn, none is refilled while a search may
     * still read it.
     */
    @Unique
    private static final Viewport[] celeritas$viewports = new Viewport[3];
    @Unique
    private static int celeritas$nextViewport;

    @Override
    public Viewport sodium$createViewport() {
        if (!RenderSystem.isOnRenderThread()) {
            return new Viewport(new SimpleFrustum(this.intersection), new Vector3d(this.camX, this.camY, this.camZ), this.matrix);
        }

        int index = celeritas$nextViewport;
        celeritas$nextViewport = (index + 1) % celeritas$viewports.length;

        Viewport viewport = celeritas$viewports[index];
        if (viewport == null) {
            viewport = new Viewport(new SimpleFrustum(this.intersection), new Vector3d(this.camX, this.camY, this.camZ), this.matrix);
            celeritas$viewports[index] = viewport;
            return viewport;
        }

        return viewport.set(((SimpleFrustum) viewport.getFrustum()).set(this.intersection), this.camX, this.camY, this.camZ,
                this.matrix);
    }
}
