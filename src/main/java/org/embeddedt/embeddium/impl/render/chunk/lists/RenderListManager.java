package org.embeddedt.embeddium.impl.render.chunk.lists;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.AsyncOcclusionMode;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.EntityOcclusion;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.SectionLattice;
import org.embeddedt.embeddium.impl.render.chunk.RenderSection;
import org.embeddedt.embeddium.impl.render.chunk.sorting.SortState;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.render.viewport.Viewport;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3fc;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Owns the render lists of one pass (terrain, or the shadow pass) and the search that produces them. The lattice
 * and search thread are shared between passes through {@link SectionGraph}.
 */
public class RenderListManager {
    @NotNull
    private SortedRenderLists renderLists;
    @NotNull
    private ChunkRebuildLists rebuildLists;

    public @NotNull SortedRenderLists getRenderLists() {
        return this.renderLists;
    }

    public @NotNull ChunkRebuildLists getRebuildLists() {
        return this.rebuildLists;
    }

    private final SectionGraph graph;
    private final SectionLattice lattice;
    // Whether this manager produces the shadow pass's lists. The shadow search is orthographic and receiver-driven;
    // the terrain search is the camera-rooted one with the angular frustum clamp.
    private final boolean shadow;
    // Whether this pass's searches run on the shared search thread rather than inline.
    private final boolean async;

    // Non-null for the duration of an in-progress graph search (already completed when the search ran inline).
    private CompletableFuture<VisibleChunkCollector> currentOcclusionFuture;
    // Kora: a search handed to the graph's search thread without a future (SectionGraph.handOff), not yet joined.
    private boolean handedOff;

    private boolean needsUpdate = true;

    private int lastUpdatedFrame;

    public boolean isNeedsUpdate() {
        return this.needsUpdate;
    }

    public void setNeedsUpdate(boolean needsUpdate) {
        this.needsUpdate = needsUpdate;
    }

    public int getLastUpdatedFrame() {
        return this.lastUpdatedFrame;
    }

    // KORA: a count of the visibility every manager has published (its snapshot and frame), which an entity's kept
    // section answer was read from (SimpleWorldRenderer#isBoxVisible). Render thread only; never zero, which no kept
    // answer is read from.
    private static int visibilityGeneration = 1;

    /** KORA: the count of published visibility (a new search's, a new manager's): an answer read at another is stale. */
    public static int visibilityGeneration() {
        return visibilityGeneration;
    }

    private static void visibilityChanged() {
        visibilityGeneration = visibilityGeneration == Integer.MAX_VALUE ? 1 : visibilityGeneration + 1;
    }

    private int pendingLastUpdatedFrame;

    @NotNull
    private SectionLattice.VisibilitySnapshot visibilitySnapshot = SectionLattice.VisibilitySnapshot.EMPTY;

    // Snapshot produced by the in-progress search. Written on the async thread; read on the render thread
    // in finishPreviousGraphUpdate() after join() establishes happens-before, then published to visibilitySnapshot.
    @Nullable
    private SectionLattice.VisibilitySnapshot pendingVisibilitySnapshot;

    @Nullable
    private final SectionTicker sectionTicker;

    public record RenderListDebugStatistics(Object2IntOpenHashMap<TerrainRenderPass> renderPassCounts, int[] sortingSectionCounts) {
        public String getSortingString() {
            StringBuilder sb = new StringBuilder();

            sb.append("Sorting: ");
            String[] names = SortState.DEBUG_NAMES;
            for (int i = 0; i < names.length; i++) {
                sb.append(names[i]);
                sb.append('=');
                sb.append(sortingSectionCounts[i]);
                if((i + 1) < names.length) {
                    sb.append(", ");
                }
            }

            return sb.toString();
        }
    }

    private RenderListDebugStatistics debugStatistics;

    /**
     * @param graph  the lattice and search thread shared with the other pass's manager
     * @param shadow whether this manager serves the shadow pass
     * @param mode   which passes search asynchronously: {@code EVERYTHING} for both, {@code ONLY_SHADOW} for the
     *               shadow pass alone, {@code NONE} for neither
     */
    public RenderListManager(SectionGraph graph, boolean shadow, AsyncOcclusionMode mode, @Nullable SectionTicker sectionTicker) {
        this.graph = graph;
        this.lattice = graph.getLattice();
        this.shadow = shadow;
        this.async = mode == AsyncOcclusionMode.EVERYTHING || (shadow && mode == AsyncOcclusionMode.ONLY_SHADOW);
        this.sectionTicker = sectionTicker;
        this.renderLists = SortedRenderLists.empty();
        this.rebuildLists = ChunkRebuildLists.empty();
        // KORA: a new manager answers from an empty snapshot
        visibilityChanged();
    }

