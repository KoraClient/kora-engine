package org.embeddedt.embeddium.impl.render.chunk.shader;

import org.embeddedt.embeddium.impl.gl.shader.ShaderConstants;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.render.chunk.terrain.sampling.TerrainSampling;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.VertexFetchMode;
import org.embeddedt.embeddium.impl.util.KoraFlags;

import java.util.List;

public record ChunkShaderOptions(List<ChunkShaderComponent.Factory<?>> components, TerrainRenderPass pass, TerrainSampling sampling) {

    public ShaderConstants constants() {
        ShaderConstants.Builder constants = ShaderConstants.builder();
        for (var component : components) {
            constants.addAll(component.getDefines());
        }

        if (this.pass.supportsFragmentDiscard()) {
            constants.add("USE_FRAGMENT_DISCARD");
        }

        if (this.pass.hasNoLightmap()) {
            constants.add("CELERITAS_NO_LIGHTMAP");
        }

        if (this.pass.vertexFetchMode() == VertexFetchMode.PULLED) {
            constants.add("USE_VERTEX_PULLING");
        }

        constants.addAll(pass.extraDefines());

        // Kora: vanilla's position arithmetic (KoraFlags.VANILLA_TRANSFORM); a program it reaches takes u_CameraOffset
        if (KoraFlags.VANILLA_TRANSFORM) {
            constants.add("KORA_VANILLA_TRANSFORM");
        }

        // Kora: vanilla's sampling of the atlas (KoraFlags.VANILLA_SAMPLING); only the emulated filters read it
        if (KoraFlags.VANILLA_SAMPLING) {
            constants.add("KORA_VANILLA_SAMPLING");
        }

        // Kora: terrain.fsh's arithmetic in its order, the visibility and cutoff flat (KoraFlags.VANILLA_ORDER)
        if (KoraFlags.VANILLA_ORDER) {
            constants.add("KORA_VANILLA_ORDER");
        }

        // Kora: gl_Position without upstream's invariant qualifier, as vanilla's terrain.vsh (KoraFlags.terrainInvariant)
        if (!KoraFlags.terrainInvariant()) {
            constants.add("KORA_NO_INVARIANT");
        }

        this.sampling.addDefines(constants);

        var vertexType = pass.vertexType();
        var primitiveType = pass.primitiveType();

        vertexType.getDefines().forEach(constants::add);
        constants.addAll(primitiveType.getDefines());

        return constants.build();
    }
}
