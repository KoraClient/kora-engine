package org.embeddedt.embeddium.impl.compatibility.environment;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL11C;

import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

public record GLContextInfo(String vendor, String renderer, String version) {
    @Nullable
    public static GLContextInfo create() {
        // Kora: through the engine's service (docs/vulkan/PHASE3.md), as the rest of its OpenGL calls.
        String vendor = LWJGL.glGetString(GL11C.GL_VENDOR);
        String renderer = LWJGL.glGetString(GL11C.GL_RENDERER);
        String version = LWJGL.glGetString(GL11C.GL_VERSION);

        if (vendor == null || renderer == null || version == null) {
            return null;
        }

        return new GLContextInfo(vendor, renderer, version);
    }
}
