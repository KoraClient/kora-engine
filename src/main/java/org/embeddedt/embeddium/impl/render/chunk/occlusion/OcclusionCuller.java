package org.embeddedt.embeddium.impl.render.chunk.occlusion;

import grondag.bitraster.AbstractRasterizer;
import grondag.bitraster.PackedBox;
import org.embeddedt.embeddium.impl.common.util.MathUtil;
import org.embeddedt.embeddium.impl.render.chunk.LocalSectionIndex;
import org.embeddedt.embeddium.impl.render.chunk.PackedSectionMetadata;
import org.embeddedt.embeddium.impl.render.chunk.lists.RenderVisualsService;
import org.embeddedt.embeddium.impl.render.chunk.region.RenderRegion;
import org.embeddedt.embeddium.impl.render.viewport.CameraTransform;
import org.embeddedt.embeddium.impl.render.viewport.Viewport;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3ic;

import static org.embeddedt.embeddium.impl.common.util.MathUtil.nearestToZero;
import static org.embeddedt.embeddium.impl.render.chunk.occlusion.SectionLattice.DIR_MASK;
import static org.embeddedt.embeddium.impl.render.chunk.occlusion.SectionLattice.XYZ_STEP;
import static org.embeddedt.embeddium.impl.render.chunk.occlusion.SectionLattice.XYZ_SHIFT;
import static org.embeddedt.embeddium.impl.render.chunk.occlusion.SectionLattice.XYZ_LOCAL_MASK;

/**
 * Performs a visibility search over the installed cells of a
 * {@link SectionLattice}.
 *
 * <p>A search has three phases:
 * <ol>
 *   <li>prepare the reusable queue and the region cull cache;</li>
 *   <li>seed the search from the camera section, or scan the appropriate
 *       world-height plane when the camera is outside the world or unloaded;</li>
 *   <li>process the queue in traversal order, applying region/frustum and
 *       render-distance tests before expanding visible cells through the
 *       occlusion graph, reporting each processed cell directly to the {@link Visitor}.</li>
 * </ol>
 *
 * <p>Occlusion traversal accumulates the directions through which each cell
 * was reached, then asks {@link VisibilityEncoding} which outgoing directions
 * are possible. Expansion is additionally restricted to directions pointing
 * away from the camera, preventing paths from backtracking through the search
 * origin. If the camera is in an unloaded section, the search remains useful
 * as a frustum/render-distance scan but disables graph occlusion for that
 * search.
 *
 * <p>The queue is reused between searches. A single
 * invocation must run at a time, and the lattice's dimensions, coordinates,
 * installed membership, and metadata must remain stable until the invocation
 * completes. The owning {@code RenderListManager} provides that coordination.
 */
public class OcclusionCuller {
    private final SectionLattice lattice;
    private final int minSectionY, maxSectionY;

    // When stepping from a cell in dir, the neighbour is entered from the opposite face.
    static final int[] INCOMING = new int[GraphDirection.COUNT];
    private static final long X_OPPOSITE_FACE_PAIRS = (1L << VisibilityEncoding.bit(GraphDirection.WEST, GraphDirection.EAST))
            | (1L << VisibilityEncoding.bit(GraphDirection.EAST, GraphDirection.WEST));
    private static final long Y_OPPOSITE_FACE_PAIRS = (1L << VisibilityEncoding.bit(GraphDirection.DOWN, GraphDirection.UP))
            | (1L << VisibilityEncoding.bit(GraphDirection.UP, GraphDirection.DOWN));
    private static final long Z_OPPOSITE_FACE_PAIRS = (1L << VisibilityEncoding.bit(GraphDirection.NORTH, GraphDirection.SOUTH))
            | (1L << VisibilityEncoding.bit(GraphDirection.SOUTH, GraphDirection.NORTH));

    /*
     * The visibility-field extraction mask (VisibilityEncoding.EVERYTHING/PackedSectionMetadata.VISIBILITY_MASK)
     * minus the straight-through face pairs for axes that the selector index marks as non-dominant camera
     * directions. Precomputing this reduces the amount of conditional logic needed in the hot path.
     */
    static final long[] ANGLE_REFINEMENT_MASKS = new long[8];

    // Fixed-point sub-section resolution for the angle refinement's axis comparisons.
    private static final int ANGLE_SHIFT = 8;

    /**
     * Kora: for a search whose result is drawn from a camera up to a block away, the angle refinement drops a
     * straight-through connection only when its axis falls short of the dominant one by more than two blocks (in the
     * refinement's units, a block is {@code (1 << ANGLE_SHIFT) / 16}): each of the two offsets compared can change by a
     * block. Zero for a search drawn from its own camera, as upstream.
     */
    private static final int LATER_FRAME_ANGLE_SLACK = 2 * ((1 << ANGLE_SHIFT) / 16);

    private int angleSlack;

    private static final int DOWN_BIT = 1 << GraphDirection.DOWN;
    private static final int UP_BIT = 1 << GraphDirection.UP;
    private static final int NORTH_BIT = 1 << GraphDirection.NORTH;
    private static final int SOUTH_BIT = 1 << GraphDirection.SOUTH;
    private static final int WEST_BIT = 1 << GraphDirection.WEST;
    private static final int EAST_BIT = 1 << GraphDirection.EAST;

    static {
        for (int dir = 0; dir < GraphDirection.COUNT; dir++) {
            INCOMING[dir] = GraphDirectionSet.of(GraphDirection.opposite(dir));
        }

        for (int sel = 0; sel < ANGLE_REFINEMENT_MASKS.length; sel++) {
            long mask = VisibilityEncoding.EVERYTHING;

            if ((sel & 1) != 0) mask &= ~X_OPPOSITE_FACE_PAIRS;
            if ((sel & 2) != 0) mask &= ~Y_OPPOSITE_FACE_PAIRS;
            if ((sel & 4) != 0) mask &= ~Z_OPPOSITE_FACE_PAIRS;

            // The AND here is technically a no-op today, since EVERYTHING is already a subset of VISIBILITY_MASK
            ANGLE_REFINEMENT_MASKS[sel] = mask & PackedSectionMetadata.VISIBILITY_MASK;
        }
    }

    /*
     * Single flat BFS queue. Each entry is
     * (packedLocalXYZ << 32) | latticeIndex, where packedLocalXYZ contains
     * the three 10-bit local coordinates used by SectionLattice. A live cell
     * is enqueued at most once per search, so tail never exceeds
     * lattice.installedCount and the queue needs no capacity check in the hot
     * loop after it has been sized for the search.
     */
    private long[] queue = new long[256];
    private int tail;
    private long[] apertures = new long[0];

