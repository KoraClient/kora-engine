package org.embeddedt.embeddium.impl.gl.shader.uniform;

import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;

/**
 * Kora: native memory the uniform uploads fill and hand to OpenGL, allocated once and kept, instead of a memory stack
 * frame and a new FloatBuffer per upload (each upload took a stack wrapper and a buffer object, several times per draw;
 * CLAUDE.md decision 3). Uniforms are only set on the render thread, which owns this buffer; it grows for longer arrays.
 */
final class UniformScratch {
    private static FloatBuffer floats = MemoryUtil.memAllocFloat(64);

    private UniformScratch() {
    }

    /** {@return the scratch buffer, cleared, with its limit at count} */
    static FloatBuffer floats(int count) {
        FloatBuffer buf = floats;
        if (buf.capacity() < count) {
            MemoryUtil.memFree(buf);
            buf = floats = MemoryUtil.memAllocFloat(Math.max(count, buf.capacity() * 2));
        }
        buf.clear();
        buf.limit(count);
        return buf;
    }
}
