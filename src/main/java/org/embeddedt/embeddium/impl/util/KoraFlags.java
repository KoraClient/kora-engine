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

    /**
     * The renderer started once per world change: {@code setLevel} gives the engine its new world (a renderer made for it)
     * and then calls {@code allChanged} itself, whose reload upstream answers with a second renderer at once, ten more
     * builder threads and every buffer made again (LevelRendererMixin; the World Changes prompt's 1.5,
     * docs/transitions/PHASE1.md). {@code -Dkora.engine.restartOnce=false} starts it twice, as upstream.
     */
    public static final boolean RESTART_ONCE = !"false".equals(System.getProperty("kora.engine.restartOnce"));

    /**
     * The uploads' staging buffer (16 MB of mapped client memory) kept for a world's whole stay, through renderer
     * restarts and world changes, instead of made with every renderer and deleted with it (SimpleWorldRenderer; the World
     * Changes prompt's 1.5, docs/transitions/PHASE1.md). {@code -Dkora.engine.keepStaging=false}: one per renderer.
     */
    public static final boolean KEEP_STAGING = !"false".equals(System.getProperty("kora.engine.keepStaging"));

    /**
     * An entity's answer from the section test kept with the sections its box covers and the published search it read
     * (SimpleWorldRenderer#isBoxVisible; the Reuse prompt's culling work kept, docs/reuse/PHASE1.md).
     * {@code -Dkora.engine.keptSections=false}: asked every frame, as upstream.
     */
    public static final boolean KEEP_SECTION_ANSWERS = !"false".equals(System.getProperty("kora.engine.keptSections"));

    /**
     * An entity's own inputs to the culling test (glowing, its name shown, its fire, its scale) kept on it until what they
     * read changes (CullInputs; the Close prompt's culling test, docs/close/PHASE1.md 3).
     * {@code -Dkora.engine.keptInputs=false}: asked every frame, as before.
     */
    public static final boolean KEEP_CULL_INPUTS = !"false".equals(System.getProperty("kora.engine.keptInputs"));

    /**
     * Kora's reuse compare ({@code -Dkora.reuse.compare=true}, decision 50): every kept section answer used is asked
     * again and a difference logged (SimpleWorldRenderer#isBoxVisible). For the checks only.
     */
    public static final boolean REUSE_COMPARE = Boolean.getBoolean("kora.reuse.compare");

    private KoraFlags() {
    }
}