    // The per-cell visit-state array the current search stamps: the lattice's main array, or its shadow array when
    // this culler runs the shadow pass's frustum-only fallback. Set for the duration of findVisible().
    private long[] visitState;

    // When non-null, receives the queue entry ((packedLocalXYZ << 32) | latticeIndex) of every cell reported
    // visible, in traversal order; the count is published to SectionLattice.visibleCount at the end of the search.
    // The count is kept either way, for the raster budget.
    // Used as the root set of the shadow search.
    private long[] visibleCells;
    private int visibleCount;


    private final RegionCullCache regionCullCache = new RegionCullCache();

    private final @Nullable RasterOccluder rasterOccluder;
    private final RasterBudget rasterBudget = new RasterBudget();
    private boolean rasterActive;
    // Kora: this search's draw limit (findVisible), or -1 for the budget.
    private int rasterDrawLimit = -1;

    private boolean isCameraInUnloadedSection;
    private boolean isMultiRootSearch;

    // Lattice index of the camera section when it is the search root, else -1. It is visited inline, never tested.
    private int cameraSectionIndex;

    // Kora: the render distance in chunks when the terrain search takes vanilla's reach (KoraFlags.VANILLA_DISTANCE),
    // else -1; this search's (-1 for the shadow pass's fallback); and how many entries at the queue's head are the seeds
    // of a search from outside the world's height (initOutsideWorldHeight), which vanilla takes at any height.
    private final int vanillaViewDistance;
    private int searchVanillaDistance = -1;
    private int seedTail;

    public OcclusionCuller(SectionLattice lattice, int minSectionY, int maxSectionY, boolean rasterOcclusion,
                           int vanillaViewDistance) {
        this.lattice = lattice;
        this.minSectionY = minSectionY;
        this.maxSectionY = maxSectionY;
        this.vanillaViewDistance = vanillaViewDistance;
        this.rasterOccluder = rasterOcclusion ? new RasterOccluder() : null;

        if (rasterOcclusion && RASTER_FULL_PASS) {
            this.rasterBudget.pin(RasterBudget.UNBOUNDED);
        }
    }

    /**
     * Kora: with the raster on (the options file's {@code use_raster_occlusion_culling}),
     * {@code -Dkora.engine.rasterFullPass=true} holds its budget at a full pass, so every section with something to draw
     * is tested, near or far. A Phase 2 experiment: what the raster can leave out at most, against Polydium's occlusion
     * culling (docs/PHASE2.md 5).
     */
    private static final boolean RASTER_FULL_PASS = "true".equals(System.getProperty("kora.engine.rasterFullPass"));

    /**
     * Search the current lattice and report each reached section to
     * {@code visitor} in traversal order.
     *
     * <p>Reached sections are reported even when {@code visible} is false;
     * the flag controls whether the section contributes renderable work and
     * whether traversal expands through it. The caller must have prepared the
     * lattice with {@link SectionLattice#ensureWindowCovers} and must not
     * mutate its structure or metadata until this method returns.
     *
     * @param visitState the lattice's per-cell visit-state array this search stamps
     * @param useOcclusionCulling whether section visibility metadata should
     *                             restrict graph expansion
     * @param recordVisible whether to record the visible cells into the lattice's
     *                      {@code visibleCells} buffer for a subsequent shadow search
     * @param rasterAllowed Kora: whether this search may use the raster, when there is one (by default Kora runs it only
     *                      while the camera holds still, RenderSectionManager)
     * @param forLaterFrames Kora: whether the result may be drawn from a camera up to a block away (the search off the
     *                       render thread, RenderSectionManager): the angle refinement then keeps a straight-through
     *                       connection unless it would drop it from anywhere within that block
     * @param rasterErosion Kora: how far in blocks the camera that draws the result may be from the viewport's, for the
     *                      raster, which then shrinks its occluders by that much and counts what its buffer doesn't
     *                      hold as visible (BoxOccluder#setErosion); zero when only this camera draws it
     * @param rasterDrawLimit Kora: -1 to ration the raster by its budget (RasterBudget, as upstream does), else the
     *                        squared distance in sections out to which it draws occluders, testing every section: drawing
     *                        is most of its cost, and what it hides is mostly far (RenderSectionManager sets the limit by
     *                        the time the searches take)
     * @param rasterCullsSections Kora: whether the raster culls sections, or only serves the occlusion culling of
     *                            entities (the modern path, where the GPU culls sections): it then draws every visible
     *                            section's occluders, untested, and visibility and traversal are as without it
     * @param candidates Kora: the entities' and block entities' boxes for the occlusion culling (EntityOcclusion), tested
     *                   when the raster runs, or null
     */
    public void findVisible(Visitor visitor,
                            Viewport viewport,
                            long[] visitState,
                            float searchDistance,
                            int numRegions,
                            boolean useOcclusionCulling,
                            boolean allowFrustumClamping,
                            boolean recordVisible,
                            boolean rasterAllowed,
                            boolean forLaterFrames,
                            float rasterErosion,
                            int rasterDrawLimit,
                            boolean rasterCullsSections,
                            @Nullable EntityOcclusion.Candidates candidates,
                            int frame)
    {
        this.rasterCullsSections = rasterCullsSections;
        this.candidates = null;
        this.angleSlack = forLaterFrames ? LATER_FRAME_ANGLE_SLACK : 0;
        // Pre-size so enqueue is a bare store: at most one entry per installed cell.
        int installed = this.lattice.installedCount;
        if (this.queue.length < installed) {
            this.queue = new long[Math.max(installed, this.queue.length * 2)];
        }
        this.tail = 0;

        this.visitState = visitState;

        // One inherited aperture per cell. Only cells reached this frame are read, so the buffer needs no clearing.
        if (visitState != null && this.apertures.length < visitState.length) {
            this.apertures = new long[visitState.length];
        }

        if (recordVisible) {
            this.visibleCells = this.lattice.ensureVisibleCellsCapacity(installed);
        } else {
            this.visibleCells = null;
        }
        this.visibleCount = 0;

        // Kora: vanilla's reach for the terrain's own search, not the shadow pass's fallback (KoraFlags.VANILLA_DISTANCE).
        this.searchVanillaDistance = visitState == this.lattice.visitState ? this.vanillaViewDistance : -1;
        this.seedTail = 0;

        this.regionCullCache.begin(viewport, this.regionDistance(viewport, searchDistance), numRegions);

        this.isCameraInUnloadedSection = false;
        this.isMultiRootSearch = false;
        this.cameraSectionIndex = -1;
        this.init(visitor, viewport, searchDistance, useOcclusionCulling, frame);
        if (this.isCameraInUnloadedSection) {
            useOcclusionCulling = false;
        }
        if (this.isMultiRootSearch) {
            allowFrustumClamping = false;
        }

        this.rasterActive = this.rasterOccluder != null && rasterAllowed && useOcclusionCulling && viewport.getVpMatrix() != null;
        this.rasterDrawLimit = rasterDrawLimit;

        if (this.rasterActive) {
            float testDistance;

            if (rasterDrawLimit < 0) {
                this.rasterBudget.beginFrame(reachableSquaredChunkDistance(searchDistance));
                testDistance = this.rasterTestDistance(searchDistance);
            } else {
                // a gap between occluders needs a pixel where the farthest are drawn, not where the tested sections are
                testDistance = limitDistance(rasterDrawLimit, searchDistance);
            }

            this.rasterOccluder.prepareScene(frame, viewport, testDistance, rasterErosion);
            this.occludeCameraSection(viewport);

            // Kora: only from the camera's own section: from several roots the order isn't front to back.
            if (candidates != null && this.cameraSectionIndex >= 0 && !this.isMultiRootSearch) {
                this.prepareCandidates(candidates, viewport.getChunkCoord());
            }
        }

        this.process(visitor, viewport, searchDistance, useOcclusionCulling, allowFrustumClamping, frame);

        if (this.candidates != null) {
            // Those farther than any section the search reached: everything drawn lies nearer, so in front of them.
            var camera = viewport.getChunkCoord();
            this.testCandidatesThrough(Integer.MAX_VALUE, camera.x(), camera.y(), camera.z());
            this.candidates.tested = true;
            this.candidates = null;
        }

        if (this.rasterActive && rasterDrawLimit < 0) {
            this.rasterBudget.endFrame(this.visibleCount);
        }

        if (recordVisible) {
            this.lattice.visibleCount = this.visibleCount;
        }
        this.visitState = null;
    }

