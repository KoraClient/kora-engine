package org.embeddedt.embeddium.impl.render.terrain;

import org.embeddedt.embeddium.impl.common.util.NativeBuffer;
import org.embeddedt.embeddium.impl.gl.device.CommandList;
import org.embeddedt.embeddium.impl.gl.device.RenderDevice;
import org.embeddedt.embeddium.impl.render.chunk.ChunkRenderMatrices;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.EntityOcclusion;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.SectionAnswerKept;
import org.embeddedt.embeddium.impl.render.chunk.RenderPassConfiguration;
import org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager;
import org.embeddedt.embeddium.impl.render.chunk.data.MinecraftBuiltRenderSectionData;
import org.embeddedt.embeddium.impl.render.chunk.lists.ChunkRenderList;
import org.embeddedt.embeddium.impl.render.chunk.lists.RenderListManager;
import org.embeddedt.embeddium.impl.render.chunk.lists.SortedRenderLists;
import org.embeddedt.embeddium.impl.render.chunk.map.ChunkTracker;
import org.embeddedt.embeddium.impl.render.chunk.map.ChunkTrackerHolder;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.render.viewport.CameraTransform;
import org.embeddedt.embeddium.impl.render.viewport.SearchFrustum;
import org.embeddedt.embeddium.impl.render.viewport.Viewport;
import org.embeddedt.embeddium.impl.util.*;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.Consumer;

/**
 * Provides an extension to a game's regular world renderer.
 */
public abstract class SimpleWorldRenderer<WORLD, SECTIONMANAGER extends RenderSectionManager, LAYER, BLOCKENTITY, BLOCKENTITY_RENDER_CONTEXT> {
    protected WORLD world;
    protected int renderDistance;

    /**
     * The camera as the terrain pass sees it. Kora: a holder the caller refills every frame and the renderer copies,
     * rather than a record allocated per frame (CLAUDE.md decision 3: no allocations per frame). Equal as the record was.
     */
    public static final class CameraState {
        private double x, y, z, pitch, yaw;
        private float fogDistance;

        public CameraState() {
        }

        public CameraState(double x, double y, double z, double pitch, double yaw, float fogDistance) {
            this.set(x, y, z, pitch, yaw, fogDistance);
        }

        public CameraState set(double x, double y, double z, double pitch, double yaw, float fogDistance) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.pitch = pitch;
            this.yaw = yaw;
            this.fogDistance = fogDistance;
            return this;
        }

        public CameraState set(CameraState other) {
            return this.set(other.x, other.y, other.z, other.pitch, other.yaw, other.fogDistance);
        }

        public double x() { return this.x; }
        public double y() { return this.y; }
        public double z() { return this.z; }
        public double pitch() { return this.pitch; }
        public double yaw() { return this.yaw; }
        public float fogDistance() { return this.fogDistance; }

        @Override
        public boolean equals(Object o) {
            return o instanceof CameraState that
                    && Double.compare(this.x, that.x) == 0 && Double.compare(this.y, that.y) == 0 && Double.compare(this.z, that.z) == 0
                    && Double.compare(this.pitch, that.pitch) == 0 && Double.compare(this.yaw, that.yaw) == 0
                    && Float.compare(this.fogDistance, that.fogDistance) == 0;
        }

