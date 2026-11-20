package org.embeddedt.embeddium.impl.gl.device;

import org.embeddedt.embeddium.impl.gl.buffer.GlBuffer;
import org.embeddedt.embeddium.impl.gl.tessellation.GlIndexType;
import org.embeddedt.embeddium.impl.gl.tessellation.GlPrimitiveType;

public interface DrawCommandList extends AutoCloseable {
    void multiDrawElementsBaseVertex(DirectMultiDrawBatch batch, GlPrimitiveType primitiveType, GlIndexType indexType);

    void multiDrawElementsIndirect(GlBuffer indirectBuffer, int count, GlPrimitiveType primitiveType, GlIndexType indexType);

    /**
     * Kora: draws the commands of the bound draw-indirect buffer from {@code offset} bytes in, as many as the bound
     * parameter buffer holds at {@code countOffset} (at most {@code maxCount}): GPU occlusion culling's draw lists, whose
     * length the GPU writes. Needs OpenGL 4.6 or ARB_indirect_parameters.
     */
    void multiDrawElementsIndirectCount(long offset, long countOffset, int maxCount, int stride, GlPrimitiveType primitiveType, GlIndexType indexType);

    void endTessellating();

    void flush();

    @Override
    default void close() {
        this.flush();
    }
}
