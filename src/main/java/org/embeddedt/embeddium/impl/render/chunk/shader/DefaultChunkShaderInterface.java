package org.embeddedt.embeddium.impl.render.chunk.shader;

import org.embeddedt.embeddium.impl.gl.shader.ShaderBindingContext;
import org.embeddedt.embeddium.impl.gl.shader.uniform.GlUniformFloat3v;
import org.embeddedt.embeddium.impl.gl.shader.uniform.GlUniformFloatArray;
import org.embeddedt.embeddium.impl.gl.shader.uniform.GlUniformInt;
import org.embeddedt.embeddium.impl.gl.shader.uniform.GlUniformMatrix4f;
import org.embeddedt.embeddium.impl.gl.tessellation.GlPrimitiveType;
import org.embeddedt.embeddium.impl.render.chunk.compile.sorting.QuadPrimitiveType;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.VertexFetchGenerator;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.VertexFetchMode;
import org.embeddedt.embeddium.impl.util.KoraFlags;
import org.joml.Matrix4fc;
import org.taumc.celeritas.lwjgl.MemoryStack;
import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

import java.nio.FloatBuffer;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * A forward-rendering shader program for chunks.
 */
public class DefaultChunkShaderInterface implements ChunkShaderInterface {
    private static final long MAX_CHUNK_AGE = TimeUnit.SECONDS.toMillis(30);

    private final Map<ChunkShaderTextureSlot, GlUniformInt> uniformTextures;

    private final GlUniformMatrix4f uniformModelViewMatrix;
    private final GlUniformMatrix4f uniformProjectionMatrix;
    private final GlUniformFloat3v uniformRegionOffset;
    // Kora: the camera's offset within its block, in the programs compiled with KORA_VANILLA_TRANSFORM, else null
    private final GlUniformFloat3v uniformCameraOffset;
    private final GlUniformFloatArray uniformChunkAges;

    // The additional shader components used by this program in order to setup the appropriate GL state
    private final List<? extends ChunkShaderComponent> components;

    private GlPrimitiveType primitiveType;

    // Kora: the section ages' upload buffer, kept (render thread only; the program lives as long as the renderer).
    private FloatBuffer sectionAges;

    // Kora: whether celeritas_ChunkAges holds the maximum age for every section, as set by the last call.
    private boolean agesSaturated;

    private static final long MAX_CHUNK_AGE_NANOS = TimeUnit.MILLISECONDS.toNanos(MAX_CHUNK_AGE);

    // Kora: the margin past the fade-in's time before a region's ages are left saturated (fadingNanos).
    private static final long FADE_MARGIN_MILLIS = 1000L;

    // Kora: how long after a region's newest section loaded its ages are worked out and uploaded (fadingNanos).
    private final long fadingNanos;

    public DefaultChunkShaderInterface(ShaderBindingContext context, ChunkShaderOptions options, ChunkShaderEnvironment environment) {
        this.uniformModelViewMatrix = context.bindUniform("u_ModelViewMatrix", GlUniformMatrix4f::new);
        this.uniformProjectionMatrix = context.bindUniform("u_ProjectionMatrix", GlUniformMatrix4f::new);
        this.uniformRegionOffset = context.bindUniform("u_RegionOffset", GlUniformFloat3v::new);
        this.uniformCameraOffset = context.bindUniformIfPresent("u_CameraOffset", GlUniformFloat3v::new);
        this.uniformChunkAges = context.bindUniformIfPresent("celeritas_ChunkAges", GlUniformFloatArray::new);

        this.uniformTextures = new EnumMap<>(ChunkShaderTextureSlot.class);
        this.uniformTextures.put(ChunkShaderTextureSlot.BLOCK, context.bindUniform("u_BlockTex", GlUniformInt::new));
        if (!options.pass().hasNoLightmap()) {
            this.uniformTextures.put(ChunkShaderTextureSlot.LIGHT, context.bindUniform("u_LightTex", GlUniformInt::new));
        }
        if (options.pass().vertexFetchMode() == VertexFetchMode.PULLED) {
            this.uniformTextures.put(ChunkShaderTextureSlot.VERTEX_DATA, context.bindUniform(VertexFetchGenerator.VERTEX_DATA_SAMPLER, GlUniformInt::new));
        }

        var edgeMaskUniform = context.bindUniformIfPresent("u_AtlasEdgeMask", GlUniformInt::new);
        if (edgeMaskUniform != null) {
            this.uniformTextures.put(ChunkShaderTextureSlot.ATLAS_EDGE_MASK, edgeMaskUniform);
        }

        this.components = options.components().stream().map(c -> c.create(context, environment)).toList();

        this.fadingNanos = fadingNanos(options.pass());
    }