    /**
     * Process the BFS queue. Each queued cell is classified once, reported
     * directly to the visitor, and expanded only when it is visible. Occlusion
     * metadata selects the possible exits; the outward-direction mask then
     * prevents moving back toward the camera. The visitor is invoked in
     * traversal order, with every argument already in registers; it must not
     * feed changes back into the running search.
     */
    private void process(Visitor visitor,
                         Viewport viewport,
                         float searchDistance,
                         boolean useOcclusionCulling,
                         boolean allowFrustumClamping,
                         int frame)
    {
        final long[] visitState = this.visitState;
        final long[] sectionMeta = this.lattice.sectionMeta;
        final int[] regionOfCell = this.lattice.regionOfCell;
        final int[] delta = this.lattice.delta;
        final long[] queue = this.queue;
        final long[] apertures = this.apertures;
        final long[] visibleCells = this.visibleCells;
        final int[] occluderBounds = this.lattice.occluderBounds;
        final int[][] occluderData = this.lattice.occluderData;
        int visibleCount = this.visibleCount;
        final int baseX = this.lattice.baseX, baseY = this.lattice.baseY, baseZ = this.lattice.baseZ;

        final RegionCullCache cache = this.regionCullCache;
        final CameraTransform transform = viewport.getTransform();
        final Vector3ic camera = viewport.getChunkCoord();
        final int camX = camera.x(), camY = camera.y(), camZ = camera.z();
        final long frameStamp = SectionLattice.frameStamp(frame);

        // Camera position for the angle refinement, in section units scaled by ANGLE_SHIFT and measured from
        // section centres. The refinement only compares the three axis offsets against each other, so any
        // common scale works, and a fixed-point one keeps the comparisons in integers.
        final int camAngleX = angleOrigin(transform.x);
        final int camAngleY = angleOrigin(transform.y);
        final int camAngleZ = angleOrigin(transform.z);
        final int angleSlack = this.angleSlack;
        final int vanillaDistance = this.searchVanillaDistance;
        final int seedTail = this.seedTail;

        int head = 0;
        int tail = this.tail;

        // Constant neighbour strides / packed-coord steps, hoisted so the unrolled expansion below uses
        // immediates instead of per-edge array loads. delta[EAST]=+strideX, delta[SOUTH]=+strideZ, Y-stride=1.
        final int strideX = delta[GraphDirection.EAST];
        final int strideZ = delta[GraphDirection.SOUTH];
        final int xStep = 1 << (2 * XYZ_SHIFT);
        final int yStep = 1 << XYZ_SHIFT;

        while (head < tail) {
            long entry = queue[head++];
            int idx = (int) entry;
            int xyz = (int) (entry >>> 32);

            int chunkX = baseX + ((xyz >>> (2 * XYZ_SHIFT)) & XYZ_LOCAL_MASK);
            int chunkY = baseY + ((xyz >>> XYZ_SHIFT) & XYZ_LOCAL_MASK);
            int chunkZ = baseZ + (xyz & XYZ_LOCAL_MASK);

            // Kora: the entities' boxes at this distance, tested before any section at it draws its occluders.
            if (this.candidates != null) {
                int level = Math.abs(chunkX - camX) + Math.abs(chunkY - camY) + Math.abs(chunkZ - camZ);

                if (level >= this.nextCandidateLevel) {
                    this.testCandidatesThrough(level, camX, camY, camZ);
                }
            }

            int regionId = regionOfCell[idx];
            long sm = sectionMeta[idx];
            int compactMeta = PackedSectionMetadata.toCompactMeta(sm);
            int regionX = regionOrigin(chunkX, RenderRegion.REGION_WIDTH_SH, RenderRegion.REGION_BLOCK_WIDTH);
            int regionY = regionOrigin(chunkY, RenderRegion.REGION_HEIGHT_SH, RenderRegion.REGION_BLOCK_HEIGHT);
            int regionZ = regionOrigin(chunkZ, RenderRegion.REGION_LENGTH_SH, RenderRegion.REGION_BLOCK_LENGTH);
            int classification = cache.classify(regionId, regionX, regionY, regionZ);

            // Fully-inside regions need no per-section tests and outside regions
            // are not traversed. Sections in a partial region are checked
            // individually, but only with the tests the region-level result
            // left inconclusive.
            boolean visible;

            if (vanillaDistance >= 0) {
                // Kora: vanilla's reach in place of the circle (KoraFlags.VANILLA_DISTANCE). The regions were classified out
                // to the ring around it, so of their distance results only OUTSIDE stands; the frustum's stand as before.
                if (classification == RegionCullCache.OUTSIDE
                        || !isInVanillaDistance(chunkX, chunkY, chunkZ, camX, camY, camZ, vanillaDistance, head <= seedTail)) {
                    visible = false;
                } else {
                    visible = classification == RegionCullCache.FULLY_INSIDE
                            || classification == RegionCullCache.PARTIAL_FRUSTUM_IN
                            || isWithinFrustum(viewport, chunkX, chunkY, chunkZ);
                }
            } else if (classification == RegionCullCache.FULLY_INSIDE) {
                visible = true;
            } else if (classification == RegionCullCache.OUTSIDE) {
                visible = false;
            } else {
                visible = isVisibleInPartialRegion(classification, viewport, transform, chunkX, chunkY, chunkZ, searchDistance);
            }

            // With clamping disabled (e.g. the orthographic shadow pass, where the camera-anchored angular
            // cone does not model the view) the cell keeps a full aperture, so no path is ever culled by a
            // closed aperture and children inherit FULL.
            long aperture = FastFrustumClamping.FULL;

            if (allowFrustumClamping && visible) {
                int relX = Math.abs(chunkX - camX);
                int relY = Math.abs(chunkY - camY);
                int relZ = Math.abs(chunkZ - camZ);
                int shift = FastFrustumClamping.normalizationShift(Math.max(relX, Math.max(relY, relZ)));

                aperture = FastFrustumClamping.clip(apertures[idx],
                        relX >>> shift, relY >>> shift, relZ >>> shift);
                visible = aperture != FastFrustumClamping.EMPTY;
            }

            boolean traverse = visible;

            if (this.rasterActive && visible) {
                if (this.rasterCullsSections) {
                    RasterOccluder.SectionVisibility result = this.rasterTest(occluderBounds, occluderData,
                            idx, chunkX, chunkY, chunkZ, camX, camY, camZ,
                            compactMeta, PackedSectionMetadata.hasOccluderData(sm));
                    visible = result == RasterOccluder.SectionVisibility.VISIBLE;
                    traverse = result != RasterOccluder.SectionVisibility.HIDDEN;
                } else if (idx != this.cameraSectionIndex) {
                    this.occludeUntested(occluderData, idx, chunkX, chunkY, chunkZ, camX, camY, camZ,
                            compactMeta, PackedSectionMetadata.hasOccluderData(sm));
                }
            }

            int sectionIndex = LocalSectionIndex.pack(chunkX, chunkY, chunkZ);
            visitor.visit(idx, regionId, sectionIndex, chunkX, chunkY, chunkZ, compactMeta, visible);

            if (!traverse) {
                continue;
            }

            if (visible) {
                if (visibleCells != null) {
                    visibleCells[visibleCount] = entry;
                }

                visibleCount++;
            }

            int connections;

            if (useOcclusionCulling) {
                int incoming = (int) (visitState[idx] & DIR_MASK);
                connections = VisibilityEncoding.getConnections(
                        sm & angleRefinementMask(camAngleX, camAngleY, camAngleZ, chunkX, chunkY, chunkZ, angleSlack), incoming);
            } else {
                connections = GraphDirectionSet.ALL;
            }

            // We can only traverse outwards from the centre of the search.
            connections &= getOutwardDirections(chunkX, chunkY, chunkZ, camX, camY, camZ);

            // Unrolled variant of the visit gate, with delta, step and incoming values inlined into each
            // branch. The unrolling measurably improves performance here.
            if ((connections & DOWN_BIT) != 0) {
                tail = visit(visitState, apertures, queue, aperture, idx - 1, xyz - yStep, UP_BIT, frameStamp, tail);
            }
            if ((connections & UP_BIT) != 0) {
                tail = visit(visitState, apertures, queue, aperture, idx + 1, xyz + yStep, DOWN_BIT, frameStamp, tail);
            }
            if ((connections & NORTH_BIT) != 0) {
                tail = visit(visitState, apertures, queue, aperture, idx - strideZ, xyz - 1, SOUTH_BIT, frameStamp, tail);
            }
            if ((connections & SOUTH_BIT) != 0) {
                tail = visit(visitState, apertures, queue, aperture, idx + strideZ, xyz + 1, NORTH_BIT, frameStamp, tail);
            }
            if ((connections & WEST_BIT) != 0) {
                tail = visit(visitState, apertures, queue, aperture, idx - strideX, xyz - xStep, EAST_BIT, frameStamp, tail);
            }
            if ((connections & EAST_BIT) != 0) {
                tail = visit(visitState, apertures, queue, aperture, idx + strideX, xyz + xStep, WEST_BIT, frameStamp, tail);
            }
        }

        this.tail = tail;
        this.visibleCount = visibleCount;
    }