    /**
     * Start the terrain search from the camera section. Only valid on the terrain manager.
     *
     * @param rasterAllowed Kora: whether the search may use the raster (by default only while the camera holds still)
     * @param forLaterFrames Kora: whether the result may be drawn from a camera up to a block away (the search off the
     *                       render thread), which keeps the search's angle refinement conservative
     * @param rasterErosion Kora: how far in blocks the camera that draws the result may be from this one, for the raster
     *                      (OcclusionCuller#findVisible)
     * @param rasterDrawLimit Kora: the squared distance in sections out to which the raster draws occluders, testing every
     *                        section, or -1 for its own budget (OcclusionCuller#findVisible)
     * @param inline Kora: run the search now, on this thread, even when this manager's searches are asynchronous
     * @param rasterCullsSections Kora: whether the raster culls sections or serves the occlusion culling of entities
     *                            alone (OcclusionCuller#findVisible)
     */
    public void startGraphUpdate(Viewport viewport, int frame, int regionIdsLength, float searchDistance, boolean useOcclusionCulling,
                                 boolean rasterAllowed, boolean forLaterFrames, float rasterErosion, int rasterDrawLimit,
                                 boolean inline, int targetQueueSize, boolean rasterCullsSections) {
        if (this.shadow) {
            throw new IllegalStateException("startGraphUpdate is for the terrain pass; use startShadowGraphUpdate");
        }

        this.lattice.ensureWindowCovers(viewport.getChunkCoord(), searchDistance);

        this.searchUseOcclusionCulling = useOcclusionCulling;
        this.searchRasterAllowed = rasterAllowed;
        this.searchForLaterFrames = forLaterFrames;
        this.searchRasterErosion = rasterErosion;
        this.searchRasterDrawLimit = rasterDrawLimit;
        this.searchRasterCullsSections = rasterCullsSections;
        this.searchLightVector = null;
        // Kora: the entities' boxes recorded since the last terrain search, for its raster (EntityOcclusion).
        this.searchCandidates = EntityOcclusion.takeForSearch();
        this.submitSearch(frame, regionIdsLength, targetQueueSize, viewport, searchDistance, inline);
    }

    // Kora: the search's parameters, kept in fields for the search task made once below, rather than captured by two
    // lambdas per search; and two collectors used in turn (see VisibleChunkCollector). Written before a search is
    // submitted and read by it, which the executor's hand-off orders when it runs on the search thread.
    private final VisibleChunkCollector[] collectors = { new VisibleChunkCollector(), new VisibleChunkCollector() };
    private int nextCollector;
    private VisibleChunkCollector searchVisitor;
    private Viewport searchViewport;
    private float searchDistance;
    private int searchRegionIdsLength;
    private int searchFrame;
    private boolean searchUseOcclusionCulling;
    // Kora: whether the terrain search may use the raster (RenderSectionManager: by default only while the camera holds
    // still), whether its result may be drawn from a camera up to a block away (the search off the render thread), and
    // how far that camera may be, for the raster.
    private boolean searchRasterAllowed;
    private boolean searchForLaterFrames;
    private float searchRasterErosion;
    private int searchRasterDrawLimit = -1;
    // Kora: whether the raster culls sections (else it serves the entities alone), and the candidates of the occlusion
    // culling the terrain search holds from its submission to its join (EntityOcclusion; null in the shadow pass).
    private boolean searchRasterCullsSections = true;
    private EntityOcclusion.@Nullable Candidates searchCandidates;
    private @Nullable Vector3fc searchLightVector;
    // Kora: when the last search ended, written by it and read after it's joined (the join orders it), and when the render
    // thread came to join a search off it (lastSearchSlackNanos).
    private long searchEndNanos;
    private long joinNanos;
    private boolean lastJoinTimed;
    private final Supplier<VisibleChunkCollector> searchTask = this::runSearch;
    // An inline search's result, from submitSearch to finishPreviousGraphUpdate (no future needed).
    private @Nullable VisibleChunkCollector inlineResult;

