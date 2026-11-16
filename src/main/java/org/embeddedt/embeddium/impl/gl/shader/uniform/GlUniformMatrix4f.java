package org.embeddedt.embeddium.impl.gl.shader.uniform;

import org.lwjgl.opengl.GL30;
import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

import org.joml.Matrix4fc;
import org.taumc.celeritas.lwjgl.MemoryStack;

import java.nio.FloatBuffer;

public class GlUniformMatrix4f extends GlUniform<Matrix4fc>  {
    public GlUniformMatrix4f(int index) {
        super(index);
    }

    @Override
    public void set(Matrix4fc value) {
        // Kora: the render thread's scratch buffer instead of a memory stack frame and a new FloatBuffer per upload.
        FloatBuffer buf = UniformScratch.floats(16);
        value.get(buf);

        LWJGL.glUniformMatrix4fv(this.index, false, buf);
    }
}