        @Override
        public int hashCode() {
            int hash = Double.hashCode(this.x);
            hash = 31 * hash + Double.hashCode(this.y);
            hash = 31 * hash + Double.hashCode(this.z);
            hash = 31 * hash + Double.hashCode(this.pitch);
            hash = 31 * hash + Double.hashCode(this.yaw);
            return 31 * hash + Float.hashCode(this.fogDistance);
        }
    }

    // Kora: the renderer's own copy of the last camera (the caller's holder changes every frame).
    protected final CameraState lastCameraState = new CameraState();
    protected boolean hasLastCameraState;

    // Kora: the player view's view-projection matrix as of its last change, for telling a still view (prepareFrame).
    private final org.joml.Matrix4f lastViewMatrix = new org.joml.Matrix4f();
    private boolean hasLastViewMatrix;

    protected Viewport currentViewport;

    protected SECTIONMANAGER renderSectionManager;

    public SECTIONMANAGER getRenderSectionManager() {
        return this.renderSectionManager;
    }

    public void setWorld(WORLD world) {
        // Check that the world is actually changing
        if (this.world == world) {
            return;
        }

        // Kora: everything kept from the world is read again (WorldChanges).
        org.embeddedt.embeddium.impl.render.chunk.WorldChanges.bump();

        // If we have a world is already loaded, unload the renderer
        if (this.world != null) {
            // Kora: a change to another world keeps the staging buffer for the next renderer; leaving the world doesn't
            this.unloadWorld(world == null);
        }

        // If we're loading a new world, load the renderer
        if (world != null) {
            this.loadWorld(world);
        }
    }

    protected void loadWorld(WORLD world) {
        this.world = world;

        try (CommandList commandList = RenderDevice.INSTANCE.createCommandList()) {
            this.initRenderer(commandList);
        }
    }

    protected void unloadWorld() {
        this.unloadWorld(true);
    }

    protected void unloadWorld(boolean freeStaging) {
        if (this.renderSectionManager != null) {
            this.renderSectionManager.destroy();
            this.renderSectionManager = null;
        }

        // Kora: the kept staging buffer goes when no world follows (a disconnect)
        if (freeStaging && this.keptStaging != null) {
            try (CommandList commandList = RenderDevice.INSTANCE.createCommandList()) {
                this.keptStaging.delete(commandList);
            }
            this.keptStaging = null;
        }

        this.world = null;
    }

    /**
     * @return The number of chunk renders which are visible in the current camera's frustum
     */
    public int getVisibleChunkCount() {
        return this.renderSectionManager.getVisibleChunkCount();
    }

    /**
     * Notifies the chunk renderer that the graph scene has changed and should be re-computed.
     */
    public void scheduleTerrainUpdate() {
        // BUG: seems to be called before init
        if (this.renderSectionManager != null) {
            this.renderSectionManager.markGraphDirty();
        }
    }

    /**
     * @return True if no chunks are pending rebuilds
     */
    public boolean isTerrainRenderComplete() {
        return this.renderSectionManager.getBuilder().isBuildQueueEmpty();
    }

    public abstract int getEffectiveRenderDistance();

    /**
     * Whether terrain is currently being set up or rendered for a shadow pass.
     */
    public boolean isInShadowPass() {
        return this.renderSectionManager.isInShadowPass();
    }

    /**
     * Called prior to any chunk rendering in order to update necessary state.
     */
    public void setupTerrain(Viewport viewport,
                             CameraState cameraState,
                             @Deprecated(forRemoval = true) int frame,
                             boolean spectator,
                             boolean updateChunksImmediately) {
        NativeBuffer.reclaim(false);

        // Kora: a new frame for the terrain groups (GPU occlusion culling's recorded commands are this frame's only).
        this.terrainFrame++;
        if (org.embeddedt.embeddium.impl.render.chunk.ChangeTimes.ENABLED) {
            org.embeddedt.embeddium.impl.render.chunk.ChangeTimes.frame();
        }

        // When a shadow pass preceded this one, it joined the previous frame's searches, applied the chunk events
        // and submitted this frame's searches; joining again here would stall on those, and chunk events must
        // be applied while no search is in flight.
        if (!this.renderSectionManager.didShadowPassRunThisFrame()) {
            this.renderSectionManager.finishAllGraphUpdates();
            this.processChunkEvents();
        }

        this.renderSectionManager.runAsyncTasks();

        if (getEffectiveRenderDistance() != this.renderDistance) {
            this.reload();
        }

        this.prepareFrame(viewport, viewport, cameraState, updateChunksImmediately);

        // After a shadow pass the uploads already happened there; uploading here would join the searches it submitted,
        // which is only worth it for rebuilds the render thread just waited on.
        if (!this.renderSectionManager.didShadowPassRunThisFrame() || this.renderSectionManager.hasBlockingResultsPending()) {
            this.renderSectionManager.uploadChunks();
        }

        if (this.renderSectionManager.needsUpdate()) {
            this.renderSectionManager.update(viewport, frame, spectator);
        }

        if (updateChunksImmediately) {
            this.renderSectionManager.uploadChunks();
        }

        this.renderSectionManager.tickVisibleRenders();

        // Kora: the entities' boxes recorded last frame that no search took this frame are dropped (EntityOcclusion).
        EntityOcclusion.endTerrainSetup();
    }

    /**
     * Shadow-pass counterpart of {@link #setupTerrain}. The shadow pass precedes the terrain pass in a frame, so
     * this joins the previous frame's searches, applies chunk load/unload events while the lattice is quiescent,
     * and runs the terrain search for {@code playerViewport} when one is due; the terrain pass then reuses it.
     * Build results are uploaded here, while no search is in flight; render-distance reloads are left to the terrain
     * pass.
     *
     * @param playerViewport the player camera's viewport for this frame
     * @param shadowViewport the shadow frustum, centred on the player camera
     */
    public void setupShadowTerrain(Viewport playerViewport,
                                   Viewport shadowViewport,
                                   CameraState cameraState,
                                   @Deprecated(forRemoval = true) int frame,
                                   boolean spectator) {
        NativeBuffer.reclaim(false);

        this.renderSectionManager.finishAllGraphUpdates();

        this.processChunkEvents();

        this.prepareFrame(shadowViewport, playerViewport, cameraState, false);

        this.renderSectionManager.uploadChunks();

        this.renderSectionManager.updateForShadowPass(playerViewport, shadowViewport, frame, spectator);

        this.renderSectionManager.tickVisibleRenders();
    }

    // Steps common to both passes: camera-change detection, async task draining and chunk build scheduling.
    // Kora: playerViewport is the player's view either way, for telling a still view.
    private void prepareFrame(Viewport viewport, Viewport playerViewport, CameraState cameraState, boolean updateChunksImmediately) {
        boolean dirty = !this.hasLastCameraState || !this.lastCameraState.equals(cameraState);

        if (dirty) {
            this.renderSectionManager.markGraphDirty();
            this.lastCameraState.set(cameraState);
            this.hasLastCameraState = true;
        }

        // Kora: the raster held to still views searches again once the camera stops (RenderSectionManager). Still means
        // the view itself is unchanged, not only the camera: view bobbing settles after the player stops, and
        // field-of-view effects play, changing the view-projection matrix without moving or turning the camera, and the
        // raster's search while still is for that one view. Unchanged within SearchFrustum.VIEW_TOLERANCE of the matrix
        // as of its last change, so the last of bobbing's settling counts as still, and no slow drift adds up unseen.
        boolean viewChanged = dirty;
        org.joml.Matrix4fc viewMatrix = playerViewport.getVpMatrix();

        if (viewMatrix != null && (!this.hasLastViewMatrix || !SearchFrustum.isSameView(this.lastViewMatrix, viewMatrix))) {
            this.lastViewMatrix.set(viewMatrix);
            this.hasLastViewMatrix = true;
            viewChanged = true;
        }

        this.renderSectionManager.setCameraStill(!viewChanged);

        this.currentViewport = viewport;

        this.renderSectionManager.runAsyncTasks();

        this.renderSectionManager.updateChunks(updateChunksImmediately);
    }

    private void processChunkEvents() {
        var tracker = ChunkTrackerHolder.get(this.world);
        tracker.forEachEvent(this.chunkAddedHandler, this.chunkRemovedHandler);
    }

    // Kora: made once; a bound method reference (this.renderSectionManager::onChunkAdded) is a new object each frame.
    // They read the field when called, so they follow the section manager across reloads.
    private final ChunkTracker.ChunkEventHandler chunkAddedHandler = (x, z) -> this.renderSectionManager.onChunkAdded(x, z);
    private final ChunkTracker.ChunkEventHandler chunkRemovedHandler = (x, z) -> this.renderSectionManager.onChunkRemoved(x, z);

    protected abstract ChunkRenderMatrices createChunkRenderMatrices();

    public Viewport getLastViewport() {
        return this.currentViewport;
    }

    /**
     * Performs a render pass for the given {@link LAYER} and draws all visible chunks for it.
     */
    public void drawChunkLayer(LAYER renderLayer, double x, double y, double z) {
        ChunkRenderMatrices matrices = createChunkRenderMatrices();

        Collection<TerrainRenderPass> passes = this.renderSectionManager.getRenderPassConfiguration().vanillaRenderStages().get(renderLayer);

        if (passes != null && !passes.isEmpty()) {
            var occlusionCamera = this.getLastViewport().getTransform();
            // Kora: one camera refilled per layer, and the passes walked by index when they're a list, so drawing a
            // layer allocates nothing (renderLayer keeps neither past the call).
            var realCamera = this.drawCamera.set(x, y, z);
            if (passes instanceof List<TerrainRenderPass> list && passes instanceof RandomAccess) {
                for (int i = 0, n = list.size(); i < n; i++) {
                    this.renderSectionManager.renderLayer(matrices, list.get(i), occlusionCamera, realCamera);
                }
            } else {
                for (var pass : passes) {
                    this.renderSectionManager.renderLayer(matrices, pass, occlusionCamera, realCamera);
                }
            }
        }
    }

    private final CameraTransform drawCamera = new CameraTransform(0.0, 0.0, 0.0);

    // Kora: GPU occlusion culling (DefaultChunkRenderer.renderTerrainCulled). The terrain's frame, and its pass lists,
    // made once per section manager: the opaque group's passes, and every other pass in layer order.
    private int terrainFrame;
    private final ArrayList<TerrainRenderPass> culledOpaquePasses = new ArrayList<>();
    private final ArrayList<TerrainRenderPass> culledLaterPasses = new ArrayList<>();
    private final ArrayList<TerrainRenderPass> groupPasses = new ArrayList<>();
    private Object culledPassesFor;

    /**
     * Kora: draws the opaque group with GPU occlusion culling, recording the whole terrain's commands for the later
     * groups ({@link #drawRecordedLayers}). {@return false when the terrain isn't culled on the GPU (the caller draws
     * the layers as before)}
     *
     * @param opaqueLayers the opaque group's layers
     * @param allLayers every layer, in drawing order
     * @param depthTexture the opaque group's depth target, which the occlusion test reads
     */
    public boolean drawTerrainCulled(LAYER[] opaqueLayers, LAYER[] allLayers, double x, double y, double z,
                                     int depthTexture, int depthWidth, int depthHeight) {
        if (depthTexture == 0 || depthWidth <= 0 || depthHeight <= 0) {
            return false;
        }

        var stages = this.renderSectionManager.getRenderPassConfiguration().vanillaRenderStages();

        if (this.culledPassesFor != this.renderSectionManager) {
            this.culledOpaquePasses.clear();
            this.culledLaterPasses.clear();

            for (LAYER layer : opaqueLayers) {
                addPasses(stages.get(layer), this.culledOpaquePasses, null);
            }

            for (LAYER layer : allLayers) {
                addPasses(stages.get(layer), this.culledLaterPasses, this.culledOpaquePasses);
            }

            this.culledPassesFor = this.renderSectionManager;
        }

        ChunkRenderMatrices matrices = createChunkRenderMatrices();
        var occlusionCamera = this.getLastViewport().getTransform();
        var realCamera = this.drawCamera.set(x, y, z);

        return this.renderSectionManager.renderTerrainCulled(matrices, this.culledOpaquePasses, this.culledLaterPasses,
                occlusionCamera, realCamera, this.terrainFrame, depthTexture, depthWidth, depthHeight);
    }

    /**
     * Kora: draws a later group's layers from the commands {@link #drawTerrainCulled} recorded this frame. {@return
     * false when it recorded none (the caller draws the layers as before)}
     */
    public boolean drawRecordedLayers(LAYER[] layers, double x, double y, double z) {
        if (this.culledPassesFor != this.renderSectionManager) {
            return false;
        }

        var stages = this.renderSectionManager.getRenderPassConfiguration().vanillaRenderStages();
        this.groupPasses.clear();

        for (LAYER layer : layers) {
            Collection<TerrainRenderPass> passes = stages.get(layer);

            if (passes instanceof List<TerrainRenderPass> list && passes instanceof RandomAccess) {
                for (int i = 0, n = list.size(); i < n; i++) {
                    this.groupPasses.add(list.get(i));
                }
            } else if (passes != null) {
                this.groupPasses.addAll(passes);
            }
        }

        ChunkRenderMatrices matrices = createChunkRenderMatrices();
        var realCamera = this.drawCamera.set(x, y, z);

        return this.renderSectionManager.drawRecordedPasses(matrices, this.groupPasses, realCamera, this.terrainFrame);
    }

    private static void addPasses(@Nullable Collection<TerrainRenderPass> passes, List<TerrainRenderPass> into,
                                  @Nullable List<TerrainRenderPass> exclude) {
        if (passes == null) {
            return;
        }

        for (TerrainRenderPass pass : passes) {
            if (!into.contains(pass) && (exclude == null || !exclude.contains(pass))) {
                into.add(pass);
            }
        }
    }

    public void reload() {
        // Kora: everything kept from the world is read again (WorldChanges).
        org.embeddedt.embeddium.impl.render.chunk.WorldChanges.bump();

        if (this.world == null) {
            return;
        }

        try (CommandList commandList = RenderDevice.INSTANCE.createCommandList()) {
            this.initRenderer(commandList);
        }
    }

    protected abstract SECTIONMANAGER createRenderSectionManager(CommandList commandList);

    /** Kora: how many renderers were made, so a caller can tell whether setWorld made one (LevelRendererMixin). */
    private int rendererStarts;

    public int getRendererStarts() {
        return this.rendererStarts;
    }

    /**
     * Kora: the uploads' staging buffer, kept from the first renderer of a world's stay to its end and handed to every
     * renderer made meanwhile (KoraFlags.KEEP_STAGING): it holds nothing of the world, and each one made and deleted
     * left memory behind in the driver (docs/transitions/PHASE1.md).
     */
    private org.embeddedt.embeddium.impl.gl.arena.staging.StagingBuffer keptStaging;

    protected void initRenderer(CommandList commandList) {
        this.rendererStarts++;

        if (this.renderSectionManager != null) {
            this.renderSectionManager.destroy();
            this.renderSectionManager = null;
        }

        this.renderDistance = getEffectiveRenderDistance();

        if (org.embeddedt.embeddium.impl.util.KoraFlags.KEEP_STAGING && this.keptStaging == null) {
            this.keptStaging = org.embeddedt.embeddium.impl.render.chunk.region.RenderRegionManager.createStagingBuffer(commandList);
        }

        org.embeddedt.embeddium.impl.render.chunk.region.RenderRegionManager.nextStaging = this.keptStaging;
        try {
            this.renderSectionManager = this.createRenderSectionManager(commandList);
        } finally {
            org.embeddedt.embeddium.impl.render.chunk.region.RenderRegionManager.nextStaging = null;
        }

        var tracker = ChunkTrackerHolder.get(this.world);
        ChunkTracker.forEachChunk(tracker.getReadyChunks(), this.renderSectionManager::onChunkAdded);
    }

    /**
     * {@return an iterator over all visible block entities}
     */
    public Iterator<BLOCKENTITY> blockEntityIterator() {
        return MinecraftBuiltRenderSectionData.generateBlockEntityIterator(this.renderSectionManager.getRenderLists(), this.renderSectionManager.getSectionsWithGlobalEntities());
    }

    public void forEachVisibleBlockEntity(Consumer<BLOCKENTITY> consumer) {
        MinecraftBuiltRenderSectionData.forEachBlockEntity(consumer, this.renderSectionManager.getRenderLists(), this.renderSectionManager.getSectionsWithGlobalEntities());
    }

    protected abstract void renderBlockEntityList(List<BLOCKENTITY> list, BLOCKENTITY_RENDER_CONTEXT context);

    protected int renderCulledBlockEntities(BLOCKENTITY_RENDER_CONTEXT renderContext) {
        int count = 0;
        SortedRenderLists renderLists = this.renderSectionManager.getRenderLists();

        // Kora: by index, without the iterators upstream allocated every frame (one for the lists, one per region).
        for (int listIndex = 0, listCount = renderLists.getNumRegions(); listIndex < listCount; listIndex++) {
            var renderList = renderLists.get(listIndex);
            int sectionCount = renderList.getSectionsWithEntitiesCount();

            if (sectionCount == 0) {
                continue;
            }

            var renderRegion = renderList.getRegion();
            byte[] sectionIds = renderList.getSectionsWithEntities();

            for (int sectionIndex = 0; sectionIndex < sectionCount; sectionIndex++) {
                var renderSectionId = sectionIds[sectionIndex] & 0xFF;
                var renderSection = renderRegion.getSection(renderSectionId);

                if (renderSection == null) {
                    continue;
                }

                var context = renderSection.getBuiltContext();

                if (!(context instanceof MinecraftBuiltRenderSectionData mcData)) {
                    continue;
                }

                List<BLOCKENTITY> blockEntities = mcData.culledBlockEntities;

                if (blockEntities.isEmpty()) {
                    continue;
                }

                count += blockEntities.size();

                this.renderBlockEntityList(blockEntities, renderContext);
            }
        }

        return count;
    }

    private int renderGlobalBlockEntities(BLOCKENTITY_RENDER_CONTEXT renderContext) {
        int count = 0;
        for (var renderSection : this.renderSectionManager.getSectionsWithGlobalEntities()) {
            var context = renderSection.getBuiltContext();

            if (!(context instanceof MinecraftBuiltRenderSectionData mcData)) {
                continue;
            }

            List<BLOCKENTITY> blockEntities = mcData.globalBlockEntities;

            if (blockEntities.isEmpty()) {
                continue;
            }

            count += blockEntities.size();

            this.renderBlockEntityList(blockEntities, renderContext);
        }

        return count;
    }

    public int renderBlockEntities(BLOCKENTITY_RENDER_CONTEXT renderContext) {
        int count = 0;
        count += this.renderCulledBlockEntities(renderContext);
        count += this.renderGlobalBlockEntities(renderContext);
        return count;
    }

    // the volume of a section multiplied by the number of sections to be checked at most
    public static final double MAX_ENTITY_CHECK_VOLUME = 16 * 16 * 16 * 15;

    public abstract int getMinimumBuildHeight();
    public abstract int getMaximumBuildHeight();

    public boolean isPointVisible(double x, double y, double z) {
        if (y < getMinimumBuildHeight() + 0.5D || y > getMaximumBuildHeight() - 0.5D) {
            return true;
        }

        return this.renderSectionManager.isSectionVisible(
                PositionUtil.posToSectionCoord(x),
                PositionUtil.posToSectionCoord(y),
                PositionUtil.posToSectionCoord(z)
        );
    }

    public boolean isBoxVisible(double x1, double y1, double z1, double x2, double y2, double z2) {
        // Boxes outside the valid world height will never map to a rendered chunk
        // Always render these boxes or they'll be culled incorrectly!
        if (y2 < getMinimumBuildHeight() + 0.5D || y1 > getMaximumBuildHeight() - 0.5D) {
            return true;
        }

        double entityVolume = (x2 - x1) * (y2 - y1) * (z2 - z1);
        if (entityVolume > MAX_ENTITY_CHECK_VOLUME) {
            return true;
        }

        int minX = PositionUtil.posToSectionCoord(x1 - 0.5D);
        int minY = PositionUtil.posToSectionCoord(y1 - 0.5D);
        int minZ = PositionUtil.posToSectionCoord(z1 - 0.5D);

        int maxX = PositionUtil.posToSectionCoord(x2 + 0.5D);
        int maxY = PositionUtil.posToSectionCoord(y2 + 0.5D);
        int maxZ = PositionUtil.posToSectionCoord(z2 + 0.5D);

        return this.isSectionRangeVisible(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * KORA: {@link #isBoxVisible(double, double, double, double, double, double)} for an entity, its answer kept with the
     * sections the box covers and the published search it read (the Reuse prompt's culling work kept,
     * docs/reuse/PHASE1.md). The answer is a function of those alone: a published snapshot is never written while it's
     * published, and every publish counts ({@link RenderListManager#visibilityGeneration}). An entity standing still
     * under a camera that holds asks for the same sections of the same search every frame, and gets the answer it got.
     * {@code -Dkora.engine.keptSections=false}: asked every frame, as upstream.
     */
    public boolean isBoxVisible(SectionAnswerKept owner, double x1, double y1, double z1, double x2, double y2, double z2) {
        if (y2 < getMinimumBuildHeight() + 0.5D || y1 > getMaximumBuildHeight() - 0.5D) {
            return true;
        }

        double entityVolume = (x2 - x1) * (y2 - y1) * (z2 - z1);
        if (entityVolume > MAX_ENTITY_CHECK_VOLUME) {
            return true;
        }

        int minX = PositionUtil.posToSectionCoord(x1 - 0.5D);
        int minY = PositionUtil.posToSectionCoord(y1 - 0.5D);
        int minZ = PositionUtil.posToSectionCoord(z1 - 0.5D);

        int maxX = PositionUtil.posToSectionCoord(x2 + 0.5D);
        int maxY = PositionUtil.posToSectionCoord(y2 + 0.5D);
        int maxZ = PositionUtil.posToSectionCoord(z2 + 0.5D);

        int generation = RenderListManager.visibilityGeneration();
        int kept = owner.kora$sectionAnswer(generation, minX, minY, minZ, maxX, maxY, maxZ);

        if (kept >= 0) {
            if (KoraFlags.REUSE_COMPARE) {
                compareKeptAnswer(owner, kept != 0, this.isSectionRangeVisible(minX, minY, minZ, maxX, maxY, maxZ));
            }

            return kept != 0;
        }

        boolean visible = this.isSectionRangeVisible(minX, minY, minZ, maxX, maxY, maxZ);
        owner.kora$keepSectionAnswer(generation, minX, minY, minZ, maxX, maxY, maxZ, visible);
        return visible;
    }

    // KORA: the reuse compare's side for the kept section answers (decision 50; -Dkora.reuse.compare=true): every kept
    // answer used is asked again, and a difference logged (the first 50 in full), with a line a second. Render thread only.
    private static long keptAnswers, keptDifferences, keptLogged;

    private static void compareKeptAnswer(SectionAnswerKept owner, boolean kept, boolean fresh) {
        keptAnswers++;

        if (kept != fresh) {
            keptDifferences++;

            if (keptDifferences <= 50) {
                EntityOcclusion.DEBUG_LOG.warn("Kora reuse compare: kept section answer for {}: kept {}, fresh {}", owner, kept, fresh);
            }
        }

        long now = System.nanoTime();

        if (now - keptLogged >= 1_000_000_000L) {
            keptLogged = now;
            EntityOcclusion.DEBUG_LOG.info("Kora reuse compare: section answers {} kept, {} differences", keptAnswers, keptDifferences);
        }
    }

    private boolean isSectionRangeVisible(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int y = minY; y <= maxY; y++) {
                    if (this.renderSectionManager.isSectionVisible(x, y, z)) {
                        return true;
                    }
                }
            }
        }

        return false;
    }

    public String getChunksDebugString() {
        // Kora: without a world there's no renderer (unloadWorld). Vanilla's getSectionStatistics answers null then, and
        // F3 leaves its chunk line out (DebugEntryChunkRenderStats). F3 can still be drawn once the world is gone (leaving
        // a server with it open), and reading the renderer there crashed the game (docs/launch-1.21.11.md 10).
        if (this.renderSectionManager == null) {
            return null;
        }

        // C: visible/total D: distance
        return String.format("C: %d/%d D: %d %s", this.renderSectionManager.getVisibleChunkCount(),
                this.renderSectionManager.getTotalSections(), this.renderDistance,
                this.renderSectionManager.getTickerDebugString());
    }

    public RenderPassConfiguration<?> getRenderPassConfiguration() {
        return this.renderSectionManager.getRenderPassConfiguration();
    }

    /**
     * Schedules chunk rebuilds for all chunks in the specified block region.
     */
    public void scheduleRebuildForBlockArea(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, boolean important) {
        this.scheduleRebuildForChunks(minX >> 4, minY >> 4, minZ >> 4, maxX >> 4, maxY >> 4, maxZ >> 4, important);
    }

    /**
     * Schedules chunk rebuilds for all chunks in the specified chunk region.
     */
    public void scheduleRebuildForChunks(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, boolean important) {
        for (int chunkX = minX; chunkX <= maxX; chunkX++) {
            for (int chunkY = minY; chunkY <= maxY; chunkY++) {
                for (int chunkZ = minZ; chunkZ <= maxZ; chunkZ++) {
                    this.scheduleRebuildForChunk(chunkX, chunkY, chunkZ, important);
                }
            }
        }
    }

    /**
     * Schedules a chunk rebuild for the render belonging to the given chunk section position.
     */
    public void scheduleRebuildForChunk(int x, int y, int z, boolean important) {
        // Kora: what was read from the world and kept may have changed (WorldChanges).
        org.embeddedt.embeddium.impl.render.chunk.WorldChanges.bump();
        this.renderSectionManager.scheduleRebuild(x, y, z, important);
    }

    public Collection<String> getDebugStrings() {
        var debugStrings = new ArrayList<String>();
        if (this.currentViewport != null) {
            var transform = this.currentViewport.getTransform();
            debugStrings.add("Viewport: %.02f %.02f %.02f".formatted(transform.x, transform.y, transform.z));
        }
        if (this.renderSectionManager != null) {
            debugStrings.addAll(this.renderSectionManager.getDebugStrings());
        }
        return debugStrings;
    }

    public boolean isSectionReady(int x, int y, int z) {
        return this.renderSectionManager.isSectionBuilt(x, y, z);
    }

    /**
     * This interface should be implemented on the WorldRenderer or equivalent class.
     */
    public interface Provider<T extends SimpleWorldRenderer<?, ?, ?, ?, ?>> {
        T celeritas$getWorldRenderer();

        @SuppressWarnings("unchecked")
        static <T extends SimpleWorldRenderer<?, ?, ?, ?, ?>> @Nullable T getWorldRendererNullable(Object o) {
            return ((Provider<T>)o).celeritas$getWorldRenderer();
        }

        static <T extends SimpleWorldRenderer<?, ?, ?, ?, ?>> @NotNull T getWorldRenderer(Object o) {
            T result = getWorldRendererNullable(o);
            if (result == null) {
                throw new IllegalStateException("No renderer attached to active world");
            }
            return result;
        }
    }
}