    private VisibleChunkCollector runSearch() {
        var visitor = this.searchVisitor;

        if (this.shadow) {
            this.lattice.ensureWindowCovers(this.searchViewport.getChunkCoord(), this.searchDistance);
            this.pendingVisibilitySnapshot = this.lattice.findShadowVisible(visitor, this.searchViewport, this.searchDistance,
                    this.searchRegionIdsLength, this.searchLightVector, this.searchFrame);
        } else {
            this.pendingVisibilitySnapshot = this.lattice.findVisible(visitor, this.searchViewport, this.searchDistance,
                    this.searchRegionIdsLength, this.searchUseOcclusionCulling, true, this.searchRasterAllowed,
                    this.searchForLaterFrames, this.searchRasterErosion, this.searchRasterDrawLimit,
                    this.searchRasterCullsSections, this.searchCandidates, this.searchFrame);
        }

        // Sort the rebuild lists here rather than on the render thread when the result is joined
        visitor.finishRebuildLists();

        // WARNING: when async, this runs on the search thread.
        // SectionTicker.onRenderListUpdated() must be safe to call off the render thread.
        if (this.sectionTicker != null) {
            this.sectionTicker.onRenderListUpdated(visitor.getSortedRenderLists());
        }

        this.searchEndNanos = System.nanoTime();
        return visitor;
    }

    /**
     * Kora: how long before the render thread came to join it the last search off the render thread had ended, in
     * nanoseconds (negative: the render thread waited for it), or {@link Long#MIN_VALUE} if the last search ran inline.
     */
    public long lastSearchSlackNanos() {
        return this.lastJoinTimed ? this.joinNanos - this.searchEndNanos : Long.MIN_VALUE;
    }

    /**
     * Start the shadow search. Only valid on the shadow manager, and only after the terrain manager has submitted
     * its search for this frame.
     *
     * @param lightVector unit vector toward the shadow light, or {@code null} to run the frustum-only scan instead
     */
    public void startShadowGraphUpdate(Viewport shadowViewport, int frame, int regionIdsLength, float searchDistance, @Nullable Vector3fc lightVector, int targetQueueSize) {
        if (!this.shadow) {
            throw new IllegalStateException("startShadowGraphUpdate is for the shadow pass; use startGraphUpdate");
        }

        this.searchUseOcclusionCulling = false;
        this.searchLightVector = lightVector;
        this.submitSearch(frame, regionIdsLength, targetQueueSize, shadowViewport, searchDistance, false);
    }

    private void submitSearch(int frame, int regionIdsLength, int targetQueueSize, Viewport viewport, float searchDistance,
                              boolean inline) {
        if (this.currentOcclusionFuture != null || this.inlineResult != null || this.handedOff) {
            throw new IllegalStateException("Occlusion work in progress while trying to submit next task");
        }

        // The other collector's results are the ones installed now, so this one's can be reset.
        var visitor = this.collectors[this.nextCollector];
        this.nextCollector ^= 1;
        visitor.reset(this.lattice, frame, regionIdsLength, targetQueueSize, viewport.getBlockCoord());

        this.searchVisitor = visitor;
        this.searchViewport = viewport;
        this.searchDistance = searchDistance;
        this.searchRegionIdsLength = regionIdsLength;
        this.searchFrame = frame;

        this.pendingLastUpdatedFrame = frame;

        if (this.async && !inline) {
            // Kora: to the search thread without allocating, where the graph has one (SearchHandoff).
            if (this.graph.handOff(this.searchTask)) {
                this.handedOff = true;
            } else {
                this.currentOcclusionFuture = this.graph.submit(this.searchTask, true);
            }
        } else {
            this.inlineResult = this.graph.runInline(this.searchTask);
            this.finishPreviousGraphUpdate();
        }

        this.needsUpdate = false;
    }