    /** An upper bound on the squared chunk distance of any section the search can reach. */
    public static int reachableSquaredChunkDistance(float searchDistance) {
        // the distance test is cylindrical, so dy is bounded by the search distance, not the world height
        int radius = (int) Math.ceil(searchDistance / 16.0f) + 2;
        return 2 * radius * radius;
    }

    /** Farthest distance in blocks at which this search will test a section, for sizing the coverage buffer. */
    private float rasterTestDistance(float searchDistance) {
        return limitDistance(this.rasterBudget.testableLimit(), searchDistance);
    }

    /** The distance in blocks out to a squared distance in sections, for sizing the coverage buffer. */
    private static float limitDistance(int squaredChunkDist, float searchDistance) {
        if (squaredChunkDist == RasterBudget.UNBOUNDED) {
            return searchDistance;
        }

        // one chunk of slack, since the squared distance is measured between section origins
        return Math.min(searchDistance, ((float) Math.sqrt(squaredChunkDist) + 1.0f) * 16.0f);
    }

    private void occludeCameraSection(Viewport viewport) {
        int idx = this.cameraSectionIndex;

        if (idx < 0) {
            return;
        }

        long sm = this.lattice.sectionMeta[idx];

        if (!PackedSectionMetadata.hasOccluderData(sm)
                || (PackedSectionMetadata.getVisualsFlags(sm) & (1 << RenderVisualsService.HAS_BLOCK_GEOMETRY)) == 0) {
            return;
        }

        var origin = viewport.getChunkCoord();
        this.rasterOccluder.occludeSectionAt(origin.x() << 4, origin.y() << 4, origin.z() << 4,
                this.lattice.occluderData[idx]);
    }

