package org.embeddedt.embeddium.impl.util;

import net.fabricmc.loader.api.FabricLoader;

/**
 * Kora: whether the engine runs at all, decided once before any mixin applies. It steps aside for Sodium (which then
 * draws the world, with Iris for shaders) and for VulkanMod (which replaces OpenGL), and turns off with
 * -Dkora.engine=false for comparisons. Off, the engine applies no mixin and initializes nothing; Kora's own code reads
 * the same switch.
 */
public final class KoraEngineSwitch {
    public static final boolean SODIUM = FabricLoader.getInstance().isModLoaded("sodium");
    public static final boolean VULKAN_MOD = FabricLoader.getInstance().isModLoaded("vulkanmod");
    public static final boolean DISABLED_BY_FLAG = "false".equals(System.getProperty("kora.engine"));

    public static final boolean ENABLED = !SODIUM && !VULKAN_MOD && !DISABLED_BY_FLAG;

    private KoraEngineSwitch() {
    }

    public static String describe() {
        if (ENABLED) {
            return "on";
        }
        if (VULKAN_MOD) {
            return "off (VulkanMod installed)";
        }
        if (SODIUM) {
            return "off (Sodium installed: Sodium draws the world)";
        }
        return "off (-Dkora.engine=false)";
    }
}
