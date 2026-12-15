package org.embeddedt.embeddium.impl.render.chunk;

import it.unimi.dsi.fastutil.longs.Long2ReferenceMap;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.*;
import org.embeddedt.embeddium.impl.common.util.TimeUtil;
import org.embeddedt.embeddium.impl.gl.device.CommandList;
import org.embeddedt.embeddium.impl.gl.device.RenderDevice;
import org.embeddedt.embeddium.impl.gl.profiling.TimerQueryManager;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildContext;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildOutput;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkTaskOutput;
import org.embeddedt.embeddium.impl.render.chunk.compile.executor.ChunkBuilder;
import org.embeddedt.embeddium.impl.render.chunk.compile.executor.ChunkJob;
import org.embeddedt.embeddium.impl.render.chunk.compile.executor.ChunkJobMetricsTracker;
import org.embeddedt.embeddium.impl.render.chunk.compile.executor.ChunkJobResult;
import org.embeddedt.embeddium.impl.render.chunk.compile.executor.ChunkJobCollector;
import org.embeddedt.embeddium.impl.render.chunk.compile.tasks.ChunkBuilderSortTask;
import org.embeddedt.embeddium.impl.render.chunk.compile.tasks.ChunkBuilderTask;
import org.embeddedt.embeddium.impl.render.chunk.cull.GpuOcclusionCuller;
import org.embeddedt.embeddium.impl.render.chunk.data.BuiltRenderSectionData;
import org.embeddedt.embeddium.impl.render.chunk.data.BuiltSectionMeshParts;
import org.embeddedt.embeddium.impl.render.chunk.data.MinecraftBuiltRenderSectionData;
import org.embeddedt.embeddium.impl.render.chunk.fog.FogService;
import org.embeddedt.embeddium.impl.render.chunk.lists.ChunkRenderList;
import org.embeddedt.embeddium.impl.render.chunk.lists.RenderListManager;
import org.embeddedt.embeddium.impl.render.chunk.lists.SectionGraph;
import org.embeddedt.embeddium.impl.render.chunk.lists.SectionTicker;
import org.embeddedt.embeddium.impl.render.chunk.lists.SortedRenderLists;
import org.embeddedt.embeddium.impl.render.chunk.metrics.RenderSectionMetricsTracker;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.AsyncOcclusionMode;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.EntityOcclusion;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.OcclusionCuller;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.RasterBudget;
import org.embeddedt.embeddium.impl.render.chunk.region.RenderRegion;
import org.embeddedt.embeddium.impl.render.chunk.region.RenderRegionManager;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.render.viewport.CameraTransform;
import org.embeddedt.embeddium.impl.common.util.MathUtil;
import org.embeddedt.embeddium.impl.render.viewport.SearchFrustum;
import org.embeddedt.embeddium.impl.render.viewport.Viewport;
import org.embeddedt.embeddium.impl.render.viewport.frustum.ShadowSearchFrustum;
import org.embeddedt.embeddium.impl.util.KoraFlags;
import org.embeddedt.embeddium.impl.util.PositionUtil;
import org.embeddedt.embeddium.impl.util.iterator.ByteIterator;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkSortOutput;
import org.embeddedt.embeddium.impl.render.chunk.sorting.CutPlaneIndex;
import org.embeddedt.embeddium.impl.render.chunk.sorting.PartitionTree;
import org.embeddedt.embeddium.impl.render.chunk.sorting.SortState;
import org.embeddedt.embeddium.impl.util.suppliers.ExpiringSupplier;
import org.jetbrains.annotations.Nullable;
import org.joml.*;

