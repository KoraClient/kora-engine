package org.embeddedt.embeddium.impl.util;

import net.fabricmc.loader.api.FabricLoader;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.opengl.GL11C;

import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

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

    /**
     * The terrain's sub-draws merged across sections where a section's run picks up at the vertex where the previous
     * command ends, on a renderer without the GPU culler (the 3.3 path): the same primitives in the same order, in fewer
     * sub-draws of the driver's multi-draw (BatchAssembler; the Close prompt's step 8, docs/close/PHASE1.md 9).
     * {@code -Dkora.engine.mergeDraws=true}; off by default, one command per section run as upstream, since window 5's
     * shot check failed (on the switch's own launch) and its count found at most 0.13% of the sub-draws merged
     * (docs/close/PHASE1.md 18.6).
     */
    public static final boolean MERGE_DRAWS = Boolean.getBoolean("kora.engine.mergeDraws");

    /**
     * {@code -Dkora.engine.drawStats=true}: the unsorted terrain passes' draws and builds counted, logged once a second
     * (DrawStats). For the checks only.
     */
    public static final boolean DRAW_STATS = Boolean.getBoolean("kora.engine.drawStats");

    /**
     * The sections' fade-in ages worked out and uploaded for a region only while one of its sections may still be fading
     * in (a second past vanilla's Chunk Fade time since its newest section loaded), the saturated ages left in place
     * otherwise: the fragment shader clamps every age at the fade time, so an older section draws as a saturated one does
     * (DefaultChunkShaderInterface; the Close prompt's step 8, docs/close/PHASE1.md 9).
     * {@code -Dkora.engine.fadeAges=false}: worked out for 30 seconds after the region's newest section loaded, as before.
     */
    public static final boolean FADE_AGES = !"false".equals(System.getProperty("kora.engine.fadeAges"));

    /**
     * The batch a region's storage last found or stored kept in a field beside the batch cache's map, with its key, so a
     * frame's lookup with the same key reads the field (SectionRenderDataStorage; the Close prompt's step 8,
     * docs/close/PHASE1.md 9). {@code -Dkora.engine.lastBatch=false}: every lookup through the map, as upstream.
     */
    public static final boolean LAST_BATCH = !"false".equals(System.getProperty("kora.engine.lastBatch"));

    /**
     * How long, in nanoseconds, the terrain search's thread spins for the next search before it parks, and the render
     * thread for a search's end before it parks (SearchHandoff): a parked thread runs again only some tens of microseconds
     * after it's unparked, once on each side a frame, which at a few thousand frames a second is about what the render
     * thread waits for the search (the Close prompt's step 8, docs/close/PHASE1.md 11).
     * {@code -Dkora.engine.searchSpin=<microseconds>}: 100 by default on eight processors or more, none under eight (as
     * the particles' threads, where a spinning thread would take a processor the others want); 0 or false parks at once,
     * as before.
     */
    public static final long SEARCH_SPIN_NANOS = searchSpinNanos();

    /**
     * The terrain search reaches the sections vanilla's does (OcclusionCuller): a chunk whose distance from the camera's,
     * less one chunk on each axis, is under the render distance (vanilla's {@code ChunkTrackingView.isInViewDistance}),
     * and no more sections up or down than the render distance, where upstream stops at a circle of the render distance
     * in blocks. The ring between them lies wholly past the render distance's fog, so vanilla draws it in the fog's color,
     * which shows wherever it stands against the sky, as a town floating above the frozen shots' garden does behind a
     * cloud (the Close prompt's section 3, docs/close/PHASE1.md 13). {@code -Dkora.engine.vanillaDistance=false}: the
     * circle, as upstream.
     */
    public static final boolean VANILLA_DISTANCE = !"false".equals(System.getProperty("kora.engine.vanillaDistance"));

    /**
     * A vertex's color is vanilla's to the bit (ChunkColorWriter.VANILLA): each channel
     * {@code floor((shade * (channel / 255.0F)) * 255.0F)} in floats, as {@code VertexConsumer.putBulkData} and
     * {@code LiquidBlockRenderer.vertex} have it, where upstream multiplies in integers and rounds up
     * ({@code ((channel * (int) (shade * 255)) + 255) >> 8}): a level apart on 53.5% of the channel values and shades
     * vanilla's lighting makes (5,888 pairs), though never on an untinted face.
     * A fluid's sides also take the level's shade for UP times their own, as vanilla's do (the Nether's 0.9). The Close
     * prompt's section 3 (docs/close/PHASE1.md 13). {@code -Dkora.engine.vanillaColor=false}: upstream's arithmetic.
     */
    public static final boolean VANILLA_COLOR = !"false".equals(System.getProperty("kora.engine.vanillaColor"));

    /**
     * The terrain's vertex positions by vanilla's arithmetic (terrain.vsh): the vertex's position plus its section's
     * offset from the camera's block, a whole number of blocks and exact, then the camera's offset within its block,
     * {@code (float) (block - camera)} as vanilla's GlobalSettingsUniform makes it. Upstream added one float to the vertex:
     * the region's offset less the camera's fraction, the fraction first rounded to 1/65,536 of a block (CameraTransform's
     * precision modifier of 128 blocks, against seams its own sum would leave). The whole terrain sat up to 7.6e-6 blocks
     * from vanilla's on each axis (4.9e-6 with the eyes 1.62 above a whole block), each vertex rounded in another order
     * besides, so a pixel on an edge, a face's or a texel's, could take the other side's color. Only in the programs that
     * take the camera's offset (compiled with KORA_VANILLA_TRANSFORM: not a shader pack's). Close prompt, section 3
     * (docs/close/PHASE1.md 13.5). {@code -Dkora.engine.vanillaTransform=false}: upstream's.
     */
    public static final boolean VANILLA_TRANSFORM = !"false".equals(System.getProperty("kora.engine.vanillaTransform"));

    /**
     * A fluid's quads as vanilla's LiquidBlockRenderer writes them: the top face always split from its north-west corner
     * to its south-east one, where upstream picked the diagonal by the corners' heights (on a flowing surface whose
     * corners aren't in one plane, another surface); each side's vertices in vanilla's order, its back face in reverse,
     * so it's split along vanilla's diagonal too; and a south or east side's inset as vanilla sums it,
     * {@code (s + 1.0F) - 0.001F}, where upstream's {@code s + (1.0F - 0.001F)} can land a last bit away. Kora had already
     * taken out upstream's other choice of diagonal, by the corners' light (BlockRenderer's reorienting). Sections are
     * built with it, so no frame draws more. Close prompt, section 3 (docs/close/PHASE1.md 13.6).
     * {@code -Dkora.engine.vanillaFluid=false}: upstream's.
     */
    public static final boolean VANILLA_FLUID = !"false".equals(System.getProperty("kora.engine.vanillaFluid"));

    /**
     * The block atlas sampled as 1.21.11's terrain.fsh samples it, in the programs drawing vanilla's look (compiled with
     * KORA_VANILLA_SAMPLING; not a shader pack's): its RGSS reads each of its four taps from the two levels around its
     * level of detail and blends them in the shader, and its nearest filter has no limit on its footprint. Upstream read
     * each tap once at a fractional level, the sampler blending the two at the texture unit's precision, the level worked
     * out in another order, and its nearest texel's read shortened a footprint longer than the padding: with RGSS on (the
     * frozen shots' Texture Filtering), every shot was a level apart from vanilla's on thousands of pixels of far
     * terrain, and a leaf's alpha crossed the cutout's threshold on the other side on some (window 6's V,
     * docs/close/PHASE1.md 19).
     * {@code -Dkora.engine.vanillaSampling=false}: upstream's.
     */
    public static final boolean VANILLA_SAMPLING = !"false".equals(System.getProperty("kora.engine.vanillaSampling"));

    /**
     * The terrain's fragment arithmetic as 1.21.11's terrain.fsh does it, in the programs drawing vanilla's look (compiled
     * with KORA_VANILLA_ORDER): the sample times the vertex color, the fade's mix of all four channels with the fog's
     * color by the section's visibility, the cutout's test on that color's alpha, then the fog; the visibility and the
     * cutout's threshold each one value for the whole draw (flat), as vanilla's ChunkVisibility and ALPHA_CUTOUT are, the
     * visibility exactly 1 once the section has faded in. Upstream tested the sample's alpha first, mixed three channels
     * by a visibility worked out from the section's age in the fragment shader, and interpolated the threshold across the
     * triangle: NVIDIA's compiler folded that division into the mix, and every pixel came out a last bit from vanilla's,
     * a level apart after rounding at a few a frame (TerrainCheck, both programs drawn side by side from the same inputs:
     * the same to the bit with it, on 3.3 and 4.6; docs/close/PHASE1.md 22).
     * {@code -Dkora.engine.vanillaOrder=false}: upstream's.
     */
    public static final boolean VANILLA_ORDER = !"false".equals(System.getProperty("kora.engine.vanillaOrder"));

    /**
     * A quad whose normal lies along no axis (a rotated element's face: a lectern's top board) lit with smooth lighting
     * as vanilla's {@code ModelBlockRenderer} lights it: by the axis nearest its normal, from the block's own plane, each
     * vertex weighted across the face (SmoothLightPipeline#applyRotatedFace; where, VANILLA_CORNERS), as the engine has
     * lit every other face since the engine prompt's Phase 2 (AoFaceData). Upstream blended the occlusion of each axis
     * the normal has a part of, a quarter of it the brightest, and the frozen shots' four lecterns came out up to 9
     * levels brighter than vanilla's (window 7's A, docs/close/PHASE1.md 20). Sections are built with it, so no frame
     * draws more.
     * {@code -Dkora.engine.vanillaRotated=false}: upstream's.
     */
    public static final boolean VANILLA_ROTATED = !"false".equals(System.getProperty("kora.engine.vanillaRotated"));

    /**
     * A partial face lit with smooth lighting by its own bounds, as vanilla's {@code ModelBlockRenderer} weights it
     * ({@code faceShape}, not clamped to the block): each vertex weighted within those bounds (where, VANILLA_CORNERS),
     * past the block's edges too, and the result clamped after (SmoothLightPipeline#vanillaCornerWeights); a face that
     * reaches every edge (vanilla's {@code facePartial} false) takes its corners' values unweighted. Upstream clamped
     * each vertex to the block first, so an element that reaches out of its block (an extended piston's arm, 4 texels
     * into the base) was lit as if it ended at the block's edge: the frozen shots' piston arms 2 to 3 levels darker than
     * vanilla's (window 7's A, docs/close/PHASE1.md 20). Sections are built with it, so no frame draws more.
     * {@code -Dkora.engine.vanillaBounds=false}: upstream's clamp.
     */
    public static final boolean VANILLA_BOUNDS = !"false".equals(System.getProperty("kora.engine.vanillaBounds"));

    /**
     * With VANILLA_BOUNDS and VANILLA_ROTATED, each vertex of a face weighted at the corner of the face's bounds that
     * vanilla's {@code ModelBlockRenderer} gives its index (FaceInfo's order, which its AdjacencyInfo's weights and its
     * AmbientVertexRemap follow), not where the vertex lies (SmoothLightPipeline#vanillaCornerWeights). They're the same
     * point on every face whose vertices lie at its bounds' corners in FaceInfo's order, which is every face but two
     * kinds, both a lectern's board's: its two sides, turned 22.5 degrees about the axis across them, whose corners lie
     * on their bounds' edges; and its top and underside on a lectern turned east, south or west, as FaceBakery winds no
     * face of an element with a rotation of its own into FaceInfo's order (recalculateWinding) and the blockstate's turn
     * moves those faces' vertices round to other corners. Window 8's V left both 2 levels from vanilla's on the frozen
     * shots' lecterns (docs/close/PHASE1.md 22). Sections are built with it, so no frame draws more.
     * {@code -Dkora.engine.vanillaCorners=false}: where the vertex lies, as window 8's build had it.
     */
    public static final boolean VANILLA_CORNERS = !"false".equals(System.getProperty("kora.engine.vanillaCorners"));

    /**
     * A change to a section the engine has no section for yet drops the builders' copy of it as well
     * (RenderSectionManager#scheduleSectionForRebuild, ClonedChunkSectionCache). A column gets its sections only once
     * it and its eight neighbors hold blocks and light (ChunkTracker), but a neighbor's build copies it into the cache
     * before that, and the copy was dropped only through a section of the engine's: a block placed or light changed
     * there in between was read from the old copy by every later build beside it, for as long as builds kept reading
     * it, and the section beside it showed the old blocks' occlusion or light until its next change. Vanilla copies the
     * sections anew for each frame's builds. The frozen shots' `frames` puts its stone blocks up while the garden loads
     * after `hidden`: in 4 of about 71 of Kora's launches the middle block's face lacked its neighbor's occlusion,
     * a quarter brighter at its edge, and in none of vanilla's (docs/close/PHASE1.md 22). A dropped copy is made again
     * at the next build that reads it. {@code -Dkora.engine.freshCopies=false}: the copy kept, as upstream.
     */
    public static final boolean FRESH_COPIES = !"false".equals(System.getProperty("kora.engine.freshCopies"));

    /**
     * {@code -Dkora.engine.freshCopies.debug=true}: the changes to sections the engine has no section for yet, and of
     * them those whose copy the builders' cache held (dropped with FRESH_COPIES, kept without), logged once a second
     * (FreshCopies). For the checks.
     */
    public static final boolean FRESH_COPIES_DEBUG = Boolean.getBoolean("kora.engine.freshCopies.debug");

    /**
     * Whether the terrain's vertex shader declares {@code gl_Position} {@code invariant}, as upstream has it against
     * z-fighting between its solid and cutout programs (a cutout block's opaque quads are drawn in the solid pass, its
     * overlays in the cutout pass, in the same plane). Vanilla's terrain.vsh declares no such thing, and NVIDIA computes
     * the same expression to another last bit with it: drawn in a hidden context, vanilla's position and projection with
     * the qualifier put 310,602 of 1,412,239 pixels' texture coordinates apart from the same without it, and 391,358
     * pixels' derivatives (RGSS's level and blend), on 3.3 and 4.6 alike, where the same program drawn twice, and with
     * the cutout program's extra output, put none apart (window 7's A: thousands of pixels a level apart on the frozen
     * shots' terrain, rows on floors and columns on walls; docs/close/PHASE1.md 20).
     * <p>
     * By default none on NVIDIA's driver, where that check proved the solid and cutout programs' positions the same
     * without it (the programs compiled with KORA_NO_INVARIANT, as vanilla's are), and upstream's qualifier on any other,
     * where nothing has proved them so. {@code -Dkora.engine.invariant=true}: the qualifier on every driver;
     * {@code =false}: on none. Decided once, at the first program's compile, on the render thread.
     */
    public static boolean terrainInvariant() {
        int decided = terrainInvariant;

        if (decided < 0) {
            String value = System.getProperty("kora.engine.invariant");
            // Through the service (docs/vulkan/PHASE3.md): Kora's Vulkan layer names its device's vendor as OpenGL would.
            String vendor = LWJGL.glGetString(GL11C.GL_VENDOR);
            boolean invariant;

            if ("true".equals(value)) {
                invariant = true;
            } else if ("false".equals(value)) {
                invariant = false;
            } else {
                invariant = vendor == null || !(vendor.startsWith("NVIDIA") || vendor.contains("0x10de"));
            }

            terrainInvariant = decided = invariant ? 1 : 0;
            LogManager.getLogger("Kora").info("Kora: the terrain's gl_Position {} ({}, {})",
                    invariant ? "invariant, as upstream" : "without invariant, as vanilla's terrain.vsh",
                    vendor, value == null ? "by the driver" : "-Dkora.engine.invariant=" + value);
        }

        return decided == 1;
    }

    private static volatile int terrainInvariant = -1;

    private static long searchSpinNanos() {
        String value = System.getProperty("kora.engine.searchSpin");
        long micros = Runtime.getRuntime().availableProcessors() < 8 ? 0L : 100L;

        if ("false".equals(value)) {
            micros = 0L;
        } else if (value != null) {
            try {
                micros = Math.max(0L, Math.min(10_000L, Long.parseLong(value.trim())));
            } catch (NumberFormatException e) {
                // the default
            }
        }

        return micros * 1000L;
    }

    private KoraFlags() {
    }
}