    public void finishPreviousGraphUpdate() {
        VisibleChunkCollector visitor = null;

        if (this.inlineResult != null) {
            visitor = this.inlineResult;
            this.inlineResult = null;
            this.lastJoinTimed = false;
        } else if (this.handedOff) {
            this.joinNanos = System.nanoTime();
            visitor = this.graph.joinHandedOff();
            this.handedOff = false;
            this.lastJoinTimed = true;
        } else if (currentOcclusionFuture != null) {
            this.joinNanos = System.nanoTime();
            visitor = currentOcclusionFuture.join();
            this.lastJoinTimed = true;
        }

        if (visitor != null) {
            this.renderLists = visitor.createRenderLists();
            this.rebuildLists = visitor.getRebuildLists();

            // Publish the finished search's snapshot before advancing lastUpdatedFrame, so any concurrent
            // reader that observes the new frame also observes the snapshot produced for it.
            this.visibilitySnapshot = this.pendingVisibilitySnapshot;
            this.pendingVisibilitySnapshot = null;

            this.currentOcclusionFuture = null;
            this.lastUpdatedFrame = this.pendingLastUpdatedFrame;
            // KORA: what isSectionVisible answers changed with them
            visibilityChanged();

            this.debugStatistics = null;

            // Kora: the frame that draws this search's sections takes its verdicts on entities (EntityOcclusion).
            if (this.searchCandidates != null) {
                EntityOcclusion.publish(this.searchCandidates, this.lastUpdatedFrame, !this.lastJoinTimed);
                this.searchCandidates = null;
            }

            this.graph.onSearchJoined();
        }

        // Run tasks deferred while searches were in flight. The join() above establishes happens-before,
        // so the search thread's writes to the lattice arrays are visible here. A no-op while the other
        // pass's search is still running.
        this.graph.runDeferredTasks();
    }

    public void destroy() {
        // KORA: answers read from this manager stand for nothing once it's gone
        visibilityChanged();

        if (this.handedOff) {
            this.graph.joinHandedOff();
            this.handedOff = false;
            this.graph.onSearchJoined();
        }

        if (currentOcclusionFuture != null) {
            currentOcclusionFuture.join();
            currentOcclusionFuture = null;
            this.graph.onSearchJoined();
        }
    }

    public boolean isSectionVisible(int x, int y, int z) {
        return this.visibilitySnapshot.isSectionVisible(x, y, z, this.lastUpdatedFrame);
    }

    public void tickVisibleRenders() {
        if (this.sectionTicker != null) {
            this.sectionTicker.tickVisibleRenders();
        }
    }


    public RenderListDebugStatistics getDebugStatistics() {
        if (this.debugStatistics == null) {
            this.debugStatistics = computeDebugStatistics();
        }
        return this.debugStatistics;
    }

    public String getTickerDebugString() {
        if (this.sectionTicker == null) {
            return "";
        }
        return this.sectionTicker.getDebugString();
    }

    private RenderListDebugStatistics computeDebugStatistics() {
        Object2IntOpenHashMap<TerrainRenderPass> renderPassCounts = new Object2IntOpenHashMap<>();

        var iterator = renderLists.iterator();

        int[] sectionCounts = new int[SortState.DEBUG_NAMES.length];

        boolean isSorting = renderLists.getPasses().stream().anyMatch(TerrainRenderPass::isSorted);

        while (iterator.hasNext()) {
            var renderList = iterator.next();

            if (renderList.getSectionsWithGeometryCount() == 0) {
                continue;
            }

            var region = renderList.getRegion();

            for (TerrainRenderPass pass : region.getPasses()) {
                int numToAdd = 0;
                var storage = region.getStorage(pass);
                var iter = Objects.requireNonNull(renderList.sectionsWithGeometryIterator());

                while (iter.hasNext()) {
                    int sectionIndex = iter.nextByteAsInt();

                    if (storage.getSliceMask(sectionIndex) != 0) {
                        numToAdd++;
                    }
                }

                if (numToAdd > 0) {
                    renderPassCounts.addTo(pass, numToAdd);
                }
            }

            if (isSorting) {
                var iter = Objects.requireNonNull(renderList.sectionsWithGeometryIterator());

                while (iter.hasNext()) {
                    int sectionIndex = iter.nextByteAsInt();
                    var section = region.getSection(sectionIndex);

                    // Do not count sections without translucent data
                    if(section == null || section.getHighestSortingIndex() == RenderSection.NO_TRANSLUCENT_GEOMETRY) {
                        continue;
                    }

                    sectionCounts[section.getHighestSortingIndex()]++;
                }
            }
        }

        return new RenderListDebugStatistics(renderPassCounts, sectionCounts);
    }
}
