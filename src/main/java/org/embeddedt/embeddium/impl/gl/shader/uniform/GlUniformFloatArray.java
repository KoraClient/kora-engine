package org.embeddedt.embeddium.impl.gl.shader.uniform;

import org.taumc.celeritas.lwjgl.MemoryStack;
import org.lwjgl.opengl.GL30;
import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;


import java.nio.FloatBuffer;

public class GlUniformFloatArray extends GlUniform<float[]> {
    public GlUniformFloatArray(int index) {
        super(index);
    }

    @Override
    public void set(float[] value) {
        // Kora: the render thread's scratch buffer instead of a memory stack frame and a new FloatBuffer per upload.
        FloatBuffer buf = UniformScratch.floats(value.length);
        buf.put(value, 0, value.length);
        buf.flip();

        LWJGL.glUniform1fv(this.index, buf);
    }

    public void set(FloatBuffer value) {
        LWJGL.glUniform1fv(this.index, value);
    }
}
