package org.embeddedt.embeddium.impl.util;

import net.fabricmc.loader.api.FabricLoader;

/**
 * Kora: the engine's switches decided once at startup, from Fabric's mod list and Kora's dev flags. They live here
 * because the mixin classes must hold no static state: a static field with an initializer in LevelRendererMixin kept
 * Mixin from applying that mixin's instance field initializers, and the game crashed on the first frame.
 */
public final class KoraFlags {
    /**
     * Mods that inject into {@code ChunkSectionsToRender.renderGroup}, the call the engine's terrain draw replaces: with
     * one loaded, vanilla's renderGroup runs on the engine's empty section list before each group is drawn
     * (LevelRendererMixin). Distant Horizons draws its fade between its far terrain and the real chunks there.
     */
    public static final boolean CALL_RENDER_GROUP = FabricLoader.getInstance().isModLoaded("distanthorizons");

    /**
     * The terrain's targets stay bound when the terrain ends, as Kora keeps vanilla's render passes' (Kora's
     * FramebufferBinds); {@code -Dkora.fbo=false} binds framebuffer 0 as vanilla does (GlCommandEncoderMixin).
     */
    public static final boolean KEEP_FRAMEBUFFER = !"false".equals(System.getProperty("kora.fbo"));

    /**
     * {@code -Dkora.framepacing.debug=true}: the render-ahead limit's waits timed (RenderAheadManager), for Kora's log of
     * each second (Frame pacing, docs/framepacing/PHASE0.md).
     */
    public static final boolean FRAME_PACING_DEBUG = Boolean.getBoolean("kora.framepacing.debug");

    private KoraFlags() {
    }
}
