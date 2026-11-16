package org.embeddedt.embeddium.impl.gl.sync;

import org.lwjgl.opengl.GL32;
import org.taumc.celeritas.lwjgl.MemoryStack;

import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;


import java.nio.IntBuffer;

public class GlFence {
    private final long id;
    private boolean disposed;

    public GlFence(long id) {
        this.id = id;
    }

    public boolean isCompleted() {
        this.checkDisposed();

        // Kora: a wait with no timeout and no flush, which answers at once, instead of glGetSynci with a memory stack
        // frame and a buffer per poll (CLAUDE.md decision 3: no glGet* and no allocations per frame).
        int result = LWJGL.glClientWaitSync(this.id, 0, 0L);

        return result == GL32.GL_ALREADY_SIGNALED || result == GL32.GL_CONDITION_SATISFIED;
    }

    public void delete() {
        LWJGL.glDeleteSync(this.id);
        this.disposed = true;
    }

    private void checkDisposed() {
        if (this.disposed) {
            throw new IllegalStateException("Fence object has been disposed");
        }
    }
}
