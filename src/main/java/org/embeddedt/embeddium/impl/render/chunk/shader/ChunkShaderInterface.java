package org.embeddedt.embeddium.impl.render.chunk.shader;

import org.embeddedt.embeddium.impl.gl.tessellation.GlPrimitiveType;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.joml.Matrix4fc;

public interface ChunkShaderInterface {
    void setupState(TerrainRenderPass pass);
    default void restoreState() {}
    GlPrimitiveType getPrimitiveType();
    void setProjectionMatrix(Matrix4fc matrix);
    void setModelViewMatrix(Matrix4fc matrix);
    void setRegionOffset(float x, float y, float z);
    void setTextureSlot(ChunkShaderTextureSlot slot, int val);

    /**
     * Kora: whether the program adds the camera's offset within its block after the region's whole-block offset, as
     * vanilla does (KoraFlags.VANILLA_TRANSFORM): then the region offset is the region's from the camera's block, exact.
     */
    default boolean takesCameraOffset() {
        return false;
    }

    /** Kora: the camera's offset within its block, (float) (block - camera), for a program that takes it. */
    default void setCameraOffset(float x, float y, float z) {
    }

    default void setSectionAges(long timestamp, long[] loadTimes) {

    }

    /** Kora: as {@link #setSectionAges(long, long[])}, with the region's newest load time, so a program can skip ages it already holds. */
    default void setSectionAges(long timestamp, long[] loadTimes, long newestLoadTime) {
        this.setSectionAges(timestamp, loadTimes);
    }
}
