package org.embeddedt.embeddium.impl.mixin.core;

import org.embeddedt.embeddium.impl.Celeritas;
import net.minecraft.client.Minecraft;
import net.minecraft.util.profiling.ProfilerFiller;
import org.embeddedt.embeddium.impl.render.frame.RenderAheadManager;
import org.embeddedt.embeddium.impl.util.ProfilerUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(Minecraft.class)
public class MinecraftClientMixin {
    @Unique
    private final RenderAheadManager celeritas$renderAheadManager = new RenderAheadManager();

    /**
     * We run this at the beginning of the frame (except for the first frame) to give the previous frame plenty of time
     * to render on the GPU. This allows us to stall on ClientWaitSync for less time.
     * <p>
     * Kora: argument injectors on runTick's parameter (handed back unchanged), not @Injects, which allocated a
     * CallbackInfo at the start and the end of every frame (CLAUDE.md decision 5).
     */
    @ModifyVariable(method = "runTick", at = @At("HEAD"), argsOnly = true)
    private boolean preRender(boolean tick) {
        ProfilerFiller profiler = ProfilerUtil.get();
        profiler.push("wait_for_gpu");

        this.celeritas$renderAheadManager.startFrame(Celeritas.options().advanced.cpuRenderAheadLimit);

        profiler.pop();
        return tick;
    }

    @ModifyVariable(method = "runTick", at = @At("RETURN"), argsOnly = true)
    private boolean postRender(boolean tick) {
        this.celeritas$renderAheadManager.endFrame();
        return tick;
    }
}