    private RasterOccluder.SectionVisibility rasterTest(int[] occluderBounds, int[][] occluderData,
                                                        int idx, int chunkX, int chunkY, int chunkZ, int camX, int camY, int camZ,
                                                        int meta, boolean hasOccluderData) {
        var occluder = this.rasterOccluder;

        // A section with nothing to draw is never tested. Such sections are most of what the search reaches on the
        // surface and nearly all of them pass, so the test costs more than the traversal it prunes. Traversal
        // continues through them and whatever lies behind is tested on its own, as Canvas does. One with geometry
        // is tested against the bounds of what it draws, which may lie off screen even though the section is in
        // the frustum, and that cull is worth keeping.
        if (!hasOccluderData) {
            if (AbstractRasterizer.STATS) RasterOccluder.STAT_EMPTY_SKIP++;
            return RasterOccluder.SectionVisibility.VISIBLE;
        }

        int dx = chunkX - camX;
        int dy = chunkY - camY;
        int dz = chunkZ - camZ;
        int squaredChunkDist = (dx * dx) + (dy * dy) + (dz * dz);

        // Near sections are always drawn (and never tested, see testSection). Farther ones are rationed by the
        // budget: one beyond its limit is neither tested nor drawn, which is conservative for a coverage-only
        // buffer, and costs nothing. Kora: with a draw limit instead, every section is tested and only those within
        // it are drawn.
        boolean near = squaredChunkDist <= RasterOccluder.NEAR_SQUARED_CHUNK_DIST;
        int drawLimit = this.rasterDrawLimit;

        if (drawLimit < 0 && !near && !this.rasterBudget.shouldTest(squaredChunkDist)) {
            if (AbstractRasterizer.STATS) RasterOccluder.STAT_BUDGET_SKIP++;
            return RasterOccluder.SectionVisibility.VISIBLE;
        }

        boolean hasGeometry =
                (PackedSectionMetadata.getCompactVisualsFlags(meta) & (1 << RenderVisualsService.HAS_BLOCK_GEOMETRY)) != 0;

        RasterOccluder.SectionVisibility result = occluder.testSection(chunkX << 4, chunkY << 4, chunkZ << 4,
                squaredChunkDist, occluderBounds[idx]);

        if (result == RasterOccluder.SectionVisibility.VISIBLE) {
            if (hasGeometry && (drawLimit < 0 || squaredChunkDist <= drawLimit)) {
                occluder.occludeSection(occluderData[idx]);
            }
        } else if (drawLimit < 0) {
            this.rasterBudget.recordCulled();
        }

        return result;
    }

    // KORA: the occlusion culling of entities and block entities (EntityOcclusion). Whether this search's raster culls
    // sections (else it serves the entities alone), the candidates it tests, and their order by distance: candidateOrder
    // holds their indices sorted by level (the Manhattan distance in sections from the camera's section to the box),
    // levelStart where each level's run begins.
    private boolean rasterCullsSections = true;
    private EntityOcclusion.@Nullable Candidates candidates;
    private int[] candidateOrder = new int[256];
    private int[] levelStart = new int[64];
    private int[] levelCursor = new int[64];
    private int maxCandidateLevel;
    private int nextCandidateLevel;

    /**
     * Sorts the candidates by level. Level 0 (a box touching the camera's section, whose occluders are already drawn and
     * may lie behind it) is never tested: those stay visible.
     */
    private void prepareCandidates(EntityOcclusion.Candidates c, Vector3ic camera) {
        int camX = camera.x(), camY = camera.y(), camZ = camera.z();
        int n = c.count;
        int maxLevel = 0;

        for (int i = 0; i < n; i++) {
            int level = axisGap(c.x0[i] >> 4, (c.x1[i] - 1) >> 4, camX)
                    + axisGap(c.y0[i] >> 4, (c.y1[i] - 1) >> 4, camY)
                    + axisGap(c.z0[i] >> 4, (c.z1[i] - 1) >> 4, camZ);
            c.level[i] = level;
            c.hidden[i] = false;
            maxLevel = Math.max(maxLevel, level);
        }

        if (this.levelStart.length < maxLevel + 2) {
            this.levelStart = new int[Math.max(maxLevel + 2, this.levelStart.length * 2)];
            this.levelCursor = new int[this.levelStart.length];
        }

        if (this.candidateOrder.length < n) {
            this.candidateOrder = new int[Math.max(n, this.candidateOrder.length * 2)];
        }

        int[] start = this.levelStart;
        java.util.Arrays.fill(start, 0, maxLevel + 2, 0);

        for (int i = 0; i < n; i++) {
            start[c.level[i] + 1]++;
        }

        for (int l = 1; l <= maxLevel + 1; l++) {
            start[l] += start[l - 1];
        }

        int[] cursor = this.levelCursor;
        System.arraycopy(start, 0, cursor, 0, maxLevel + 1);

        for (int i = 0; i < n; i++) {
            this.candidateOrder[cursor[c.level[i]]++] = i;
        }

        this.candidates = c;
        this.maxCandidateLevel = maxLevel;
        this.nextCandidateLevel = 1;
    }

    /** The gap in sections between a span of sections and a coordinate on one axis: 0 when the span holds it. */
    private static int axisGap(int min, int max, int at) {
        return at < min ? min - at : (at > max ? at - max : 0);
    }

    /** Tests every untested candidate up to the given level, against the occluders drawn so far (all at lower levels). */
    private void testCandidatesThrough(int level, int camX, int camY, int camZ) {
        var c = this.candidates;
        int last = Math.min(level, this.maxCandidateLevel);
        int[] start = this.levelStart;
        int[] order = this.candidateOrder;

        for (int l = this.nextCandidateLevel; l <= last; l++) {
            for (int k = start[l], end = start[l + 1]; k < end; k++) {
                int i = order[k];
                c.hidden[i] = this.isCandidateHidden(c, i, camX, camY, camZ);
            }
        }

        this.nextCandidateLevel = level >= this.maxCandidateLevel ? this.maxCandidateLevel + 1 : level + 1;
    }

    // Scratch for a candidate's own sections' occluders (RasterOccluder#isBoxVisibleWithOwnOccluders): at most four
    // sections an axis for a box of up to 31 blocks grown by two.
    private final int[] ownOrigins = new int[3 * 64];
    private final int[][] ownData = new int[64][];

    private final int[] trimmedBox = new int[6];

