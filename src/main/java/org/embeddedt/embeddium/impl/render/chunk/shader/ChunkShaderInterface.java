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

    default void setSectionAges(long timestamp, long[] loadTimes) {

    }

    /** Kora: as {@link #setSectionAges(long, long[])}, with the region's newest load time, so a program can skip ages it already holds. */
    default void setSectionAges(long timestamp, long[] loadTimes, long newestLoadTime) {
        this.setSectionAges(timestamp, loadTimes);
    }
}
