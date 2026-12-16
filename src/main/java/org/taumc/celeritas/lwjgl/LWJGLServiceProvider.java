package org.taumc.celeritas.lwjgl;

import org.embeddedt.embeddium.impl.Celeritas;

import java.util.Iterator;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/**
 * Loads LWJGLService via ServiceLoader, picking highest priority.
 *
 * Kora: upstream's code picks by reflection, LWJGL3Service where LWJGL 3's GL11C loads and LWJGL2Service elsewhere,
 * whatever this comment says. That stays the default, and the highest-priority {@link LWJGLServiceFactory} registered
 * through ServiceLoader with a priority above 0 may wrap or replace it (engine/README.md): Kora's count of the engine's
 * calls, and Kora's Vulkan layer in its Vulkan mode. With none above 0 the default runs, as upstream's.
 */
public final class LWJGLServiceProvider {
    public static final LWJGLService LWJGL = createInstance();
    public static final int POINTER_SIZE = LWJGL.getPointerSize();
    public static final long NULL = 0L;

    private LWJGLServiceProvider() {}

    static LWJGLService constructInstance(String className) {
        try {
            var clz = Class.forName(className);
            var method = clz.getDeclaredMethod("create");
            return (LWJGLService)method.invoke(null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static LWJGLService createInstance() {
        LWJGLService service;
        try {
            Class.forName("org.lwjgl.opengl.GL11C");
            service = constructInstance("org.taumc.celeritas.lwjgl.lwjgl3.LWJGL3Service");
        } catch (ClassNotFoundException e) {
            service = constructInstance("org.taumc.celeritas.lwjgl.lwjgl2.LWJGL2Service");
        }
        LWJGLServiceFactory chosen = null;
        int chosenPriority = 0;
        Iterator<LWJGLServiceFactory> factories = ServiceLoader.load(LWJGLServiceFactory.class, LWJGLServiceProvider.class.getClassLoader()).iterator();
        while (true) {
            try {
                if (!factories.hasNext()) break;
                LWJGLServiceFactory factory = factories.next();
                int priority = factory.priority();
                if (priority > chosenPriority) {
                    chosen = factory;
                    chosenPriority = priority;
                }
            } catch (ServiceConfigurationError | RuntimeException | LinkageError e) {
                Celeritas.logger().warn("An LWJGL service factory couldn't be loaded: {}", e.toString());
            }
        }
        if (chosen == null) return service;
        Celeritas.logger().info("The engine's OpenGL calls go through {}", chosen.getClass().getName());
        return chosen.create(service);
    }
}