    private boolean isCandidateHidden(EntityOcclusion.Candidates c, int i, int camX, int camY, int camZ) {
        int x0 = c.x0[i], y0 = c.y0[i], z0 = c.z0[i];
        int x1 = c.x1[i], y1 = c.y1[i], z1 = c.z1[i];

        // the sections the box, grown by two blocks, reaches, with occluders: walls just past it in the next section count
        final long[] sectionMeta = this.lattice.sectionMeta;
        final int[][] occluderData = this.lattice.occluderData;
        int count = 0;

        for (int sy = (y0 - 2) >> 4; sy <= (y1 + 1) >> 4; sy++) {
            for (int sz = (z0 - 2) >> 4; sz <= (z1 + 1) >> 4; sz++) {
                for (int sx = (x0 - 2) >> 4; sx <= (x1 + 1) >> 4; sx++) {
                    int idx = this.lattice.installedSlot(sx, sy, sz);

                    if (idx < 0 || !PackedSectionMetadata.hasOccluderData(sectionMeta[idx]) || occluderData[idx] == null
                            || occluderData[idx].length <= 1 || count == this.ownData.length) {
                        continue;
                    }

                    this.ownOrigins[count * 3] = sx << 4;
                    this.ownOrigins[count * 3 + 1] = sy << 4;
                    this.ownOrigins[count * 3 + 2] = sz << 4;
                    this.ownData[count] = occluderData[idx];
                    count++;
                }
            }
        }

        // less what lies inside opaque blocks (the floor under it, a wall it reaches into), which no pixel shows
        final int[] box = this.trimmedBox;
        box[0] = x0;
        box[1] = y0;
        box[2] = z0;
        box[3] = x1;
        box[4] = y1;
        box[5] = z1;
        boolean hidden;

        if (!EntityOcclusion.trimInsideOpaque(box, count, this.ownOrigins, this.ownData)) {
            hidden = true;
        } else {
            int dx = axisGap(box[0] >> 4, (box[3] - 1) >> 4, camX);
            int dy = axisGap(box[1] >> 4, (box[4] - 1) >> 4, camY);
            int dz = axisGap(box[2] >> 4, (box[5] - 1) >> 4, camZ);
            int squaredChunkDist = (dx * dx) + (dy * dy) + (dz * dz);
            int packed = PackedBox.pack(0, 0, 0, box[3] - box[0], box[4] - box[1], box[5] - box[2],
                    PackedBox.rangeFromSquareChunkDist(squaredChunkDist));
            hidden = !this.rasterOccluder.isBoxVisibleWithOwnOccluders(box[0], box[1], box[2], packed, squaredChunkDist,
                    count, this.ownOrigins, this.ownData);
        }

        java.util.Arrays.fill(this.ownData, 0, count, null);
        return hidden;
    }

    /**
     * The raster serving the entities alone: a visible section's occluders drawn, untested (sections are the GPU's to
     * cull), within the draw limit.
     */
    private void occludeUntested(int[][] occluderData, int idx, int chunkX, int chunkY, int chunkZ, int camX, int camY, int camZ,
                                 int meta, boolean hasOccluderData) {
        if (!hasOccluderData
                || (PackedSectionMetadata.getCompactVisualsFlags(meta) & (1 << RenderVisualsService.HAS_BLOCK_GEOMETRY)) == 0) {
            return;
        }

        int dx = chunkX - camX;
        int dy = chunkY - camY;
        int dz = chunkZ - camZ;
        int squaredChunkDist = (dx * dx) + (dy * dy) + (dz * dz);
        int drawLimit = this.rasterDrawLimit;

        if (drawLimit >= 0 && squaredChunkDist > drawLimit) {
            return;
        }

        this.rasterOccluder.occludeSectionAt(chunkX << 4, chunkY << 4, chunkZ << 4, occluderData[idx], squaredChunkDist);
    }

    /** Current raster buffer size as {@code width x height} in pixels, or null when the raster is off. */
    public String rasterBufferSize() {
        return this.rasterOccluder == null ? null
                : this.rasterOccluder.bufferWidth() + "x" + this.rasterOccluder.bufferHeight();
    }

    public int rasterBacktrackCount() {
        return this.rasterOccluder == null ? 0 : this.rasterOccluder.backtrackCount();
    }

    public RasterBudget rasterBudget() {
        return this.rasterBudget;
    }

    // Visit each selected neighbour using both its linear array offset and
    // its packed-coordinate offset. The lattice border makes idx + delta safe.
    private void visitNeighbors(long[] visitState, long[] queue, int[] delta, int idx, int xyz, int outgoing, long frameStamp) {
        while (outgoing != 0) {
            int dir = Integer.numberOfTrailingZeros(outgoing);
            outgoing &= outgoing - 1;

            this.tail = visit(visitState, this.apertures, queue, FastFrustumClamping.FULL,
                    idx + delta[dir], xyz + XYZ_STEP[dir], INCOMING[dir], frameStamp, this.tail);
        }
    }

    /*
     * Enqueues a new section if it has not yet been visited this frame. Successive visits record the additional
     * incoming directions and widen the tracked aperture.
     */
    private static int visit(long[] visitState, long[] apertures, long[] queue, long aperture, int idx, int xyz, int incoming, long frameStamp, int tail) {
        long state = visitState[idx];

        if (state < frameStamp) {
            state = frameStamp;
            queue[tail++] = ((long) xyz << 32) | (idx & 0xFFFFFFFFL);
        } else {
            aperture = FastFrustumClamping.hull(apertures[idx], aperture);
        }

        visitState[idx] = state | incoming;
        apertures[idx] = aperture;

        return tail;
    }

    static boolean isVisibleInPartialRegion(int classification, Viewport viewport, CameraTransform transform,
                                            int chunkX, int chunkY, int chunkZ, float searchDistance) {
        return (classification == RegionCullCache.PARTIAL_DISTANCE_IN
                        || isWithinRenderDistance(transform, chunkX, chunkY, chunkZ, searchDistance))
                && (classification == RegionCullCache.PARTIAL_FRUSTUM_IN
                        || isWithinFrustum(viewport, chunkX, chunkY, chunkZ));
    }

    // Allow movement only away from the camera on each axis. A coordinate
    // equal to the camera coordinate permits both directions on that axis.
    private static int getOutwardDirections(int chunkX, int chunkY, int chunkZ, int camX, int camY, int camZ) {
        int planes = 0;

        planes |= chunkX <= camX ? 1 << GraphDirection.WEST  : 0;
        planes |= chunkX >= camX ? 1 << GraphDirection.EAST  : 0;

        planes |= chunkY <= camY ? 1 << GraphDirection.DOWN  : 0;
        planes |= chunkY >= camY ? 1 << GraphDirection.UP    : 0;

        planes |= chunkZ <= camZ ? 1 << GraphDirection.NORTH : 0;
        planes |= chunkZ >= camZ ? 1 << GraphDirection.SOUTH : 0;

        return planes;
    }

