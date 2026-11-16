package org.embeddedt.embeddium.impl.gl.compat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.fog.FogData;
import org.embeddedt.embeddium.impl.gl.shader.ShaderBindingContext;
import org.embeddedt.embeddium.impl.gl.shader.uniform.GlUniformFloat;
import org.embeddedt.embeddium.impl.gl.shader.uniform.GlUniformFloat4v;
import org.embeddedt.embeddium.impl.mixin.terrain.GameRendererAccessor;
import org.embeddedt.embeddium.impl.render.chunk.fog.FogService;
import org.embeddedt.embeddium.impl.render.chunk.shader.ChunkShaderComponent;
import org.embeddedt.embeddium.impl.render.chunk.shader.ChunkShaderEnvironment;
import org.joml.Vector4f;

import java.util.Collection;
import java.util.List;

public class FogHelper implements FogService {
    public static final FogHelper INSTANCE = new FogHelper();

    /**
     * Kora: on 1.21.11 the frame's fog lives in the GameRenderer's FogRenderer, which FogRendererMixin captures each
     * frame (26.1 keeps it in the camera's render state instead). As upstream had it on 1.21.11 (a0c0a9e4f).
     */
    public interface FogDataGetter {
        FogData celeritas$getLastFogData();
        Vector4f celeritas$getLastFogColor();
    }

    private static FogDataGetter fogRenderer() {
        return (FogDataGetter) ((GameRendererAccessor) Minecraft.getInstance().gameRenderer).celeritas$getFogRenderer();
    }

    private static FogData fogData() {
        return fogRenderer().celeritas$getLastFogData();
    }

    /** Kora: one array refilled per call (every caller reads it right away), not a new one per frame. */
    private final float[] fogColor = new float[4];

    @Override
    public float getFogEnd() {
        return fogData().renderDistanceEnd;
    }

    @Override
    public float getFogStart() {
        return fogData().renderDistanceStart;
    }

    @Override
    public float getFogDensity() {
        throw new UnsupportedOperationException();
    }

    @Override
    public int getFogShapeIndex() {
        return 1; // TODO
    }

    @Override
    public float getFogCutoff() {
        return getFogEnd();
    }

    @Override
    public float[] getFogColor() {
        var colorVec = fogRenderer().celeritas$getLastFogColor();
        float[] color = this.fogColor;
        color[0] = colorVec.x;
        color[1] = colorVec.y;
        color[2] = colorVec.z;
        color[3] = colorVec.w;
        return color;
    }

    @Override
    public ChunkShaderComponent.Factory<?> getFogMode() {
        return PostmodernFogComponent.FACTORY;
    }

    private static class PostmodernFogComponent implements ChunkShaderComponent {
        private static final ChunkShaderComponent.Factory<PostmodernFogComponent> FACTORY = new ChunkShaderComponent.Factory<>() {
            @Override
            public PostmodernFogComponent create(ShaderBindingContext context, ChunkShaderEnvironment environment) {
                return new PostmodernFogComponent(context);
            }

            @Override
            public Collection<String> getDefines() {
                return List.of("USE_FOG", "USE_FOG_POSTMODERN");
            }
        };

        private final GlUniformFloat4v uFogColor;
        private final GlUniformFloat uRenderDistFogStart, uRenderDistFogEnd, uEnvFogStart, uEnvFogEnd;

        public PostmodernFogComponent(ShaderBindingContext context) {
            this.uFogColor = context.bindUniform("u_FogColor", GlUniformFloat4v::new);
            this.uRenderDistFogStart = context.bindUniform("u_RenderDistFogStart", GlUniformFloat::new);
            this.uRenderDistFogEnd = context.bindUniform("u_RenderDistFogEnd", GlUniformFloat::new);
            this.uEnvFogStart = context.bindUniform("u_EnvFogStart", GlUniformFloat::new);
            this.uEnvFogEnd = context.bindUniform("u_EnvFogEnd", GlUniformFloat::new);
        }

        @Override
        public void setup() {
            this.uFogColor.set(FogHelper.INSTANCE.getFogColor());
            var data = FogHelper.fogData();
            this.uRenderDistFogStart.set(data.renderDistanceStart);
            this.uRenderDistFogEnd.set(data.renderDistanceEnd);
            this.uEnvFogStart.set(data.environmentalStart);
            this.uEnvFogEnd.set(data.environmentalEnd);
        }
    }
}
