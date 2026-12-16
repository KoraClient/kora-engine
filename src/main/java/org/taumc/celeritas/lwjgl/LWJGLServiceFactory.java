package org.taumc.celeritas.lwjgl;

/**
 * Kora: a service that wraps or replaces the engine's {@link LWJGLService}, registered through ServiceLoader in
 * {@code META-INF/services/org.taumc.celeritas.lwjgl.LWJGLServiceFactory} and chosen by {@link LWJGLServiceProvider}
 * (engine/README.md). Asked once, as the engine first calls OpenGL; a factory's class should load nothing it doesn't
 * need until it's chosen.
 */
public interface LWJGLServiceFactory {
    /** Above 0 to be chosen, the highest winning; 0 or less leaves the default as it is. */
    int priority();

    /**
     * Whether {@link #create} is given the default service to wrap. A service that replaces OpenGL altogether (Kora's
     * Vulkan layer, docs/vulkan/PHASE3.md) answers false: the default's construction reads the OpenGL context's
     * capabilities, and there is no context to read.
     */
    default boolean wrapsDefault() {
        return true;
    }

    /** The service the engine calls, given the default it would have called (null where {@link #wrapsDefault} isn't). */
    LWJGLService create(LWJGLService defaultService);
}