    // Camera coordinate in the fixed-point section space the angle refinement compares in.
    private static int angleOrigin(double blockCoordinate) {
        return (int) Math.round(blockCoordinate * (1 << ANGLE_SHIFT) / 16.0) - (1 << (ANGLE_SHIFT - 1));
    }

    /**
     * Drop the straight-through connection on any axis that is not the dominant one from the camera to this
     * section. Seeing in one face and out of the opposite face means looking nearly along that axis, which the
     * camera cannot be doing when it is further off along another.
     *
     * <p>The camera coordinates come from {@link #angleOrigin}; only their differences matter, so the whole
     * test stays in integers.
     */
    private static long angleRefinementMask(int camAngleX, int camAngleY, int camAngleZ, int chunkX, int chunkY, int chunkZ,
                                            int slack) {
        int dx = Math.abs((chunkX << ANGLE_SHIFT) - camAngleX);
        int dy = Math.abs((chunkY << ANGLE_SHIFT) - camAngleY);
        int dz = Math.abs((chunkZ << ANGLE_SHIFT) - camAngleZ);

        // One bit per axis, set when some other axis reaches further (Kora: by more than the slack), taken straight
        // from the sign of the difference so the whole selector is branchless.
        int sel = ((dx + slack - Math.max(dy, dz)) >>> 31)
                | (((dy + slack - Math.max(dx, dz)) >>> 31) << 1)
                | (((dz + slack - Math.max(dx, dy)) >>> 31) << 2);

        return ANGLE_REFINEMENT_MASKS[sel];
    }

    // Convert a section coordinate to the origin of its containing render
    // region, in block coordinates.
    static int regionOrigin(int chunkCoord, int shift, int blockSize) {
        return (chunkCoord >> shift) * blockSize;
    }

    /**
     * Kora: vanilla's reach (KoraFlags.VANILLA_DISTANCE): {@code ChunkTrackingView.isInViewDistance}'s chunk rule, the
     * distance in chunks from the camera's chunk, less one on each axis, under the render distance; and
     * {@code SectionOcclusionGraph}'s no more sections up or down than the render distance, which vanilla doesn't ask of
     * the sections it seeds from outside the world's height.
     */
    static boolean isInVanillaDistance(int chunkX, int chunkY, int chunkZ, int camX, int camY, int camZ, int viewDistance,
                                       boolean seed) {
        int dx = Math.max(0, Math.abs(chunkX - camX) - 1);
        int dz = Math.max(0, Math.abs(chunkZ - camZ) - 1);

        return (dx * dx) + (dz * dz) < viewDistance * viewDistance && (seed || Math.abs(chunkY - camY) <= viewDistance);
    }

    /**
     * Kora: the distance the regions are classified out to. With vanilla's reach, the farthest a section it takes can
     * be: a chunk's nearest point lies under the render distance plus one chunk's diagonal away, and its sections under
     * the render distance up or down; without bound when the camera is outside the world's height, where vanilla takes
     * its seeds at any height.
     */
    private float regionDistance(Viewport viewport, float searchDistance) {
        int viewDistance = this.searchVanillaDistance;

        if (viewDistance < 0) {
            return searchDistance;
        }

        int y = viewport.getChunkCoord().y();

        if (y < this.minSectionY || y >= this.maxSectionY) {
            return Float.POSITIVE_INFINITY;
        }

        return (viewDistance + 2) * 16.0f;
    }

    /**
     * Test the search's render-distance shape against a section bounding box.
     * Horizontal distance is circular in X/Z, while vertical distance is
     * tested independently so tall searches do not use a spherical cutoff.
     */
    static boolean isWithinRenderDistance(CameraTransform camera, int chunkX, int chunkY, int chunkZ, float maxDistance) {
        // Origin point of the chunk's bounding box in view space.
        int ox = (chunkX << 4) - camera.intX;
        int oy = (chunkY << 4) - camera.intY;
        int oz = (chunkZ << 4) - camera.intZ;

        // Closest point within the bounding box to the camera at (0, 0, 0).
        // Testing the closest point avoids rejecting a section whose near face
        // is within range even when its origin is farther away.
        float dx = nearestToZero(ox, ox + 16) - camera.fracX;
        float dy = nearestToZero(oy, oy + 16) - camera.fracY;
        float dz = nearestToZero(oz, oz + 16) - camera.fracZ;

        return ((((dx * dx) + (dz * dz)) < (maxDistance * maxDistance)) && (Math.abs(dy) < maxDistance));
    }

    // isBoxVisible takes a section centre and half-size. The half-size is
    // 8 blocks for the section, plus model overhang and a small precision
    // epsilon (see GH#2132).
    static final float CHUNK_SECTION_SIZE = 8.0f /* section half-size */
            + 1.0f /* maximum model extent */
            + 0.125f /* epsilon */;

    /**
     * Test a section's conservatively expanded bounding box against the
     * viewport frustum.
     */
    public static boolean isWithinFrustum(Viewport viewport, int chunkX, int chunkY, int chunkZ) {
        return viewport.isBoxVisible((chunkX << 4) + 8, (chunkY << 4) + 8, (chunkZ << 4) + 8, CHUNK_SECTION_SIZE);
    }

    /**
     * Choose the search seed. A loaded in-world camera section is processed
     * inline; an out-of-height or unloaded camera is handled by scanning a
     * horizontal plane of nearby loaded sections.
     */
    private void init(Visitor visitor,
                      Viewport viewport,
                      float searchDistance,
                      boolean useOcclusionCulling,
                      int frame)
    {
        var origin = viewport.getChunkCoord();

        if (origin.y() < this.minSectionY) {
            // Below the world: seed the lowest section with an incoming path
            // from below so traversal can proceed upward from the boundary.
            this.initOutsideWorldHeight(viewport, searchDistance, frame,
                    this.minSectionY, GraphDirectionSet.of(GraphDirection.DOWN));
        } else if (origin.y() >= this.maxSectionY) {
            // Above the world: seed the highest section with an incoming path
            // from above so traversal can proceed downward from the boundary.
            this.initOutsideWorldHeight(viewport, searchDistance, frame,
                    this.maxSectionY - 1, GraphDirectionSet.of(GraphDirection.UP));
        } else if (this.lattice.getRenderSection(origin.x(), origin.y(), origin.z()) == null) {
            // Inside the world height-wise, but in an unloaded section. Seed
            // both vertical entry paths and disable occlusion below because
            // there is no camera section from which to obtain visibility data.
            this.initOutsideWorldHeight(viewport, searchDistance, frame,
                    origin.y(), GraphDirectionSet.of(GraphDirection.UP) | GraphDirectionSet.of(GraphDirection.DOWN));
            this.isCameraInUnloadedSection = true;
        } else {
            this.initWithinWorld(visitor, viewport, useOcclusionCulling, frame);
        }
    }

