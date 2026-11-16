package org.embeddedt.embeddium.impl;

import net.minecraft.client.Minecraft;



import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;


import org.embeddedt.embeddium.api.EmbeddiumConstants;
import org.embeddedt.embeddium.impl.loader.common.EarlyLoaderServices;
import org.embeddedt.embeddium.impl.render.CeleritasWorldRenderer;
import org.embeddedt.embeddium.impl.render.ShaderModBridge;
import org.embeddedt.embeddium.impl.util.MixinAuditUtil;
import org.embeddedt.embeddium.impl.util.PlatformUtil;
import org.embeddedt.embeddium.impl.util.ResourceLocationUtil;
import org.embeddedt.embeddium.impl.util.sodium.FlawlessFrames;
import org.embeddedt.embeddium.impl.commands.DevCommands;
import org.embeddedt.embeddium.impl.gui.SodiumGameOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;

public class Celeritas  implements ClientModInitializer 
{
    public static final String MODID = EmbeddiumConstants.MODID;
    public static String MODNAME = EmbeddiumConstants.MODNAME;

    private static final Logger LOGGER = LoggerFactory.getLogger(MODNAME);
    private static SodiumGameOptions CONFIG = loadConfig();

    private static String MOD_VERSION;

    @Override
    public void onInitializeClient() {
        // Kora: nothing to set up when the engine is off (Sodium or VulkanMod installed, -Dkora.engine=false).
        if (!org.embeddedt.embeddium.impl.util.KoraEngineSwitch.ENABLED) {
            return;
        }
        MOD_VERSION = FabricLoader.getInstance().getModContainer(MODID).orElseThrow().getMetadata().getVersion().toString();
        FlawlessFrames.onClientInitialization();

        if (Boolean.getBoolean("embeddium.auditAndExit")) {
            MixinAuditUtil.auditAndExit();
        }
    }

    public static SodiumGameOptions options() {
        if (CONFIG == null) {
            throw new IllegalStateException("Config not yet available");
        }

        return CONFIG;
    }

    public static Logger logger() {
        if (LOGGER == null) {
            throw new IllegalStateException("Logger not yet available");
        }

        return LOGGER;
    }

    private static SodiumGameOptions loadConfig() {
        try {
            return SodiumGameOptions.load();
        } catch (Exception e) {
            LOGGER.error("Failed to load configuration file", e);
            LOGGER.error("Using default configuration file in read-only mode");

            var config = new SodiumGameOptions();
            config.setReadOnly();

            return config;
        }
    }

    public static void restoreDefaultOptions() {
        CONFIG = SodiumGameOptions.defaults();

        try {
            CONFIG.writeChanges();
        } catch (IOException e) {
            throw new RuntimeException("Failed to write config file", e);
        }
    }

    public static String getVersion() {
        if (MOD_VERSION == null) {
            throw new NullPointerException("Mod version hasn't been populated yet");
        }

        return MOD_VERSION;
    }

    public static boolean canUseVanillaVertices() {
        return !Celeritas.options().performance.useCompactVertexFormat;
    }

    public static boolean canApplyTranslucencySorting() {
        return Celeritas.options().performance.useTranslucentFaceSorting && !ShaderModBridge.isNvidiumEnabled();
    }

    public static boolean areGraphicsFancy() {
        return Minecraft.getInstance().options.cutoutLeaves().get();
    }
}