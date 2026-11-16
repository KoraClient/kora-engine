package org.embeddedt.embeddium.impl.gl.shader.uniform;

import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

import org.joml.Matrix3f;
import org.taumc.celeritas.lwjgl.MemoryStack;

import java.nio.FloatBuffer;

public class GlUniformMatrix3f extends GlUniform<Matrix3f> {
    public GlUniformMatrix3f(int index) {
        super(index);
    }

    @Override
    public void set(Matrix3f value) {
        // Kora: the render thread's scratch buffer instead of a memory stack frame and a new FloatBuffer per upload.
        FloatBuffer buf = UniformScratch.floats(12);
        value.get(buf);

        LWJGL.glUniformMatrix3fv(this.index, false, buf);
    }
}