    // The loaded camera section is the root: it is visited immediately, not
    // queued, and its visible paths seed the BFS with no incoming direction.
    private void initWithinWorld(Visitor visitor, Viewport viewport, boolean useOcclusionCulling, int frame) {
        final long[] visitState = this.visitState;
        final long[] queue = this.queue;
        final int[] delta = this.lattice.delta;

        var origin = viewport.getChunkCoord();
        int idx = this.lattice.indexOf(origin.x(), origin.y(), origin.z());

        this.cameraSectionIndex = idx;

        // The camera section is loaded and, after ensureWindowCovers, installed
        // in the lattice interior.
        long frameStamp = SectionLattice.frameStamp(frame);
        visitState[idx] = frameStamp;

        this.apertures[idx] = FastFrustumClamping.FULL;

        // Visit the origin immediately; it is processed inline rather than
        // enqueued so the BFS starts with its neighbours.
        int sectionIndex = LocalSectionIndex.pack(origin.x(), origin.y(), origin.z());
        long sm = this.lattice.sectionMeta[idx];
        visitor.visit(idx, this.lattice.regionOfCell[idx], sectionIndex, origin.x(), origin.y(), origin.z(),
                PackedSectionMetadata.toCompactMeta(sm), true);

        int xyz = this.lattice.packXyz(origin.x(), origin.y(), origin.z());

        if (this.visibleCells != null) {
            this.visibleCells[this.visibleCount] = ((long) xyz << 32) | (idx & 0xFFFFFFFFL);
        }

        this.visibleCount++;

        int outgoing;

        if (useOcclusionCulling) {
            // The camera is inside this chunk, so there are no incoming directions; enqueue any path out.
            outgoing = VisibilityEncoding.getConnections(sm & PackedSectionMetadata.VISIBILITY_MASK);
        } else {
            outgoing = GraphDirectionSet.ALL;
        }

        this.visitNeighbors(visitState, queue, delta, idx, xyz, outgoing, frameStamp);
    }

    /**
     * Seed a boundary plane with nearby loaded sections in deterministic
     * diamond-spiral order. The complete inner layers cover Manhattan distance
     * through {@code radius}; the remaining layers fill the surrounding square
     * out to the same X/Z radius without sorting. Each accepted section is
     * given the supplied incoming direction set before normal BFS processing.
     */
    private void initOutsideWorldHeight(Viewport viewport,
                                        float searchDistance,
                                        int frame,
                                        int height,
                                        int direction)
    {
        final long[] visitState = this.visitState;
        final long[] queue = this.queue;

        var origin = viewport.getChunkCoord();
        var radius = MathUtil.mojfloor(searchDistance / 16.0f);
        long frameStamp = SectionLattice.frameStamp(frame);

        this.isMultiRootSearch = true;

        // Layer 0: the section directly below/above the camera, if loaded and visible.
        this.tryVisitNode(visitState, queue, origin.x(), height, origin.z(), direction, frameStamp, viewport);

        // Complete inner layers, excluding layer 0.
        for (int layer = 1; layer <= radius; layer++) {
            for (int z = -layer; z < layer; z++) {
                int x = Math.abs(z) - layer;
                this.tryVisitNode(visitState, queue, origin.x() + x, height, origin.z() + z, direction, frameStamp, viewport);
            }

            for (int z = layer; z > -layer; z--) {
                int x = layer - Math.abs(z);
                this.tryVisitNode(visitState, queue, origin.x() + x, height, origin.z() + z, direction, frameStamp, viewport);
            }
        }

        // Complete the surrounding square with the outer portions of the
        // remaining diamond layers.
        for (int layer = radius + 1; layer <= 2 * radius; layer++) {
            int l = layer - radius;

            for (int z = -radius; z <= -l; z++) {
                int x = -z - layer;
                this.tryVisitNode(visitState, queue, origin.x() + x, height, origin.z() + z, direction, frameStamp, viewport);
            }

            for (int z = l; z <= radius; z++) {
                int x = z - layer;
                this.tryVisitNode(visitState, queue, origin.x() + x, height, origin.z() + z, direction, frameStamp, viewport);
            }

            for (int z = radius; z >= l; z--) {
                int x = layer - z;
                this.tryVisitNode(visitState, queue, origin.x() + x, height, origin.z() + z, direction, frameStamp, viewport);
            }

            for (int z = -l; z >= -radius; z--) {
                int x = layer + z;
                this.tryVisitNode(visitState, queue, origin.x() + x, height, origin.z() + z, direction, frameStamp, viewport);
            }
        }

        // Kora: the seeds, at the queue's head (vanilla's reach takes them at any height).
        this.seedTail = this.tail;
    }

    // Seed-only visit: reject unloaded/out-of-window cells before doing a
    // frustum test, then pass the accepted cell through the normal visit gate.
    private void tryVisitNode(long[] visitState, long[] queue, int x, int y, int z, int direction, long frameStamp, Viewport viewport) {
        int idx = this.lattice.indexOf(x, y, z);

        // Out of the window or empty: the visit gate would reject SENTINEL anyway,
        // but avoid the frustum test for cells that cannot be searched.
        if (idx < 0 || visitState[idx] == SectionLattice.SENTINEL) {
            return;
        }

        if (!isWithinFrustum(viewport, x, y, z)) {
            return;
        }

        this.tail = visit(visitState, this.apertures, queue, FastFrustumClamping.FULL,
                idx, this.lattice.packXyz(x, y, z), direction, frameStamp, this.tail);
    }

    /**
     * Receives one record for each section reached by a search, in traversal
     * order. A record can be non-visible: such a section is reported for
     * ordering/region bookkeeping but does not expand the search.
     */
    public interface Visitor {
        /**
         * @param latticeIndex installed {@link SectionLattice} slot for the section
         * @param regionId owning render-region identifier
         * @param sectionIndex section's compact local index within its region
         * @param chunkX section x coordinate (in sections)
         * @param chunkY section y coordinate (in sections)
         * @param chunkZ section z coordinate (in sections)
         * @param meta compact collector metadata
         * @param visible whether the section passed the visibility tests
         */
        void visit(int latticeIndex, int regionId, int sectionIndex, int chunkX, int chunkY, int chunkZ, int meta, boolean visible);
    }
}