import java.lang.Math;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public abstract class RenderSectionManager {
    /**
     * When true, the section manager will continuously mark all sections as needing to be remeshed whenever the
     * update queue empties.
     */
    protected static final boolean CONTINUOUSLY_REMESH_WORLD = false;

    /**
     * How many frames' worth of dispatch the BFS may collect into the initial-build list. The list only needs to
     * outlast the interval between graph updates, and an overflow re-marks the graph dirty as soon as results are
     * uploaded, so a small multiple of the in-flight target is sufficient.
     */
    private static final int REBUILD_LIST_FRAMES = 2;

    private final ChunkBuilder builder;

    private final Thread renderThread = Thread.currentThread();

    private final RenderRegionManager regions;

    private final Long2ReferenceMap<RenderSection> sectionByPosition = new Long2ReferenceOpenHashMap<>();

    private final ConcurrentLinkedDeque<ChunkJobResult<? extends ChunkTaskOutput>> buildResults = new ConcurrentLinkedDeque<>();
    private final ConcurrentLinkedDeque<Runnable> asyncSubmittedTasks = new ConcurrentLinkedDeque<>();

    private final ChunkRenderer chunkRenderer;

    private final int renderDistance;

    /** {@link #cameraPosition}, rounded down to block coordinates */
    protected @Nullable Vector3ic cameraBlockPosition;

    // Kora: two camera positions used in turn, so that a moving camera allocates nothing per frame (upstream made a new
    // one each frame). One kept for a frame as the previous position is never the one written next. A rebuild task reads
    // the position later on a builder thread, so it gets its own copy (ModernRenderSectionManager.createRebuildTask).
    private final Vector3d[] cameraPositions = { new Vector3d(), new Vector3d() };

    protected Vector3d cameraPosition = this.cameraPositions[0];

    /** last frame's exact camera position */
    protected @Nullable Vector3d previousCameraPosition;

    private final CutPlaneIndex<RenderSection> cutPlaneIndex = new CutPlaneIndex<>();

    private final ChunkJobMetricsTracker.MetricsData treeSortMetrics = new ChunkJobMetricsTracker.MetricsData();
    private long treeStatsWindowStart = System.nanoTime();
    private int treeTriggersThisSecond, treeTriggersLastSecond;

    private final RenderPassConfiguration<?> renderPassConfiguration;

    public RenderPassConfiguration<?> getRenderPassConfiguration() {
        return this.renderPassConfiguration;
    }

    private final Set<TerrainRenderPass> disabledRenderPasses;

    private final int minSection, maxSection;

    // Lattice and search thread shared by the terrain and shadow passes.
    private final SectionGraph sectionGraph;

    protected final RenderListManager renderListManager;

    @Nullable
    protected final RenderListManager shadowRenderListManager;

    // Set by the shadow pass, which precedes the terrain pass in a frame and submits both searches. The terrain
    // pass of the same frame then skips re-running the search.
    private boolean shadowPassRanThisFrame;

    private boolean blockingResultsPending;

    // Shared by every section (one allocation, not one per section); installed on each RenderSection so its
    // packedMetadata changes fan out to the list manager mirror(s).
    private final RenderSection.MetadataSink metadataSink = this::pushSectionMetadata;

    protected final ReferenceSet<RenderSection> sectionsWithGlobalEntities = new ReferenceOpenHashSet<>();

    private final Object2ObjectOpenHashMap<TerrainRenderPass, TimerQueryManager> renderPassDrawTimers = new Object2ObjectOpenHashMap<>();

    protected final ReferenceSet<RenderSection> sectionsRequestingUpdate = new ReferenceOpenHashSet<>();

    /**
     * Kora: near changes first (the World Changes prompt's 1.4, decision 46: near the player, a block change shows by
     * the next frame; docs/blocks/PHASE1.md). A change in a section within {@link #NEAR_SECTIONS} sections of the
     * camera's is submitted to the builders by the next {@link #updateChunks}, ahead of every deferred job, whatever the
     * search's state and the frame's scheduling budget; its upload is the next frame's, as every build's. Upstream it
     * waited for the next search whenever one was due (the camera had moved, or a rebuild had changed the graph) or the
     * builders held their budget: a frame or more later. {@code -Dkora.engine.nearFirst=false}: upstream's way.
     */
    private static final boolean NEAR_FIRST = !"false".equals(System.getProperty("kora.engine.nearFirst"));

    /**
     * Kora: whether near changes first takes sections the last search didn't find visible too (docs/blocks/PHASE1.md 0,
     * decision 2: turning to a change made near the player shows it at once). {@code -Dkora.engine.nearFirst.unseen=false}
     * leaves those to a search that finds them visible, as upstream (for measuring what they cost).
     */
    private static final boolean NEAR_UNSEEN = !"false".equals(System.getProperty("kora.engine.nearFirst.unseen"));

    /** Kora: how far from the camera's section a change counts as near, in sections each way (the change timer's too). */
    public static final int NEAR_SECTIONS = 2;

    /** Kora: the near changes since the last {@link #updateChunks}, submitted there (NEAR_FIRST). */
    private final ReferenceSet<RenderSection> nearRebuilds = new ReferenceOpenHashSet<>();

    /**
     * Kora: the submissions so far (ChunkBuilderTask.submitted), counted on the render thread: a section keeps the result
     * of its newest one ({@link #filterChunkBuildResults}).
     */
    private long submissions;

    protected final ChunkJobMetricsTracker jobMetricsTracker = new ChunkJobMetricsTracker();

    protected final RenderSectionMetricsTracker sectionMetricsTracker = new RenderSectionMetricsTracker();

    public ChunkJobMetricsTracker getJobMetricsTracker() {
        return this.jobMetricsTracker;
    }

    public RenderSectionMetricsTracker getSectionMetricsTracker() {
        return this.sectionMetricsTracker;
    }

    @Deprecated
    public RenderSectionManager(RenderPassConfiguration<?> configuration, Supplier<ChunkBuildContext> contextSupplier,
                                BiFunction<RenderDevice, RenderPassConfiguration<?>, ChunkRenderer> chunkRenderer,
                                int renderDistance, CommandList commandList, int minSection, int maxSection,
                                int requestedThreads) {
        this(configuration, contextSupplier, chunkRenderer, renderDistance, commandList, minSection, maxSection, requestedThreads, false);
    }

    public RenderSectionManager(RenderPassConfiguration<?> configuration, Supplier<ChunkBuildContext> contextSupplier,
                                BiFunction<RenderDevice, RenderPassConfiguration<?>, ChunkRenderer> chunkRenderer,
                                int renderDistance, CommandList commandList, int minSection, int maxSection,
                                int requestedThreads, boolean hasShadowPass) {
        this.chunkRenderer = chunkRenderer.apply(RenderDevice.INSTANCE, configuration);

        this.renderPassConfiguration = configuration;

        this.builder = new ChunkBuilder(this::managedBlock, contextSupplier, requestedThreads);

        this.renderDistance = renderDistance;

        this.regions = new RenderRegionManager(commandList, this.renderPassConfiguration);

        this.minSection = minSection;
        this.maxSection = maxSection;
        this.stillRaster = !this.useRasterOcclusionCulling() && this.wantsStillRaster();
        this.entityOccluders = EntityOcclusion.enabled();
        AsyncOcclusionMode asyncMode = ASYNC_SEARCH ? AsyncOcclusionMode.EVERYTHING : this.getAsyncOcclusionMode();
        // Kora: vanilla's reach in the terrain search (KoraFlags.VANILLA_DISTANCE): the same render distance vanilla's view
        // area takes (Options.getEffectiveRenderDistance), the renderer made again when it changes.
        this.sectionGraph = new SectionGraph(this.minSection, this.maxSection, asyncMode, hasShadowPass, this.buildsOccluders(),
                KoraFlags.VANILLA_DISTANCE ? renderDistance : -1);
        this.renderListManager = new RenderListManager(this.sectionGraph, false, asyncMode, this.createSectionTicker());
        if (hasShadowPass) {
            this.shadowRenderListManager = new RenderListManager(this.sectionGraph, true, asyncMode, this.createSectionTicker());
        } else {
            this.shadowRenderListManager = null;
        }

        this.disabledRenderPasses = new ReferenceArraySet<>();
    }

    protected abstract AsyncOcclusionMode getAsyncOcclusionMode();

    // Kora: the raster occlusion culling only while the camera holds still. The raster runs inside the search, on the
    // render thread, and the search runs every frame the camera moves: there it cost fly-32 a third of its frames
    // (docs/PHASE2.md 2, "The raster, running"). Kora's default where the GPU can't cull (the 3.3 path, a Mac, without
    // indirect draws with a count); the options file's use_raster_occlusion_culling keeps upstream's raster in every
    // search instead. -Dkora.engine.stillRaster=true|false sets it either way.
    private final boolean stillRaster;
    private boolean cameraStill;
    private long cameraMovedAt;
    // Kora: whether the last search ran the raster for its own camera alone (createTerrainRenderList's exact).
    private boolean lastSearchExact;

    // Still means unmoved for this long, not since the last frame: the game's timer counts milliseconds, so above
    // 1000 FPS a flying camera often stands still for a frame.
    private static final long STILL_NANOS = 100_000_000L;

    // Kora: a search for candidates no search tested at most this often while the camera stands (EntityOcclusion#RETEST):
    // where entities keep coming into view or being spawned, four searches a second at most, not one a frame.
    private static final long RETEST_NANOS = 250_000_000L;
    private long retestedAt;

    // Kora: the terrain search off the render thread while the camera moves little (docs/PHASE2.md 1). Each frame draws
    // the search the frame before started on the search thread (upstream's asynchronous search), over a frustum
    // SearchFrustum widens by what a frame's move can bring into view; a frame that moved or turned further than that
    // since the last search, changed its field of view or entered another section searches on the render thread, as
    // before, so nothing shows a frame late. In fly-32 it took the search's 0.5 ms a frame off the render thread
    // (docs/PHASE2.md 2). -Dkora.engine.asyncSearch=false keeps every search on the render thread.
    private static final boolean ASYNC_SEARCH = !"false".equals(System.getProperty("kora.engine.asyncSearch"));
    private final SearchFrustum searchFrustum = new SearchFrustum();

    private boolean wantsStillRaster() {
        String flag = System.getProperty("kora.engine.stillRaster");

        if (flag != null) {
            return Boolean.parseBoolean(flag);
        }

        // Not where the GPU culling is turned off for a comparison (-Dkora.engine.gpuCulling=false).
        return GpuOcclusionCuller.ENABLED
                && !(this.chunkRenderer instanceof DefaultChunkRenderer renderer && renderer.hasGpuCulling());
    }

    /** Kora: whether the raster culls sections in some searches (the 3.3 path; the options file's raster). */
    protected boolean buildsRasterOccluders() {
        return this.stillRaster || this.useRasterOcclusionCulling();
    }

    // Kora: the occlusion culling of entities and block entities (EntityOcclusion, entities.culling), which needs the
    // raster: where the raster doesn't cull sections (the modern path, where the GPU does), it runs for the entities alone
    // in the searches off the render thread (createTerrainRenderList).
    private final boolean entityOccluders;

    /** Kora: whether the chunk builds make the raster's occluders, for sections or for the entities' culling. */
    protected boolean buildsOccluders() {
        return this.buildsRasterOccluders() || this.entityOccluders;
    }

    /**
     * Kora: called every frame with whether the view is as it was last frame (the camera's position and turn, and the
     * view-projection matrix: SimpleWorldRenderer.prepareFrame). The camera is still once it has stood for
     * {@link #STILL_NANOS}: GPU culling runs then (by default only then), and with the raster held to still views, the
     * first still frame searches again, with the raster for that view alone, when the last search didn't. A view that
     * changes after such a search searches again at once, on the render thread (SearchFrustum's exact search): view
     * bobbing settling and field-of-view effects change the view without moving the camera, which alone wouldn't.
     */
    public void setCameraStill(boolean unmoved) {
        long now = System.nanoTime();
        // Kora: the candidates the last frame drew that no search since the last join tested (EntityOcclusion#RETEST);
        // dropped while the camera moves, as more searches follow anyway.
        int untested = EntityOcclusion.takeUntestedRecorded();

        if (!unmoved) {
            this.cameraMovedAt = now;
            this.cameraStill = false;

            if (this.lastSearchExact) {
                this.markGraphDirty();
            }

            return;
        }

        boolean wasStill = this.cameraStill;
        this.cameraStill = now - this.cameraMovedAt >= STILL_NANOS;

        // Kora: a camera that has come to rest forgets its motion, so the next search has the smallest margins, and with
        // the entities' occlusion culling one search follows at once: the last one's raster was shrunk for the motion,
        // which walls one block thick don't survive (SearchFrustum#forgetMotion).
        if (this.cameraStill && !wasStill) {
            this.searchFrustum.forgetMotion();

            if (this.entityOccluders) {
                this.markGraphDirty();
            }
        }

        // Kora: the camera stands, and the last frame drew candidates no search tested: one more, which takes that frame's,
        // at most every RETEST_NANOS (EntityOcclusion#RETEST).
        if (untested > 0 && this.cameraStill && this.entityOccluders && EntityOcclusion.RETEST && now - this.retestedAt >= RETEST_NANOS) {
            this.retestedAt = now;
            this.markGraphDirty();

            if (EntityOcclusion.DEBUG) {
                EntityOcclusion.DEBUG_LOG.info("Kora culling: the camera stands and the last frame drew {} candidates no search tested: one more asked for", untested);
            }
        }

        if (this.buildsRasterOccluders() && this.cameraStill && !this.lastSearchExact) {
            this.markGraphDirty();
        }
    }

    // Kora: GPU occlusion culling while the camera moves too. At 1920 x 1080 it costs a moving frame about what it saves
    // from the air (fly-32 880 against 877 FPS only while still, fly-12 3% less with a 16% higher 1% low;
    // docs/PHASE2.md 5), and it takes out sections hidden in motion where much is hidden (caves, towns).
    // -Dkora.engine.gpuCullingInMotion=false culls only while the camera holds still (STILL_NANOS), where a frame draws the
    // last test's lists with no compute.
    private static final boolean GPU_CULLING_IN_MOTION = !"false".equals(System.getProperty("kora.engine.gpuCullingInMotion"));

    protected @Nullable SectionTicker createSectionTicker() {
        return null;
    }

    public void managedBlock(BooleanSupplier isDone) {
        while (!isDone.getAsBoolean()) {
            Runnable task = this.asyncSubmittedTasks.poll();
            if (task != null) {
                task.run();
            } else {
                LockSupport.parkNanos("Wait", 100000L);
            }
        }
    }

    public void runAsyncTasks() {
        Runnable task;

        while ((task = this.asyncSubmittedTasks.poll()) != null) {
            task.run();
        }

        this.renderPassDrawTimers.values().forEach(TimerQueryManager::updateTime);
    }

    /**
     * Whether terrain is being rendered for shadows.
     */
    public boolean isInShadowPass() {
        return false;
    }

    protected boolean isDebugInfoShown() {
        return false;
    }

    /**
     * Terrain-pass update: run the terrain search (unless the shadow pass already ran it this frame) and the
     * per-frame camera bookkeeping.
     */
    public void update(Viewport positionedViewport, int frame, boolean spectator) {
        if (!this.shadowPassRanThisFrame) {
            this.updateCameraPosition(positionedViewport);
        }

        if (this.shadowPassRanThisFrame) {
            // The shadow pass searched for this frame if the graph was dirty then. Any needsUpdate raised by
            // build results between the two passes carries over to the next frame.
            this.shadowPassRanThisFrame = false;
        } else {
            this.createTerrainRenderList(positionedViewport, null, frame, spectator);
        }

        this.checkTranslucencyChange();
    }

    /**
     * Shadow-pass update. The shadow pass runs before the terrain pass in a frame, so this first runs the terrain
     * search for the player viewport when one is due, then the shadow search.
     */
    public void updateForShadowPass(Viewport playerViewport, Viewport shadowViewport, int frame, boolean spectator) {
        if (this.shadowRenderListManager == null) {
            throw new IllegalStateException("No shadow pass configured");
        }

        this.updateCameraPosition(playerViewport);
        this.shadowPassRanThisFrame = true;

        if (this.renderListManager.isNeedsUpdate()) {
            this.createTerrainRenderList(playerViewport, null, frame, spectator);
        }

        Vector3fc lightVector = null;

        if (shadowViewport.getFrustum() instanceof ShadowSearchFrustum searchFrustum && searchFrustum.supportsOcclusionSearch()) {
            lightVector = new Vector3f(searchFrustum.shadowLightX(), searchFrustum.shadowLightY(), searchFrustum.shadowLightZ());
        }

        this.shadowRenderListManager.startShadowGraphUpdate(shadowViewport, frame, this.regions.getRegionIdsLength(),
                this.getSearchDistance(null), lightVector, this.getTargetQueueSize());
    }

    private void updateCameraPosition(Viewport positionedViewport) {
        if (this.cameraBlockPosition != null) {
            this.previousCameraPosition = this.cameraPosition;
        }

        this.cameraBlockPosition = positionedViewport.getBlockCoord();
        var transform = positionedViewport.getTransform();
        Vector3d next = this.cameraPosition == this.cameraPositions[0] ? this.cameraPositions[1] : this.cameraPositions[0];
        this.cameraPosition = next.set(transform.x, transform.y, transform.z);
    }

    public boolean hasShadowPass() {
        return this.shadowRenderListManager != null;
    }

    /**
     * Whether the shadow pass has already run this frame, in which case the terrain pass must not join the
     * searches it submitted.
     */
    public boolean didShadowPassRunThisFrame() {
        return this.shadowPassRanThisFrame;
    }

    private void checkTranslucencyChange() {
        long now = System.nanoTime();
        if (now - this.treeStatsWindowStart >= ChunkJobMetricsTracker.OBSERVATION_COUNT_TIME) {
            this.treeTriggersLastSecond = this.treeTriggersThisSecond;
            this.treeTriggersThisSecond = 0;
            this.treeSortMetrics.flipInterval();
            this.treeStatsWindowStart = now;
        }

        if(cameraBlockPosition == null)
            return;

        int camSectionX = PositionUtil.posToSectionCoord(cameraPosition.x);
        int camSectionY = PositionUtil.posToSectionCoord(cameraPosition.y);
        int camSectionZ = PositionUtil.posToSectionCoord(cameraPosition.z);

        this.scheduleTranslucencyUpdates(camSectionX, camSectionY, camSectionZ);
        this.scheduleTreeSortedUpdates();
    }

    private void scheduleTranslucencyUpdates(int camSectionX, int camSectionY, int camSectionZ) {
        var renderListManager = this.getCurrentRenderListManager();
        var rebuildLists = renderListManager.getRebuildLists().byUpdateType();
        var allowImportant = allowImportantRebuilds();
        var translucentPass = this.renderPassConfiguration.defaultTranslucentMaterial().pass;
        if (!this.hasTranslucencySortedSections()) {
            return;
        }
        // Kora: by index, without the iterators this allocated every frame (one for the lists, one per region).
        var renderLists = renderListManager.getRenderLists();
        for (int listIndex = 0, listCount = renderLists.getNumRegions(); listIndex < listCount; listIndex++) {
            ChunkRenderList entry = renderLists.get(listIndex);
            var region = entry.getRegion();
            if (!region.hasSectionsInPass(translucentPass)) {
                continue;
            }
            int sortCount = entry.getSectionsNeedingDynamicSortCount();
            if (sortCount == 0) {
                continue;
            }
            byte[] sortSections = entry.getSectionsNeedingDynamicSort();
            for (int sortIndex = 0; sortIndex < sortCount; sortIndex++) {
                var section = region.getSection(sortSections[sortIndex] & 0xFF);

                // tree-sorted sections are retriggered by scheduleTreeSortedUpdates() instead
                if (section == null || section.getSortMode() != RenderSection.SortMode.DYNAMIC) {
                    continue;
                }

                ChunkUpdateType update = ChunkUpdateType.getPromotionUpdateType(section.getPendingUpdate(), (allowImportant && this.shouldPrioritizeRebuild(section)) ? ChunkUpdateType.IMPORTANT_SORT : ChunkUpdateType.SORT);

                if (update == null) {
                    // We wouldn't be able to resort this section anyway
                    continue;
                }

                double dx = cameraPosition.x - section.lastCameraX;
                double dy = cameraPosition.y - section.lastCameraY;
                double dz = cameraPosition.z - section.lastCameraZ;
                double camDelta = (dx * dx) + (dy * dy) + (dz * dz);

                if (camDelta < 1) {
                    // Didn't move enough, ignore
                    continue;
                }

                boolean cameraChangedSection = camSectionX != PositionUtil.posToSectionCoord(section.lastCameraX) ||
                        camSectionY != PositionUtil.posToSectionCoord(section.lastCameraY) ||
                        camSectionZ != PositionUtil.posToSectionCoord(section.lastCameraZ);

                if (!cameraChangedSection && !section.isAlignedWithSectionOnGrid(camSectionX, camSectionY, camSectionZ)) {
                    continue;
                }

                section.setPendingUpdate(update);
                // Inject it into the appropriate list
                rebuildLists.get(update).add(section);

                section.lastCameraX = cameraPosition.x;
                section.lastCameraY = cameraPosition.y;
                section.lastCameraZ = cameraPosition.z;
            }
        }
    }

    /** Resorts tree-sorted sections whose cut planes this frame's movement crossed, visible or not */
    private void scheduleTreeSortedUpdates() {
        if (this.previousCameraPosition == null || this.cutPlaneIndex.size() == 0) {
            return;
        }

        this.cutPlaneIndex.query(
                this.previousCameraPosition.x, this.previousCameraPosition.y, this.previousCameraPosition.z,
                this.cameraPosition.x, this.cameraPosition.y, this.cameraPosition.z,
                this.treeSortTrigger
        );
    }

    // Kora: made once (the lambda captured this, so it was a new object every frame the camera moved).
    private final java.util.function.Consumer<RenderSection> treeSortTrigger = section -> {
        this.treeTriggersThisSecond++;
        this.scheduleTreeSort(section);
    };

    private void scheduleTreeSort(RenderSection section) {
        ChunkUpdateType update = ChunkUpdateType.getPromotionUpdateType(section.getPendingUpdate(),
                (allowImportantRebuilds() && this.shouldPrioritizeRebuild(section)) ? ChunkUpdateType.IMPORTANT_SORT : ChunkUpdateType.SORT);

        if (update == null) {
            // We wouldn't be able to resort this section anyway
            return;
        }

        section.setPendingUpdate(update);
        // Sorts order geometry for the player camera, so they go to the terrain queue even when build results are
        // processed during the shadow pass.
        this.renderListManager.getRebuildLists().byUpdateType().get(update).add(section);
    }

    /**
     * {@return true if the renderer should respect per-frame queue limits and not try to update as many chunks as
     * possible per frame}
     */
    protected boolean shouldRespectUpdateTaskQueueSizeLimit() {
        return true;
    }

    private void createTerrainRenderList(Viewport viewport, Matrix4fc projectionMatrix, int frame, boolean spectator) {
        final var searchDistance = this.getSearchDistance(projectionMatrix);
        final var useOcclusionCulling = this.shouldUseOcclusionCulling(viewport, spectator);

        // Kora: off the render thread, the search sees what one frame's move can bring into view, and a frame that
        // moved or turned further than that since the last search (or entered another section) searches here. A search
        // with the raster while the camera holds still is for this camera alone (exact): it culls as much as it can, and
        // the first frame that moves or turns searches here again.
        final boolean exact = ASYNC_SEARCH && this.cameraStill && this.buildsRasterOccluders();
        Viewport searchViewport = viewport;
        boolean inline = true;

        if (ASYNC_SEARCH) {
            inline = !this.searchFrustum.isWithinMargin(viewport);
            searchViewport = this.searchFrustum.widen(viewport, exact);
        }

        // With the raster in motion, not in a search on the render thread, where it would cost the frame what it saves.
        // Kora: only where the raster culls sections at all (buildsRasterOccluders); elsewhere it runs for the entities'
        // occlusion culling alone, likewise only off the render thread (a search here then finds no entity hidden).
        final boolean sectionRaster = this.buildsRasterOccluders()
                && (!this.stillRaster || this.cameraStill || (RASTER_IN_MOTION && ASYNC_SEARCH && !inline));
        final boolean entityRaster = !sectionRaster && this.entityOccluders && ASYNC_SEARCH && !inline;
        final boolean rasterAllowed = sectionRaster || entityRaster;
        float rasterErosion = 0f;
        int rasterDrawLimit = -1;

        // A search for this view alone needs no erosion: the view changing at all searches again (setCameraStill).
        if (ASYNC_SEARCH && rasterAllowed && !exact) {
            rasterErosion = rasterErosion(this.searchFrustum.moveMargin());
            rasterDrawLimit = this.nextRasterDrawLimit(frame, searchDistance);
        }

        this.lastSearchExact = sectionRaster && (exact || !ASYNC_SEARCH);
        this.lastSearchDrawLimited = rasterDrawLimit >= 0 && !inline;

        if (EntityOcclusion.DEBUG) {
            EntityOcclusion.DEBUG_LOG.info("Kora culling: search of frame {} submitted ({}), raster {}, camera {}", frame,
                    inline ? "on the render thread" : "off it",
                    sectionRaster ? "for sections" : entityRaster ? "for entities" : "none", this.cameraStill ? "still" : "moving");
        }

        this.renderListManager.startGraphUpdate(searchViewport, frame, this.regions.getRegionIdsLength(),
                searchDistance, useOcclusionCulling, rasterAllowed, ASYNC_SEARCH, rasterErosion, rasterDrawLimit, inline,
                this.getTargetQueueSize(), sectionRaster);
    }

    // Kora: the raster in every search off the render thread, the camera moving or not (the 3.3 path, where the GPU doesn't
    // cull; docs/PHASE2.md 1). The occluders are shrunk by how far the camera may move before a later frame draws the
    // search (rasterErosion), so whatever they hide from the search's camera stays hidden from that frame's. Measured
    // against the raster while still alone at 1920 x 1080 (three rounds, docs/PHASE2.md 5): fly-32 885 against 831 FPS,
    // fly-12 2960 against 2926, the lows even or better. -Dkora.engine.rasterInMotion=false runs the raster only while
    // the camera holds still.
    private static final boolean RASTER_IN_MOTION = !"false".equals(System.getProperty("kora.engine.rasterInMotion"));

    /**
     * Kora: how far in blocks the camera that draws a search may be from the search's, for the raster, given how far a
     * frame's camera may have moved and still draw it (SearchFrustum). The eye moves a little further than the camera:
     * view bobbing sways it by up to a fifth of a block per block walked, so half the margin again, and a sixty-fourth of
     * a block on top.
     */
    private static float rasterErosion(double moveMargin) {
        return (float) (1.5 * moveMargin + 1.0 / 64.0);
    }

    // Kora: how far (squared distance in sections) a moving search's raster draws occluders, testing every section
    // (OcclusionCuller#findVisible). What it hides in flight lies far off, behind distant terrain (fly-32: drawing out to
    // 14 sections hides nothing, out to 28 a sixth of the triangles), so it draws as far as the search can go without the
    // render thread waiting for it: further while the last search ended at least a quarter of a frame before the render
    // thread came to join it, back a fifth when under a sixteenth.
    private int rasterDrawLimit = 4 * RasterBudget.FLOOR;
    private boolean lastSearchDrawLimited;
    private int lastDrawLimitFrame = Integer.MIN_VALUE;
    private long lastDrawLimitNanos;
    private long frameNanos;

    // Kora: -Dkora.engine.rasterDrawLimit=<squared distance in sections> holds the draw limit fixed, to measure what each
    // distance culls and costs.
    private static final int PINNED_DRAW_LIMIT = Integer.getInteger("kora.engine.rasterDrawLimit", -1);

    private int nextRasterDrawLimit(int frame, float searchDistance) {
        if (PINNED_DRAW_LIMIT >= 0) {
            return PINNED_DRAW_LIMIT;
        }

        long now = System.nanoTime();

        if (frame == this.lastDrawLimitFrame + 1) {
            long interval = now - this.lastDrawLimitNanos;
            this.frameNanos = this.frameNanos == 0 ? interval : this.frameNanos + ((interval - this.frameNanos) >> 3);
        }

        this.lastDrawLimitFrame = frame;
        this.lastDrawLimitNanos = now;

        long slack = this.renderListManager.lastSearchSlackNanos();

        if (this.lastSearchDrawLimited && this.frameNanos > 0 && slack != Long.MIN_VALUE) {
            int ceiling = OcclusionCuller.reachableSquaredChunkDistance(searchDistance);

            if (slack < this.frameNanos / 16) {
                this.rasterDrawLimit = Math.max(RasterBudget.FLOOR, (this.rasterDrawLimit * 4) / 5);
            } else if (slack > this.frameNanos / 4) {
                this.rasterDrawLimit = Math.min(ceiling, this.rasterDrawLimit + Math.max(1, this.rasterDrawLimit >> 4));
            }
        }

        return this.rasterDrawLimit;
    }

    private int getTargetQueueSize() {
        if (this.shouldRespectUpdateTaskQueueSizeLimit()) {
            return (int) Math.min(Integer.MAX_VALUE, (long) this.builder.getTargetQueueSize() * REBUILD_LIST_FRAMES);
        } else {
            return Integer.MAX_VALUE;
        }
    }

    protected abstract boolean useFogOcclusion();

    protected abstract boolean useRasterOcclusionCulling();

    private float getSearchDistance(@Nullable Matrix4fc projectionMatrix) {
        float distance;

        if (this.useFogOcclusion()) {
            distance = this.getEffectiveRenderDistance(projectionMatrix);
        } else {
            distance = this.getRenderDistance();
        }

        return distance;
    }

    protected abstract boolean shouldUseOcclusionCulling(Viewport viewport, boolean spectator);

    public abstract FogService getFogService();

    private boolean hasTranslucencySortedSections() {
        // Kora: noted when the lists' passes are collected, instead of a stream over them every frame.
        return this.getCurrentRenderListManager().getRenderLists().hasSortedPass();
    }

    protected abstract boolean isSectionVisuallyEmpty(int x, int y, int z);

    public void onSectionAdded(int x, int y, int z) {
        long key = PositionUtil.packSection(x, y, z);

        if (this.sectionByPosition.containsKey(key)) {
            return;
        }

        RenderRegion region = this.regions.createForChunk(x, y, z);

        RenderSection renderSection = new RenderSection(region, x, y, z);
        region.addSection(renderSection);
        renderSection.setMetadataSink(this.metadataSink);

        this.sectionByPosition.put(key, renderSection);

        this.sectionGraph.attachRenderSection(renderSection);
        this.markGraphDirty();

        this.invalidateCachedSectionData(renderSection);

        if (this.isSectionVisuallyEmpty(x, y, z)) {
            this.updateSectionInfo(renderSection, RenderSection.EMPTY_DATA);
        } else {
            renderSection.setPendingUpdate(ChunkUpdateType.INITIAL_BUILD);
        }


        this.markGraphDirty();
    }

    public void onSectionRemoved(int x, int y, int z) {
        RenderSection section = this.sectionByPosition.remove(PositionUtil.packSection(x, y, z));

        if (section == null) {
            return;
        }

        RenderRegion region = section.getRegion();

        if (region != null) {
            region.removeSection(section);
        }

        this.invalidateCachedSectionData(section);

        this.updateSectionInfo(section, null);

        this.sectionGraph.detachRenderSection(section);
        this.markGraphDirty();

        this.sectionMetricsTracker.removeSection(section);

        this.cutPlaneIndex.remove(section);

        section.delete();

        this.markGraphDirty();
    }

    public void renderLayer(ChunkRenderMatrices matrices, TerrainRenderPass pass, CameraTransform occlusionCamera, CameraTransform camera) {
        if (disabledRenderPasses.contains(pass)) {
            return;
        }

        RenderDevice device = RenderDevice.INSTANCE;
        CommandList commandList = device.createCommandList();

        boolean shouldProfile = isDebugInfoShown();

        TimerQueryManager timer = null;

        if (shouldProfile) {
            timer = renderPassDrawTimers.computeIfAbsent(pass, $ -> new TimerQueryManager());
            timer.startProfiling();
        }

        try {
            this.chunkRenderer.render(matrices, commandList, this.getCurrentRenderListManager().getRenderLists(), pass, occlusionCamera, camera);
        } finally {
            if (shouldProfile) {
                timer.finishProfiling();
            }
        }

        commandList.flush();
    }

    /**
     * Kora: the terrain with GPU occlusion culling ({@link DefaultChunkRenderer#renderTerrainCulled}): every pass's
     * commands recorded for the frame, the opaque passes drawn. {@return false when the renderer doesn't cull on the
     * GPU, or the camera moves (GPU_CULLING_IN_MOTION), and nothing was drawn}
     */
    public boolean renderTerrainCulled(ChunkRenderMatrices matrices, List<TerrainRenderPass> opaquePasses,
                                       List<TerrainRenderPass> laterPasses, CameraTransform occlusionCamera,
                                       CameraTransform camera, int frame, int depthTexture, int depthWidth, int depthHeight) {
        if (!(this.chunkRenderer instanceof DefaultChunkRenderer renderer) || !renderer.hasGpuCulling()) {
            return false;
        }

        if (!GPU_CULLING_IN_MOTION && !this.cameraStill) {
            return false;
        }

        CommandList commandList = RenderDevice.INSTANCE.createCommandList();
        renderer.renderTerrainCulled(matrices, commandList, this.getCurrentRenderListManager().getRenderLists(),
                opaquePasses, laterPasses, this.disabledRenderPasses, occlusionCamera, camera,
                this.regions.getRegionIdsLength(), frame, depthTexture, depthWidth, depthHeight);
        commandList.flush();

        return true;
    }

    /**
     * Kora: draws passes whose commands {@link #renderTerrainCulled} recorded this frame. {@return false when it
     * recorded none this frame, and nothing was drawn}
     */
    public boolean drawRecordedPasses(ChunkRenderMatrices matrices, List<TerrainRenderPass> passes, CameraTransform camera, int frame) {
        if (!(this.chunkRenderer instanceof DefaultChunkRenderer renderer) || !renderer.hasRecordedFrame(frame)) {
            return false;
        }

        CommandList commandList = RenderDevice.INSTANCE.createCommandList();
        renderer.drawLaterPasses(matrices, commandList, passes, camera);
        commandList.flush();

        return true;
    }

    public boolean isSectionVisible(int x, int y, int z) {
        return this.getCurrentRenderListManager().isSectionVisible(x, y, z);
    }

    private boolean rebuildListHasUpdates() {
        for (var queue : this.getCurrentRenderListManager().getRebuildLists().byUpdateType().values()) {
            if (!queue.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Inject sections that requested a rebuild between graph updates into the appropriate rebuild lists.
     */
    private void promoteInterimRebuildList() {
        if (this.sectionsRequestingUpdate.isEmpty()) {
            return;
        }

        var rebuildLists = this.getCurrentRenderListManager().getRebuildLists().byUpdateType();
        boolean graphUpdatePending = this.getCurrentRenderListManager().isNeedsUpdate();

        for (var section : this.sectionsRequestingUpdate) {
            var updateType = section.getPendingUpdate();
            if (updateType == null) {
                // should never happen, but be defensive
                continue;
            }
            if (!graphUpdatePending || updateType.isImportant()) {
                rebuildLists.get(updateType).add(section);
            }
        }

        this.sectionsRequestingUpdate.clear();
    }

    public void updateChunks(boolean updateImmediately) {
        this.regions.update();
        this.jobMetricsTracker.tick();

        // Advance the scheduling controller once per frame, before any dispatch reads the budget. This runs only
        // on the main terrain pass so that an additional shadow pass in the same frame does not double-tick the
        // controller (which would halve its measured frame time); both passes share the same worker queue and
        // in-flight target.
        if (!this.isInShadowPass()) {
            this.builder.tickSchedulingBudget(this.jobMetricsTracker);
        }

        this.promoteInterimRebuildList();

        if (!this.nearRebuilds.isEmpty()) {
            this.submitNearRebuilds();
        }

        if (!rebuildListHasUpdates()) {
            if (CONTINUOUSLY_REMESH_WORLD && !this.getCurrentRenderListManager().getRebuildLists().hasAdditionalUpdates()) {
                this.scheduleRebuildAll();
            }
            return;
        }

        var blockingRebuilds = new ChunkJobCollector(Integer.MAX_VALUE, this.buildResults::add);
        var deferredRebuilds = new ChunkJobCollector(this.builder.getSchedulingBudget(), this.buildResults::add);

        this.submitRebuildTasks(blockingRebuilds, ChunkUpdateType.IMPORTANT_REBUILD);
        this.submitRebuildTasks(blockingRebuilds, ChunkUpdateType.IMPORTANT_SORT);

        this.submitRebuildTasks(updateImmediately ? blockingRebuilds : deferredRebuilds, ChunkUpdateType.REBUILD);
        this.submitRebuildTasks(updateImmediately ? blockingRebuilds : deferredRebuilds, ChunkUpdateType.INITIAL_BUILD);

        // Sorts fill whatever worker time the mesh dispatch left over, scaled by their measured relative cost
        var deferredSorts = new ChunkJobCollector(this.builder.getSortSchedulingBudget(), this.buildResults::add);
        this.submitRebuildTasks(updateImmediately ? blockingRebuilds : deferredSorts, ChunkUpdateType.SORT);

        blockingRebuilds.awaitCompletion(this.builder);
        this.blockingResultsPending |= blockingRebuilds.hasSubmittedJobs();

        // Tick singlethreaded rebuilds
        this.builder.tick();
    }

    /** Whether updateChunks waited on rebuilds whose results have not been uploaded yet. */
    public boolean hasBlockingResultsPending() {
        return this.blockingResultsPending;
    }

    public void uploadChunks() {
        this.blockingResultsPending = false;

        var results = this.collectChunkBuildResults();

        if (results.isEmpty()) {
            return;
        }

        // Ensure occlusion threads are stopped at this point, as we're about to mutate render section data.
        this.finishAllGraphUpdates();

        this.processChunkBuildResults(results);

        for (var result : results) {
            result.output().delete();
        }

        // Forcefully mark the graph as needing updates if the previous render list detected an overflow of the
        // update queue. This is necessary to queue those additional chunks. The terrain pass skips its upload after a
        // shadow pass, so the terrain lists are checked here too.
        if (this.renderListManager.getRebuildLists().hasAdditionalUpdates()
                || (this.isInShadowPass() && this.shadowRenderListManager != null && this.shadowRenderListManager.getRebuildLists().hasAdditionalUpdates())) {
            this.markGraphDirty();
        }
    }

    public final void tickVisibleRenders() {
        this.getCurrentRenderListManager().tickVisibleRenders();
    }

    private void processChunkBuildResults(ArrayList<ChunkJobResult.Success<? extends ChunkTaskOutput>> results) {
        var filtered = filterChunkBuildResults(results);

        if (ChangeTimes.ENABLED) {
            ChangeTimes.uploaded(filtered.size());
        }

        this.regions.uploadMeshes(RenderDevice.INSTANCE.createCommandList(), filtered, this::markGraphDirty);

        for (var holder : filtered) {
            var result = holder.output();

            // whether this result belongs to the most recently submitted build (Kora: by submission, which never ties;
            // two builds submitted between two searches share a buildTime)
            boolean latest = result.submitted >= result.render.getLastSubmission();

            if (result instanceof ChunkBuildOutput buildResult) {
                if (ChangeTimes.ENABLED) {
                    ChangeTimes.built(result.render, result.createdNanos);
                }
                boolean changed = this.updateSectionInfo(result.render, buildResult.info);

                if (changed) {
                    // The chunk graph must be rebuilt if the render section reports the info has changed. This
                    // could indicate an occlusion data update, block entity addition/removal, animated texture
                    // change, etc.
                    this.markGraphDirty();
                }

                // We only change the translucency info on full rebuilds, as sorts can keep using the same data
                this.updateTranslucencyInfo(result.render, buildResult.meshes, latest);
            }

            var job = result.render.getBuildCancellationToken();

            if (job != null && latest) {
                result.render.setBuildCancellationToken(null);
            }

            result.render.setLastBuiltFrame(result.buildTime);
            result.render.setLastBuiltSubmission(result.submitted);
            this.sectionMetricsTracker.updateSectionBuildDuration(result.render, holder.executionTimeNanos());
        }
    }

    /**
     * @param latestBuild whether the meshes come from the most recent submission; a stale build keeps its planes
     *                    indexed but leaves the camera bookkeeping to the build still in flight
     */
    private void updateTranslucencyInfo(RenderSection render, Map<TerrainRenderPass, BuiltSectionMeshParts> meshes, boolean latestBuild) {
        Map<TerrainRenderPass, SortState.Resortable> sortStates = new Reference2ObjectArrayMap<>();
        int highestIndex = RenderSection.NO_TRANSLUCENT_GEOMETRY;

        for(var entry : meshes.entrySet()) {
            if(!entry.getKey().isSorted()) {
                continue;
            }

            var state = Objects.requireNonNull(entry.getValue().sortState());

            highestIndex = Math.max(highestIndex, state.debugIndex());

            // Only resortable states survive compaction; everything else is already in its final order.
            if(state.compactForStorage() instanceof SortState.Resortable resortable) {
                sortStates.put(entry.getKey(), resortable);
            }
        }

        render.setTranslucencySortStates(sortStates.isEmpty() ? Collections.emptyMap() : sortStates, highestIndex);

        if (render.isTreeSorted()) {
            List<PartitionTree> trees = new ArrayList<>(sortStates.size());
            for (var state : sortStates.values()) {
                trees.add((PartitionTree) state);
            }

            this.cutPlaneIndex.put(render, PartitionTree.mergeCutPlanes(trees), render.getOriginX(), render.getOriginY(), render.getOriginZ());

            // The build sorted for the camera at submission (see submitRebuildTasks). A crossing since then happened
            // before the planes were indexed, so it has to be caught here or the order stays stale until the next one.
            int ox = render.getOriginX(), oy = render.getOriginY(), oz = render.getOriginZ();
            for (PartitionTree tree : trees) {
                if (latestBuild && tree.crossesCutPlane(render.lastCameraX - ox, render.lastCameraY - oy, render.lastCameraZ - oz,
                        this.cameraPosition.x - ox, this.cameraPosition.y - oy, this.cameraPosition.z - oz)) {
                    this.treeTriggersThisSecond++;
                    this.scheduleTreeSort(render);
                    break;
                }
            }

            // any crossing up to now was just handled. Dynamic sections keep the submission camera so that
            // scheduleTranslucencyUpdates still sees movement made during the build.
            if (latestBuild) {
                render.lastCameraX = this.cameraPosition.x;
                render.lastCameraY = this.cameraPosition.y;
                render.lastCameraZ = this.cameraPosition.z;
            }
        } else {
            // a rebuild that is no longer tree-sorted must drop its stale planes
            this.cutPlaneIndex.remove(render);
        }
    }

    // Section MetadataSink: mirrors a section's packed metadata into the graph-search lattice on every
    // packedMetadata mutation (visibility/visuals via setInfo, pending update, build-in-flight).
    private void pushSectionMetadata(RenderSection section) {
        this.sectionGraph.updateSectionMetadata(section.getChunkX(), section.getChunkY(), section.getChunkZ(),
                section.getPackedMetadata(), this::markGraphDirty);
    }

    /* overriders must call super (upstream: @MustBeInvokedByOverriders) */
    protected boolean updateSectionInfo(RenderSection render, @Nullable BuiltRenderSectionData info) {
        boolean firstBuild = render.getBuiltContext() == null && info != null;
        boolean changed = render.setInfo(info);

        if (firstBuild && !this.isWithinFadeExemptDistance(render)) {
            render.getRegion().updateSectionLoadTime(render);
        }

        if (changed) {
            if (!(info instanceof MinecraftBuiltRenderSectionData<?, ?> data)) {
                this.sectionsWithGlobalEntities.remove(render);
            } else if (!data.globalBlockEntities.isEmpty()) {
                this.sectionsWithGlobalEntities.add(render);
            }
        }

        return changed;
    }

    private static List<ChunkJobResult.Success<? extends ChunkTaskOutput>> filterChunkBuildResults(ArrayList<ChunkJobResult.Success<? extends ChunkTaskOutput>> outputs) {
        var map = new Reference2ReferenceLinkedOpenHashMap<RenderSection, ChunkJobResult.Success<? extends ChunkTaskOutput>>();

        // Kora: by submission rather than buildTime (the last search's frame), which two builds of one section share when
        // no search ran between them: an older build finishing alongside a newer one, or after it, was kept over it and
        // left the section showing the older state until its next change.
        for (var holder : outputs) {
            var output = holder.output();
            if (output.render.isDisposed() || output.submitted < output.render.getLastBuiltSubmission()) {
                continue;
            }

            var render = output.render;
            var previousHolder = map.get(render);

            if (previousHolder == null || previousHolder.output().submitted < output.submitted) {
                map.put(render, holder);
            }
        }

        return new ArrayList<>(map.values());
    }

    // Kora: one list refilled per call (every frame, most often with nothing), instead of a new one; its callers use it
    // before the next call.
    private final ArrayList<ChunkJobResult.Success<? extends ChunkTaskOutput>> chunkBuildResults = new ArrayList<>();

    private ArrayList<ChunkJobResult.Success<? extends ChunkTaskOutput>> collectChunkBuildResults() {
        ArrayList<ChunkJobResult.Success<? extends ChunkTaskOutput>> results = this.chunkBuildResults;
        results.clear();
        ChunkJobResult<? extends ChunkTaskOutput> result;

        while ((result = this.buildResults.poll()) != null) {
            if (result instanceof ChunkJobResult.Success<? extends ChunkTaskOutput> successfulResult) {
                this.jobMetricsTracker.collectMetrics(successfulResult);

                if (successfulResult.output() instanceof ChunkSortOutput sort && sort.render.isTreeSorted() && successfulResult.executionTimeNanos() >= 0) {
                    this.treeSortMetrics.collect(successfulResult.executionTimeNanos());
                }
                results.add(successfulResult);
            } else if (result instanceof ChunkJobResult.Failure<? extends ChunkTaskOutput> failure) {
                failure.abort();
            } else {
                throw new AssertionError();
            }
        }

        return results;
    }

    private void submitRebuildTasks(ChunkJobCollector collector, ChunkUpdateType type) {
        var queue = this.getCurrentRenderListManager().getRebuildLists().byUpdateType().get(type);

        int frame = this.getCurrentRenderListManager().getLastUpdatedFrame();

        int cameraX = (int) Math.floor(this.cameraPosition.x);
        int cameraY = (int) Math.floor(this.cameraPosition.y);
        int cameraZ = (int) Math.floor(this.cameraPosition.z);

        while (!queue.isEmpty() && collector.canOffer()) {
            RenderSection section = queue.remove();

            if (section.isDisposed()) {
                continue;
            }

            // The pending update type may have changed since this entry was queued. Cases:
            //   - A SORT was promoted to REBUILD (e.g. a block changed while a sort was pending):
            //     the section remains in the SORT queue but pendingUpdate is now REBUILD, so the
            //     SORT pass skips it and the REBUILD pass picks it up correctly.
            //   - The type was cleared by a prior pass in the same frame.
            //   - The type was set to null after the async BFS generated the list (authoritative
            //     guard against double submissions from a stale buildCancellationToken read).
            if (section.getPendingUpdate() != type) {
                continue;
            }

            ChunkBuilderTask<? extends ChunkTaskOutput> task = type.isSort() ? this.createSortTask(section, frame) : this.createRebuildTask(section, frame);

            if (task == null && type.isSort()) {
                // Ignore sorts that became invalid
                section.setPendingUpdate(null);
                continue;
            }

            long submitted = ++this.submissions;

            if (ChangeTimes.ENABLED) {
                ChangeTimes.submitted(false, type.isSort());
            }

            if (task != null) {
                task.submitted = submitted;

                // Prioritize by distance so sections that only became reachable (and thus schedulable) after their
                // neighbors were built still run ahead of farther sections that were queued in earlier frames.
                long priority = (long) section.getSquaredDistanceFromBlockCenter(cameraX, cameraY, cameraZ);
                var job = this.builder.scheduleTask(task, type.isImportant(), priority, collector::onJobFinished);
                collector.addSubmittedJob(job);

                section.setBuildCancellationToken(job);

                if (!type.isSort()) {
                    // Prevent further sorts from being performed on this section
                    section.clearTranslucencySortStates();

                    // the meshing task sorts its translucent geometry for this camera
                    section.lastCameraX = this.cameraPosition.x;
                    section.lastCameraY = this.cameraPosition.y;
                    section.lastCameraZ = this.cameraPosition.z;
                }
            } else {
                var empty = new ChunkBuildOutput(section, RenderSection.EMPTY_DATA, Reference2ReferenceMaps.emptyMap(), frame);
                if (ChangeTimes.ENABLED) {
                    empty.createdNanos = System.nanoTime();
                }
                empty.submitted = submitted;
                var result = new ChunkJobResult.Success<>(empty, -1);
                this.buildResults.add(result);

                section.setBuildCancellationToken(null);
            }

            section.setLastSubmittedFrame(frame);
            section.setLastSubmission(submitted);
            section.setPendingUpdate(null);
        }
    }

    /**
     * Kora: submits the near changes' rebuilds (NEAR_FIRST), as {@link #submitRebuildTasks} submits a REBUILD, but outside
     * the frame's budget and ahead of every deferred job ({@link ChunkBuilder#NEAR_PRIORITY}). A build of the section
     * that hasn't started is cancelled; one already running finishes and shows the changes it holds, until this
     * submission's result replaces it (a section keeps its newest result: {@link #filterChunkBuildResults}).
     */
    private void submitNearRebuilds() {
        int frame = this.getCurrentRenderListManager().getLastUpdatedFrame();

        int cameraX = (int) Math.floor(this.cameraPosition.x);
        int cameraY = (int) Math.floor(this.cameraPosition.y);
        int cameraZ = (int) Math.floor(this.cameraPosition.z);

        // no budget, and never awaited: the frame doesn't wait for these
        var collector = new ChunkJobCollector(Integer.MAX_VALUE, this.buildResults::add);

        for (RenderSection section : this.nearRebuilds) {
            // submitted already this frame, or no longer a rebuild (cleared, or raised to an important one)
            if (section.isDisposed() || section.getPendingUpdate() != ChunkUpdateType.REBUILD) {
                continue;
            }

            var previous = section.getBuildCancellationToken();

            // a build not started yet is cancelled: this one holds everything it would. One already running finishes,
            // showing the earlier changes sooner than this build would, and this one's result replaces it.
            if (previous != null && !(previous instanceof ChunkJob job && job.isStarted())) {
                previous.setCancelled();
                if (ChangeTimes.ENABLED) {
                    ChangeTimes.cancelled();
                }
            }

            var task = this.createRebuildTask(section, frame);
            long submitted = ++this.submissions;

            if (ChangeTimes.ENABLED) {
                ChangeTimes.submitted(true, false);
            }

            if (task != null) {
                task.submitted = submitted;
                long priority = ChunkBuilder.NEAR_PRIORITY + (long) section.getSquaredDistanceFromBlockCenter(cameraX, cameraY, cameraZ);
                var job = this.builder.scheduleTask(task, false, priority, collector::onJobFinished);

                section.setBuildCancellationToken(job);

                // as submitRebuildTasks: no sort of the old geometry, and the build sorts for this camera
                section.clearTranslucencySortStates();
                section.lastCameraX = this.cameraPosition.x;
                section.lastCameraY = this.cameraPosition.y;
                section.lastCameraZ = this.cameraPosition.z;
            } else {
                var empty = new ChunkBuildOutput(section, RenderSection.EMPTY_DATA, Reference2ReferenceMaps.emptyMap(), frame);
                if (ChangeTimes.ENABLED) {
                    empty.createdNanos = System.nanoTime();
                }
                empty.submitted = submitted;
                this.buildResults.add(new ChunkJobResult.Success<>(empty, -1));

                section.setBuildCancellationToken(null);
            }

            section.setLastSubmittedFrame(frame);
            section.setLastSubmission(submitted);
            section.setPendingUpdate(null);
        }

        this.nearRebuilds.clear();
    }

    /** Kora: whether section (x, y, z) is within {@link #NEAR_SECTIONS} sections of the camera's, as of the last search. */
    private boolean isNearCamera(int x, int y, int z) {
        var camera = this.cameraBlockPosition;
        return camera != null && Math.max(Math.abs(x - (camera.x() >> 4)),
                Math.max(Math.abs(y - (camera.y() >> 4)), Math.abs(z - (camera.z() >> 4)))) <= NEAR_SECTIONS;
    }

    protected abstract @Nullable ChunkBuilderTask<ChunkBuildOutput> createRebuildTask(RenderSection render, int frame);

    public ChunkBuilderSortTask createSortTask(RenderSection render, int frame) {
        if(render.getTranslucencySortStates().isEmpty())
            return null;
        return new ChunkBuilderSortTask(render, cameraPosition.x, cameraPosition.y, cameraPosition.z, frame, render.getTranslucencySortStates(), this.renderPassConfiguration);
    }

    public void markGraphDirty() {
        if (this.shadowRenderListManager != null) {
            this.shadowRenderListManager.setNeedsUpdate(true);
        }
        this.renderListManager.setNeedsUpdate(true);
    }

    public void finishAllGraphUpdates() {
        this.renderListManager.finishPreviousGraphUpdate();
        if (this.shadowRenderListManager != null) {
            this.shadowRenderListManager.finishPreviousGraphUpdate();
        }
    }

    /**
     * Whether {@link #update} must run in the current pass. In the terrain pass this is also true when the shadow
     * pass already ran the terrain search this frame, so that {@link #update} can consume that state.
     */
    public boolean needsUpdate() {
        if (this.isInShadowPass()) {
            return this.shadowRenderListManager.isNeedsUpdate();
        }
        return this.renderListManager.isNeedsUpdate() || this.shadowPassRanThisFrame;
    }

    public ChunkBuilder getBuilder() {
        return this.builder;
    }

    public void destroy() {
        this.finishAllGraphUpdates();

        this.builder.shutdown(); // stop all the workers, and cancel any tasks

        for (var result : this.collectChunkBuildResults()) {
            result.output().delete(); // delete resources for any pending tasks (including those that were cancelled)
        }

        this.renderListManager.destroy();
        if (this.shadowRenderListManager != null) {
            this.shadowRenderListManager.destroy();
        }
        this.sectionGraph.destroy();

        try (CommandList commandList = RenderDevice.INSTANCE.createCommandList()) {
            this.regions.delete(commandList);
            this.chunkRenderer.delete(commandList);
        }

        this.renderPassDrawTimers.values().forEach(TimerQueryManager::close);
        this.renderPassDrawTimers.clear();

        this.sectionsWithGlobalEntities.clear();
        this.nearRebuilds.clear();
    }

    public int getTotalSections() {
        return this.sectionByPosition.size();
    }

    public int getVisibleChunkCount() {
        var sections = 0;
        var iterator = this.getCurrentRenderListManager().getRenderLists().iterator();

        while (iterator.hasNext()) {
            var renderList = iterator.next();
            sections += renderList.getSectionsWithGeometryCount();
        }

        return sections;
    }

    public final void scheduleAsyncTask(Runnable runnable) {
        if (Thread.currentThread() == this.renderThread) {
            // Run immediately, otherwise the thread may deadlock waiting for itself
            runnable.run();
        } else {
            asyncSubmittedTasks.add(runnable);
        }
    }

    private void scheduleRebuildOffThread(int x, int y, int z, boolean important) {
        scheduleAsyncTask(() -> this.scheduleSectionForRebuild(x, y, z, important));
    }

    public final void scheduleRebuild(int x, int y, int z, boolean important) {
        if (Thread.currentThread() != renderThread) {
            this.scheduleRebuildOffThread(x, y, z, important);
            return;
        }

        this.scheduleSectionForRebuild(x, y, z, important);
    }

    protected void invalidateCachedSectionData(RenderSection section) {

    }

    /**
     * Kora: a change to section (x, y, z), where the engine has no section yet: its column, or one beside it, has no
     * blocks or light so far (ChunkTracker), though a neighbor's build may have copied it (KoraFlags#FRESH_COPIES).
     */
    protected void untrackedSectionChanged(int x, int y, int z) {

    }

    protected void scheduleSectionForRebuild(int x, int y, int z, boolean important) {
        RenderSection section = this.sectionByPosition.get(PositionUtil.packSection(x, y, z));

        if (section != null) {
            // Kora: near, decision 46's "sections around the player" (NEAR_FIRST, and the change timer's groups)
            boolean near = (NEAR_FIRST || ChangeTimes.ENABLED) && this.isNearCamera(x, y, z);

            if (ChangeTimes.ENABLED) {
                ChangeTimes.changed(section, this.isSectionVisible(x, y, z), near);
            }
            this.invalidateCachedSectionData(section);

            ChunkUpdateType pendingUpdate;

            if (allowImportantRebuilds() && (important || this.shouldPrioritizeRebuild(section))) {
                pendingUpdate = ChunkUpdateType.IMPORTANT_REBUILD;
            } else {
                pendingUpdate = ChunkUpdateType.REBUILD;
            }

            boolean requested = section.requestUpdate(pendingUpdate);

            // Kora: a near change goes to the next updateChunks, even one already pending (left for a search to find)
            if (NEAR_FIRST && near && section.getPendingUpdate() == ChunkUpdateType.REBUILD
                    && (NEAR_UNSEEN || this.isSectionVisible(x, y, z))) {
                this.nearRebuilds.add(section);
                return;
            }

            if (requested) {
                // Check importance using the section's new update type, as it may not be exactly what we requested
                important = section.getPendingUpdate().isImportant();

                if (important ||
                        (!this.getCurrentRenderListManager().isNeedsUpdate() &&
                            this.sectionsRequestingUpdate.size() < this.builder.getSchedulingBudget())) {
                    this.sectionsRequestingUpdate.add(section);
                } else {
                    this.markGraphDirty();
                }
            }
        } else {
            this.untrackedSectionChanged(x, y, z);
        }
    }

    public void scheduleRebuildAll() {
        for (var section : this.sectionByPosition.values()) {
            if (!this.isSectionVisuallyEmpty(section.getChunkX(), section.getChunkY(), section.getChunkZ())) {
                this.invalidateCachedSectionData(section);
                section.requestUpdate(ChunkUpdateType.REBUILD);
            }
        }
        this.markGraphDirty();
    }

    private static final float NEARBY_REBUILD_DISTANCE = MathUtil.square(16.0f);

    private static final float FADE_EXEMPT_DISTANCE = 768.0f;

    private boolean isWithinFadeExemptDistance(RenderSection section) {
        return this.cameraBlockPosition != null && section.getSquaredDistanceFromBlockCenter(this.cameraBlockPosition.x(), this.cameraBlockPosition.y(), this.cameraBlockPosition.z()) < FADE_EXEMPT_DISTANCE;
    }

    private boolean shouldPrioritizeRebuild(RenderSection section) {
        return this.cameraBlockPosition != null && section.getSquaredDistanceFromBlockCenter(this.cameraBlockPosition.x(), this.cameraBlockPosition.y(), this.cameraBlockPosition.z()) < NEARBY_REBUILD_DISTANCE;
    }

    /**
     * {@return true if rebuilds of chunks near the player should block the main thread, reduces flickering but will
     * potentially cause lag spikes}
     */
    protected boolean allowImportantRebuilds() {
        return false;
    }

    private float getEffectiveRenderDistance(@Nullable Matrix4fc projectionMatrix) {
        var color = this.getFogService().getFogColor();
        var alpha = color[3];
        var distance = this.getFogService().getFogCutoff();
        var shape = this.getFogService().getFogShapeIndex();

        var renderDistance = this.getRenderDistance();

        // The fog must be fully opaque in order to skip rendering of chunks behind it
        if (Math.abs(alpha - 1.0f) >= 1.0E-5F) {
            return renderDistance;
        }

        if (shape == FogService.FOG_SHAPE_PLANAR) {
            // The cullers measure the cylindrical distance max(|xz|, |y|) from the camera, which for spherical and
            // cylindrical fog is never larger than the distance the shader fogs by, so the cutoff can be used
            // as-is. Planar fog instead measures depth along the view axis, which is *smaller* than that distance,
            // so the cutoff has to be scaled up to the worst case before the cullers can use it.
            var secant = getMaximumFrustumSecant(projectionMatrix);

            if (secant == 0.0f) {
                // Not a projection we can bound the view cone of; assume fog can hide nothing.
                return renderDistance;
            }

            distance *= secant;
        }

        return Math.min(renderDistance, distance + 0.5f);
    }

    /**
     * Computes the largest factor by which a point inside the view frustum can be farther from the camera than its
     * depth along the view axis.
     *
     * <p>Computing from the projection rather than from the game's setting keeps this correct
     * under dynamic FOV, spyglasses, aspect ratio changes, temporal jitter, and any mod which alters the
     * projection.
     */
    private static float getMaximumFrustumSecant(@Nullable Matrix4fc projectionMatrix) {
        if (projectionMatrix == null) {
            return 0.0f;
        }

        // A perspective projection divides by -z (m23 = -1 before any scaling). An orthographic one (used by the
        // shadow pass) leaves w untouched, has no apex, and therefore no bounded view cone.
        float w = Math.abs(projectionMatrix.m23());

        if (w == 0.0f) {
            return 0.0f;
        }

        float tanX = (w + Math.abs(projectionMatrix.m20())) / Math.abs(projectionMatrix.m00());
        float tanY = (w + Math.abs(projectionMatrix.m21())) / Math.abs(projectionMatrix.m11());

        float secant = (float)Math.sqrt(1.0 + (tanX * tanX) + (tanY * tanY));

        // Rejects a degenerate projection (a zero or NaN term anywhere above lands here) rather than letting it
        // poison the search distance.
        if (!(secant >= 1.0f) || !Float.isFinite(secant)) {
            return 0.0f;
        }

        return secant;
    }

    private float getRenderDistance() {
        return this.renderDistance * 16.0f;
    }

    private RenderSection getRenderSection(int x, int y, int z) {
        return this.sectionByPosition.get(PositionUtil.packSection(x, y, z));
    }

    public Collection<RenderSection> getAllRenderSections() {
        return Collections.unmodifiableCollection(this.sectionByPosition.values());
    }

    private Object2LongMap<TerrainRenderPass> computeRenderPassTimingsMap() {
        Object2LongOpenHashMap<TerrainRenderPass> map = new Object2LongOpenHashMap<>();
        for (var entry : renderPassDrawTimers.entrySet()) {
            map.put(entry.getKey(), entry.getValue().getLastTime());
        }
        return map;
    }

    protected final Supplier<Object2LongMap<TerrainRenderPass>> renderPassTimingsDebounced = new ExpiringSupplier<>(this::computeRenderPassTimingsMap, 1, TimeUnit.SECONDS);

    public Collection<String> getDebugStrings() {
        List<String> list = new ArrayList<>();

        int count = 0, indexCount = 0;

        long deviceUsed = 0;
        long deviceAllocated = 0;

        long indexUsed = 0, indexAllocated = 0;

        for (var region : this.regions.getLoadedRegions()) {
            var resources = region.getResources();

            if (resources == null) {
                continue;
            }

            var buffer = resources.getGeometryArena();

            deviceUsed += buffer.getDeviceUsedMemoryL();
            deviceAllocated += buffer.getDeviceAllocatedMemoryL();

            var indexBuffer = resources.getIndexArena();

            if (indexBuffer != null) {
                indexUsed += indexBuffer.getDeviceUsedMemoryL();
                indexAllocated += indexBuffer.getDeviceAllocatedMemoryL();
                indexCount++;
            }

            count++;
        }

        list.add(String.format("G: %d/%d, I: %d/%d MiB (%d buffers)", MathUtil.toMib(deviceUsed), MathUtil.toMib(deviceAllocated), MathUtil.toMib(indexUsed), MathUtil.toMib(indexAllocated), count));
        list.add(String.format("Transfer Queue: %s", this.regions.getStagingBuffer().toString()));
        list.add("Vertex: " + this.renderPassConfiguration.getAllKnownRenderPasses()
                .map(pass -> pass.vertexType().getClass().getSimpleName() + " (" + pass.vertexFetchMode().name().toLowerCase(Locale.ROOT) + ")")
                .distinct()
                .collect(Collectors.joining(", ")));

        var rebuildLists = this.getCurrentRenderListManager().getRebuildLists();

        list.add(String.format("Chunk Queues: U=%02d (P0=%03d | P1=%03d | P2=%03d) S=%03d/%03d",
                this.buildResults.size(),
                rebuildLists.getUpdateCount(ChunkUpdateType.IMPORTANT_REBUILD),
                rebuildLists.getUpdateCount(ChunkUpdateType.REBUILD),
                rebuildLists.getUpdateCount(ChunkUpdateType.INITIAL_BUILD),
                rebuildLists.getUpdateCount(ChunkUpdateType.IMPORTANT_SORT),
                rebuildLists.getUpdateCount(ChunkUpdateType.SORT)
        ));

        var debugStats = renderListManager.getDebugStatistics();

        var counts = debugStats.renderPassCounts().object2IntEntrySet().stream().sorted(Comparator.comparingInt(e -> -e.getIntValue())).iterator();

        var timingMap = renderPassTimingsDebounced.get();

        while (counts.hasNext()) {
            var entry = counts.next();
            var duration = timingMap.getLong(entry.getKey());
            String time;
            if (duration == 0) {
                time = "?? ms";
            } else {
                time = TimeUtil.stringifyTime(duration, TimeUnit.NANOSECONDS);
            }

            list.add(entry.getKey().name() + " - " + entry.getIntValue() + " sections, " + time);
        }

        if (renderListManager.getRenderLists().getPasses().stream().anyMatch(TerrainRenderPass::isSorted)) {
            list.add(debugStats.getSortingString());
            list.add(String.format("Tree Sort: %d planes, %d trig/s, %d sorts/s, %s avg",
                    this.cutPlaneIndex.planeCount(), this.treeTriggersLastSecond,
                    this.treeSortMetrics.getObservationsInLastTimeInterval(),
                    TimeUtil.stringifyTime((long) this.treeSortMetrics.getAverageNanos(0), TimeUnit.NANOSECONDS)));
        }

        return list;
    }

    private RenderListManager getCurrentRenderListManager() {
        return isInShadowPass() ? this.shadowRenderListManager : this.renderListManager;
    }

    public SortedRenderLists getRenderLists() {
        return this.getCurrentRenderListManager().getRenderLists();
    }

    public boolean isSectionBuilt(int x, int y, int z) {
        var section = this.getRenderSection(x, y, z);
        return section != null && section.isBuilt();
    }

    public void onChunkAdded(int x, int z) {
        for (int y = this.minSection; y < this.maxSection; y++) {
            this.onSectionAdded(x, y, z);
        }
    }

    public void onChunkRemoved(int x, int z) {
        for (int y = this.minSection; y < this.maxSection; y++) {
            this.onSectionRemoved(x, y, z);
        }
    }

    public void toggleRenderingForTerrainPass(TerrainRenderPass pass) {
        if(this.disabledRenderPasses.contains(pass)) {
            this.disabledRenderPasses.remove(pass);
        } else {
            this.disabledRenderPasses.add(pass);
        }
    }

    public final Collection<RenderSection> getSectionsWithGlobalEntities() {
        return ReferenceSets.unmodifiable(this.sectionsWithGlobalEntities);
    }

    public String getTickerDebugString() {
        return this.getCurrentRenderListManager().getTickerDebugString();
    }
}