    /**
     * Kora: the fragment shader fades a section in by {@code clamp(v_ChunkAgeMs, 0, CHUNK_FADE_IN_DURATION_MS)} (with
     * KoraFlags.VANILLA_ORDER, the vertex shader's visibility, exactly 1 from that bound on), so from the fade's time on
     * every age gives the clamp's bound, exactly, the saturated {@link #MAX_CHUNK_AGE} as much as a section's own age.
     * Once a region's newest section is a second past it (every age interpolated well past the bound), its ages can stay
     * saturated (KoraFlags.FADE_AGES); without the fade, or with the switch off, they're worked out until
     * {@link #MAX_CHUNK_AGE}, as before. The time is the define the pass's programs are compiled with.
     */
    private static long fadingNanos(TerrainRenderPass pass) {
        String fade = pass.extraDefines().get("CHUNK_FADE_IN_DURATION_MS");

        if (!KoraFlags.FADE_AGES || fade == null) {
            return MAX_CHUNK_AGE_NANOS;
        }

        try {
            long millis = Math.max(0L, Long.parseLong(fade.trim()));
            return TimeUnit.MILLISECONDS.toNanos(Math.min(MAX_CHUNK_AGE, millis + FADE_MARGIN_MILLIS));
        } catch (NumberFormatException e) {
            return MAX_CHUNK_AGE_NANOS;
        }
    }

    @Deprecated // the shader interface should not modify pipeline state
    public void setupState(TerrainRenderPass pass) {
        if (pass.primitiveType() == QuadPrimitiveType.DIRECT) {
            primitiveType = GlPrimitiveType.QUADS;
        } else if (pass.primitiveType() == QuadPrimitiveType.TRIANGULATED) {
            primitiveType = GlPrimitiveType.TRIANGLES;
        } else {
            throw new IllegalArgumentException("Unknown primitive type");
        }

        for (var c : this.components) {
            c.setup();
        }
    }

    @Override
    public GlPrimitiveType getPrimitiveType() {
        return primitiveType;
    }

    public void setProjectionMatrix(Matrix4fc matrix) {
        this.uniformProjectionMatrix.set(matrix);
    }

    public void setModelViewMatrix(Matrix4fc matrix) {
        this.uniformModelViewMatrix.set(matrix);
    }

    public void setRegionOffset(float x, float y, float z) {
        this.uniformRegionOffset.set(x, y, z);
    }

    @Override
    public boolean takesCameraOffset() {
        return this.uniformCameraOffset != null;
    }

    @Override
    public void setCameraOffset(float x, float y, float z) {
        if (this.uniformCameraOffset != null) {
            this.uniformCameraOffset.set(x, y, z);
        }
    }

    public void setTextureSlot(ChunkShaderTextureSlot slot, int val) {
        var uniform = this.uniformTextures.get(slot);

        if (uniform != null) {
            uniform.setInt(val);
        }
    }

    @Override
    public void setSectionAges(long timestamp, long[] loadTimes) {
        var uniform = this.uniformChunkAges;

        if (uniform != null) {
            // Kora: one native buffer kept for the program, instead of a memory stack frame and a new FloatBuffer per
            // region and pass (CLAUDE.md decision 3).
            FloatBuffer buf = this.agesBuffer(loadTimes.length);
            long ptr = LWJGL.memAddress(buf);
            for (long loadTime : loadTimes) {
                LWJGL.memPutFloat(ptr, (float) Math.min(MAX_CHUNK_AGE, (timestamp - loadTime) / (1000000L)));
                ptr += 4;
            }
            uniform.set(buf);
            this.agesSaturated = false;
        }
    }

    /**
     * Kora: as {@link #setSectionAges(long, long[])}, knowing the region's newest load time. When even that section is
     * past fading in ({@link #fadingNanos}), every age draws as the maximum, so the program's array is set to it once and
     * left as it is for the regions drawn after with the same: in a settled view, nearly all of them. Without this, every
     * region in every pass worked out and uploaded its 256 ages each frame (twice for the opaque passes with GPU culling).
     */
    @Override
    public void setSectionAges(long timestamp, long[] loadTimes, long newestLoadTime) {
        var uniform = this.uniformChunkAges;

        if (uniform == null) {
            return;
        }

        if (timestamp - newestLoadTime < this.fadingNanos) {
            this.setSectionAges(timestamp, loadTimes);
            return;
        }

        if (this.agesSaturated) {
            return;
        }

        FloatBuffer buf = this.agesBuffer(loadTimes.length);
        long ptr = LWJGL.memAddress(buf);
        for (int i = 0; i < loadTimes.length; i++) {
            LWJGL.memPutFloat(ptr, (float) MAX_CHUNK_AGE);
            ptr += 4;
        }
        uniform.set(buf);
        this.agesSaturated = true;
    }

    private FloatBuffer agesBuffer(int length) {
        FloatBuffer buf = this.sectionAges;
        if (buf == null || buf.capacity() < length) {
            if (buf != null) {
                org.lwjgl.system.MemoryUtil.memFree(buf);
            }
            buf = this.sectionAges = org.lwjgl.system.MemoryUtil.memAllocFloat(length);
        }
        buf.clear();
        buf.limit(length);
        return buf;
    }
}
