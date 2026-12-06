package org.embeddedt.embeddium.impl.render.chunk;

import it.unimi.dsi.fastutil.objects.Reference2ReferenceMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import org.embeddedt.embeddium.impl.gl.array.GlVertexArray;
import org.embeddedt.embeddium.impl.gl.attribute.GlVertexAttributeFormat;
import org.embeddedt.embeddium.impl.gl.attribute.GlVertexFormat;
import org.embeddedt.embeddium.impl.gl.debug.GLDebug;
import org.embeddedt.embeddium.impl.gl.device.CommandList;
import org.embeddedt.embeddium.impl.gl.device.DirectMultiDrawBatch;
import org.embeddedt.embeddium.impl.gl.device.DrawCommandList;
import org.embeddedt.embeddium.impl.gl.device.RenderDevice;
import org.embeddedt.embeddium.impl.gl.tessellation.*;
import org.embeddedt.embeddium.impl.render.chunk.compile.sorting.ChunkPrimitiveType;
import org.embeddedt.embeddium.impl.render.chunk.cull.GpuOcclusionCuller;
import org.embeddedt.embeddium.impl.render.chunk.data.SectionRenderDataStorage;
import org.embeddedt.embeddium.impl.render.chunk.fog.FogService;
import org.embeddedt.embeddium.impl.render.chunk.lists.ChunkRenderListIterable;
import org.embeddedt.embeddium.impl.render.chunk.lists.ChunkRenderList;
import org.embeddedt.embeddium.impl.render.chunk.multidraw.BatchAssembler;
import org.embeddedt.embeddium.impl.render.chunk.multidraw.CachedBatch;
import org.embeddedt.embeddium.impl.render.chunk.multidraw.DrawStats;
import org.embeddedt.embeddium.impl.render.chunk.region.RenderRegion;
import org.embeddedt.embeddium.impl.render.chunk.shader.ChunkShaderInterface;
import org.embeddedt.embeddium.impl.render.chunk.shader.ChunkShaderTextureSlot;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkVertexLayout;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.VertexFetchMode;
import org.embeddedt.embeddium.impl.render.viewport.CameraTransform;
import org.embeddedt.embeddium.impl.util.KoraFlags;
import org.lwjgl.opengl.GL13;

import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

public abstract class DefaultChunkRenderer extends ShaderChunkRenderer {
    private final Reference2ReferenceMap<ChunkPrimitiveType, SharedQuadIndexBuffer> sharedIndexBuffers;

    private final BatchAssembler.TessellationProvider tessellationProvider = this::prepareTessellation;

    /**
     * The texture unit that pulled passes read vertex data from. Loaders bind their own textures to low units, so this
     * stays clear of them. Shader pack programs reserve it when they pull vertex data.
     */
    public static final int VERTEX_DATA_TEXTURE_UNIT = 15;

    /**
     * Stands in for vertex attributes in pulled passes. Compatibility profiles leave a draw undefined when attribute
     * array 0 is disabled, and pulled shaders don't declare any attributes.
     */
    private static final GlVertexFormat PLACEHOLDER_ATTRIBUTE_FORMAT = GlVertexFormat.builder(4)
            .addElement("celeritas_Placeholder", 0, GlVertexAttributeFormat.UNSIGNED_BYTE, 4, true, false)
            .build();

    private TerrainRenderPass currentRenderPass;
    private GlVertexFormat currentVertexFormat;

    // Kora: GPU occlusion culling (GpuOcclusionCuller), null when it's off or the driver can't run it.
    private final GpuOcclusionCuller gpuCuller;

    // Kora: whether a draw batch was rebuilt since the last occlusion test (its result may no longer hold).
    private boolean batchesChangedSinceTest = true;

    // Kora: the frame's draw items for the culled path (a region's batch in one pass each), kept from the opaque group
    // to the later ones, and between frames so that recording them allocates nothing.
    private TerrainRenderPass[] itemPass = new TerrainRenderPass[512];
    private RenderRegion[] itemRegion = new RenderRegion[512];
    private GlTessellation[] itemTessellation = new GlTessellation[512];
    private DirectMultiDrawBatch[] itemBatch = new DirectMultiDrawBatch[512];
    private int[] itemFirst = new int[512];
    private int itemCount;
    private int opaqueItemCount;
    private int recordedCommands;
    private int recordedFrame = Integer.MIN_VALUE;

    // Kora: the items the culler's buffers were last written with (pass, region, batch), to tell a frame whose items are
    // all as they were: a batch rebuilt is a new object, so comparing them by identity sees every change.
    private TerrainRenderPass[] writtenPass = new TerrainRenderPass[512];
    private RenderRegion[] writtenRegion = new RenderRegion[512];
    private DirectMultiDrawBatch[] writtenBatch = new DirectMultiDrawBatch[512];
    private int writtenCount = -1;
    private int writtenOpaqueCount;

    // Kora: the draw list the later passes draw this frame (the test's when it ran, else the first).
    private int laterList;

    public DefaultChunkRenderer(RenderDevice device, RenderPassConfiguration<?> renderPassConfiguration, FogService fogService) {
        super(device, renderPassConfiguration, fogService);

        this.sharedIndexBuffers = new Reference2ReferenceOpenHashMap<>();
        this.gpuCuller = GpuOcclusionCuller.createIfSupported();
    }

    /** Kora: whether this renderer culls the terrain on the GPU ({@link #renderTerrainCulled}). */
    public boolean hasGpuCulling() {
        return this.gpuCuller != null;
    }

    /** Kora: whether {@link #renderTerrainCulled} recorded this frame's commands, for {@link #drawLaterPasses}. */
    public boolean hasRecordedFrame(int frame) {
        return this.gpuCuller != null && this.recordedFrame == frame;
    }

    /**
     * Kora: the terrain with GPU occlusion culling. Records every pass's items for the frame (the opaque passes first),
     * then draws the opaque passes in two phases: the first lists (the sections the last test found visible), then,
     * after a new test against what those drew, the second (the sections that turned visible). The later passes draw
     * {@link #drawLaterPasses} from the test's lists, or from the first when no test ran. When the camera, the projection
     * and the items are all as they were, nothing is written or tested: the first lists, written after the last test,
     * hold every visible command and are drawn as they are.
     */
    public void renderTerrainCulled(ChunkRenderMatrices matrices,
                                    CommandList commandList,
                                    ChunkRenderListIterable renderLists,
                                    List<TerrainRenderPass> opaquePasses,
                                    List<TerrainRenderPass> laterPasses,
                                    Set<TerrainRenderPass> disabledPasses,
                                    CameraTransform occlusionCamera,
                                    CameraTransform camera,
                                    int regionIdsLength,
                                    int frame,
                                    int depthTexture, int depthWidth, int depthHeight) {
        var culler = this.gpuCuller;

        this.itemCount = 0;
        this.recordedCommands = 0;
        this.recordedFrame = frame;
        this.laterList = GpuOcclusionCuller.LIST_FIRST;

        boolean useBlockFaceCulling = this.useBlockFaceCulling();
        var cacheParams = this.batchCacheParams(useBlockFaceCulling, this.getRenderView());

        this.recordPasses(commandList, renderLists, opaquePasses, disabledPasses, occlusionCamera, useBlockFaceCulling, cacheParams);
        this.opaqueItemCount = this.itemCount;
        this.recordPasses(commandList, renderLists, laterPasses, disabledPasses, occlusionCamera, useBlockFaceCulling, cacheParams);

        if (this.recordedCommands == 0) {
            // Nothing to draw; the next frame with items writes them anew.
            this.writtenCount = -1;
            return;
        }

        boolean test = culler.needsTest(matrices.projection(), matrices.modelView(), camera, this.batchesChangedSinceTest);
        boolean computed = true;

        if (test || !this.isWrittenLayout()) {
            culler.beginWrite(regionIdsLength, this.recordedCommands, this.itemCount);

            for (int i = 0; i < this.itemCount; i++) {
                culler.writeItem(i, this.itemFirst[i], this.itemRegion[i], this.itemBatch[i], i < this.opaqueItemCount, camera);
            }

            this.keepWrittenLayout();
            culler.select(this.itemCount);
        } else if (!culler.isFirstListValid()) {
            // The items written last are these; the first lists need the visibility of the test since.
            culler.select(this.itemCount);
        } else {
            // A still frame: the first lists are drawn as they are, with no compute pass.
            computed = false;
        }

        this.drawItems(matrices, commandList, camera, GpuOcclusionCuller.LIST_FIRST, 0, this.opaqueItemCount);

        if (test) {
            culler.test(depthTexture, depthWidth, depthHeight, camera, this.itemCount);
            this.batchesChangedSinceTest = false;
            this.drawSecondPhase(matrices, commandList, camera);
            this.laterList = GpuOcclusionCuller.LIST_TEST;
        }

        if (computed) {
            culler.unbindStorage();
        }
    }

    /** Kora: the opaque passes again, for the sections the test found visible that the first phase didn't draw. */
    private void drawSecondPhase(ChunkRenderMatrices matrices, CommandList commandList, CameraTransform camera) {
        this.drawItems(matrices, commandList, camera, GpuOcclusionCuller.LIST_TEST, 0, this.opaqueItemCount);
    }

    /** Kora: whether this frame's items are the ones the culler's buffers were last written with. */
    private boolean isWrittenLayout() {
        int count = this.itemCount;

        if (count != this.writtenCount || this.opaqueItemCount != this.writtenOpaqueCount) {
            return false;
        }

        for (int i = 0; i < count; i++) {
            if (this.itemBatch[i] != this.writtenBatch[i] || this.itemRegion[i] != this.writtenRegion[i]
                    || this.itemPass[i] != this.writtenPass[i]) {
                return false;
            }
        }

        return true;
    }

    private void keepWrittenLayout() {
        int count = this.itemCount;

        if (this.writtenBatch.length < count) {
            int grown = Math.max(count, this.writtenBatch.length * 2);
            this.writtenPass = new TerrainRenderPass[grown];
            this.writtenRegion = new RenderRegion[grown];
            this.writtenBatch = new DirectMultiDrawBatch[grown];
        }

        System.arraycopy(this.itemPass, 0, this.writtenPass, 0, count);
        System.arraycopy(this.itemRegion, 0, this.writtenRegion, 0, count);
        System.arraycopy(this.itemBatch, 0, this.writtenBatch, 0, count);

        // Past the items nothing is kept from an older frame, so a batch the engine has let go of isn't held here.
        int stale = Math.min(this.writtenBatch.length, Math.max(count, this.writtenCount));
        Arrays.fill(this.writtenBatch, count, stale, null);
        Arrays.fill(this.writtenRegion, count, stale, null);
        Arrays.fill(this.writtenPass, count, stale, null);

        this.writtenCount = count;
        this.writtenOpaqueCount = this.opaqueItemCount;
    }

    /**
     * Kora: draws the given passes' items recorded by {@link #renderTerrainCulled} this frame (the translucent and
     * tripwire groups), in the given order, from the draw lists the opaque group left them.
     */
    public void drawLaterPasses(ChunkRenderMatrices matrices, CommandList commandList, List<TerrainRenderPass> passes,
                                CameraTransform camera) {
        int list = this.laterList;

        for (int p = 0, n = passes.size(); p < n; p++) {
            TerrainRenderPass pass = passes.get(p);
            int from = this.opaqueItemCount;

            while (from < this.itemCount && this.itemPass[from] != pass) {
                from++;
            }

            int to = from;

            while (to < this.itemCount && this.itemPass[to] == pass) {
                to++;
            }

            if (from < to) {
                this.drawPassItems(matrices, commandList, camera, list, pass, from, to);
            }
        }
    }

    /** Each region's batch in each pass becomes an item, in the order render() draws, its commands after the last item's. */
    private void recordPasses(CommandList commandList,
                              ChunkRenderListIterable renderLists,
                              List<TerrainRenderPass> passes,
                              Set<TerrainRenderPass> disabledPasses,
                              CameraTransform occlusionCamera,
                              boolean useBlockFaceCulling,
                              SectionRenderDataStorage.BatchCacheParams cacheParams) {
        for (int p = 0, n = passes.size(); p < n; p++) {
            TerrainRenderPass renderPass = passes.get(p);

            if (disabledPasses.contains(renderPass) || !renderLists.hasPass(renderPass)) {
                continue;
            }

            // As render() sets them: the batch cache builds tessellations from them.
            this.currentRenderPass = renderPass;
            this.currentVertexFormat = renderPass.vertexFetchMode() == VertexFetchMode.PULLED ? PLACEHOLDER_ATTRIBUTE_FORMAT
                    : ChunkVertexLayout.requireAttributes(renderPass.vertexType().getLayout());

            boolean reverse = renderPass.isReverseOrder();
            int listCount = renderLists.getNumRegions();

            for (int listIndex = 0; listIndex < listCount; listIndex++) {
                ChunkRenderList renderList = renderLists.get(reverse ? listCount - 1 - listIndex : listIndex);

                var region = renderList.getRegion();
                var storage = region.getStorage(renderPass);

                if (storage == null) {
                    continue;
                }

                var cached = this.getRegionBatch(commandList, region, storage, renderList, occlusionCamera, renderPass,
                        useBlockFaceCulling, cacheParams);

                var batch = cached.getBatch();

                if (batch == null || batch.isEmpty()) {
                    continue;
                }

                if (!renderPass.isSorted()) {
                    getSharedIndexBuffer(renderPassConfiguration.getPrimitiveTypeForPass(renderPass), commandList)
                            .ensureCapacity(commandList, batch.getIndexBufferSize());
                }

                this.addItem(renderPass, region, cached.getTessellation(), (DirectMultiDrawBatch) batch);
            }

            this.currentRenderPass = null;
            this.currentVertexFormat = null;
        }
    }

    private void addItem(TerrainRenderPass pass, RenderRegion region, GlTessellation tessellation, DirectMultiDrawBatch batch) {
        int i = this.itemCount;

        if (i == this.itemPass.length) {
            int grown = i * 2;
            this.itemPass = Arrays.copyOf(this.itemPass, grown);
            this.itemRegion = Arrays.copyOf(this.itemRegion, grown);
            this.itemTessellation = Arrays.copyOf(this.itemTessellation, grown);
            this.itemBatch = Arrays.copyOf(this.itemBatch, grown);
            this.itemFirst = Arrays.copyOf(this.itemFirst, grown);
        }

        this.itemPass[i] = pass;
        this.itemRegion[i] = region;
        this.itemTessellation[i] = tessellation;
        this.itemBatch[i] = batch;
        this.itemFirst[i] = this.recordedCommands;
        this.itemCount = i + 1;
        this.recordedCommands += batch.size();
    }

    private void drawItems(ChunkRenderMatrices matrices, CommandList commandList, CameraTransform camera, int list, int from, int to) {
        int i = from;

        while (i < to) {
            TerrainRenderPass pass = this.itemPass[i];
            int end = i + 1;

            while (end < to && this.itemPass[end] == pass) {
                end++;
            }

            this.drawPassItems(matrices, commandList, camera, list, pass, i, end);
            i = end;
        }
    }

    /** One pass's items, drawn from one of the culler's draw lists as render() draws a pass from the batches. */
    private void drawPassItems(ChunkRenderMatrices matrices, CommandList commandList, CameraTransform camera, int list,
                               TerrainRenderPass renderPass, int from, int to) {
        this.begin(renderPass);

        if (this.activeProgram != null) {
            GLDebug.pushGroup(770, renderPass.debugGroupLabel());

            ChunkShaderInterface shader = this.activeProgram.getInterface();
            shader.setProjectionMatrix(matrices.projection());
            shader.setModelViewMatrix(matrices.modelView());
            setCameraOffsetUniform(shader, camera);

            var primitiveType = shader.getPrimitiveType();

            this.currentRenderPass = renderPass;

            boolean pulled = renderPass.vertexFetchMode() == VertexFetchMode.PULLED;
            int previousActiveTexture = 0;

            if (pulled) {
                this.currentVertexFormat = PLACEHOLDER_ATTRIBUTE_FORMAT;
                previousActiveTexture = this.activateTextureUnit(GL13.GL_TEXTURE0 + VERTEX_DATA_TEXTURE_UNIT);
            } else {
                this.currentVertexFormat = ChunkVertexLayout.requireAttributes(renderPass.vertexType().getLayout());
            }

            this.configureShaderInterface(shader);

            if (pulled) {
                shader.setTextureSlot(ChunkShaderTextureSlot.VERTEX_DATA, VERTEX_DATA_TEXTURE_UNIT);
            }

            long timestamp = System.nanoTime();
            var culler = this.gpuCuller;
            culler.bindDrawList(list);

            for (int i = from; i < to; i++) {
                var region = this.itemRegion[i];

                if (pulled) {
                    region.getResources().bindVertexDataTexture(this.device.getDeviceFunctions());
                }

                setModelMatrixUniforms(shader, region, camera);
                shader.setSectionAges(timestamp, region.getSectionLoadTimes(), region.getNewestSectionLoadTime());

                // The item's list starts where its commands start; the GPU wrote how many it holds.
                try (DrawCommandList drawCommandList = commandList.beginTessellating(this.itemTessellation[i])) {
                    drawCommandList.multiDrawElementsIndirectCount(GpuOcclusionCuller.commandOffset(this.itemFirst[i]),
                            culler.countOffset(list, i), this.itemBatch[i].size(), GpuOcclusionCuller.COMMAND_STRIDE,
                            primitiveType, GlIndexType.UNSIGNED_INT);
                }
            }

            culler.unbindDrawList();

            if (pulled) {
                this.activateTextureUnit(previousActiveTexture);
            }

            this.currentVertexFormat = null;
            this.currentRenderPass = null;

            GLDebug.popGroup();
        }

        this.end(renderPass);
    }

    /**
     * The view returned by {@link #getRenderView()} when only the player camera is being rendered.
     */
    public static final Object DEFAULT_VIEW = new Object();

    protected boolean useBlockFaceCulling() {
        return true;
    }

    /**
     * {@return the view being rendered} A view is a sentinel object that stands for one perspective the world is
     * rendered from, such as the player camera or a shader pack's shadow camera. Each view keeps its own cached
     * batches, so views that alternate within a frame don't rebuild each other's. Views are compared by identity and
     * must come from a small fixed set, since every distinct view adds an entry to every region's batch cache.
     */
    protected Object getRenderView() {
        return DEFAULT_VIEW;
    }

    // Kora: the batch cache's keys, made once per (face culling, view) instead of per pass per frame. Keys are compared
    // by value, so a kept key finds the same cached batches a new one would.
    private final SectionRenderDataStorage.BatchCacheParams[] batchCacheParams = new SectionRenderDataStorage.BatchCacheParams[2];

    private SectionRenderDataStorage.BatchCacheParams batchCacheParams(boolean useBlockFaceCulling, Object view) {
        int slot = useBlockFaceCulling ? 1 : 0;
        var params = this.batchCacheParams[slot];
        if (params == null || params.view() != view) {
            params = new SectionRenderDataStorage.BatchCacheParams(useBlockFaceCulling, view);
            this.batchCacheParams[slot] = params;
        }
        return params;
    }

    protected final SharedQuadIndexBuffer getSharedIndexBuffer(ChunkPrimitiveType type, CommandList commandList) {
        var buffer = this.sharedIndexBuffers.get(type);
        if (buffer == null) {
            buffer = new SharedQuadIndexBuffer(commandList, type);
            this.sharedIndexBuffers.put(type, buffer);
        }
        return buffer;
    }

    protected abstract void configureShaderInterface(ChunkShaderInterface shader);

    @Override
    public void render(ChunkRenderMatrices matrices,
                       CommandList commandList,
                       ChunkRenderListIterable renderLists,
                       TerrainRenderPass renderPass,
                       CameraTransform occlusionCamera,
                       CameraTransform camera) {
        if (!renderLists.hasPass(renderPass)) {
            return;
        }

        this.begin(renderPass);

        // If there is no active program, shader compilation probably failed, and we can't render anything.
        if (this.activeProgram != null) {
            boolean useBlockFaceCulling = this.useBlockFaceCulling();

            GLDebug.pushGroup(770, renderPass.debugGroupLabel());

            ChunkShaderInterface shader = this.activeProgram.getInterface();
            shader.setProjectionMatrix(matrices.projection());
            shader.setModelViewMatrix(matrices.modelView());
            setCameraOffsetUniform(shader, camera);

            var primitiveType = shader.getPrimitiveType();

            // Kora: the lists walked by index (in the pass's order) rather than through an iterator per pass per frame.
            boolean reverse = renderPass.isReverseOrder();
            int listCount = renderLists.getNumRegions();

            this.currentRenderPass = renderPass;

            boolean pulled = renderPass.vertexFetchMode() == VertexFetchMode.PULLED;

            int previousActiveTexture = 0;

            if (pulled) {
                this.currentVertexFormat = PLACEHOLDER_ATTRIBUTE_FORMAT;
                previousActiveTexture = this.activateTextureUnit(GL13.GL_TEXTURE0 + VERTEX_DATA_TEXTURE_UNIT);
            } else {
                this.currentVertexFormat = ChunkVertexLayout.requireAttributes(renderPass.vertexType().getLayout());
            }

            this.configureShaderInterface(shader);

            if (pulled) {
                shader.setTextureSlot(ChunkShaderTextureSlot.VERTEX_DATA, VERTEX_DATA_TEXTURE_UNIT);
            }

            long timestamp = System.nanoTime();

            // Kora: sorted passes cull by facing too, for the sections grouped by facing (ChunkBuildBuffers).
            var cacheParams = this.batchCacheParams(useBlockFaceCulling, this.getRenderView());

            for (int listIndex = 0; listIndex < listCount; listIndex++) {
                ChunkRenderList renderList = renderLists.get(reverse ? listCount - 1 - listIndex : listIndex);

                var region = renderList.getRegion();
                var storage = region.getStorage(renderPass);

                if (storage == null) {
                    continue;
                }

                var cached = this.getRegionBatch(commandList, region, storage, renderList, occlusionCamera, renderPass,
                        useBlockFaceCulling, cacheParams);

                var batch = cached.getBatch();

                if (batch != null && !batch.isEmpty()) {
                    if (!renderPass.isSorted()) {
                        getSharedIndexBuffer(renderPassConfiguration.getPrimitiveTypeForPass(renderPass), commandList)
                                .ensureCapacity(commandList, batch.getIndexBufferSize());
                    }

                    if (pulled) {
                        region.getResources().bindVertexDataTexture(this.device.getDeviceFunctions());
                    }

                    setModelMatrixUniforms(shader, region, camera);
                    shader.setSectionAges(timestamp, region.getSectionLoadTimes(), region.getNewestSectionLoadTime());
                    batch.execute(commandList, cached.getTessellation(), primitiveType);

                    if (KoraFlags.DRAW_STATS && !renderPass.isSorted()) {
                        DrawStats.countDraw(batch.size());
                    }
                }
            }

            if (pulled) {
                this.activateTextureUnit(previousActiveTexture);
            }

            this.currentVertexFormat = null;
            this.currentRenderPass = null;

            GLDebug.popGroup();
        }

        this.end(renderPass);
    }

    private CachedBatch getRegionBatch(CommandList commandList,
                                       RenderRegion region,
                                       SectionRenderDataStorage storage,
                                       ChunkRenderList renderList,
                                       CameraTransform occlusionCamera,
                                       TerrainRenderPass renderPass,
                                       boolean useBlockFaceCulling,
                                       SectionRenderDataStorage.BatchCacheParams cacheParams) {
        var cached = storage.getCachedMultiDrawBatch(cacheParams);

        if (cached == null || !cached.isValidFor(renderList.getSectionsWithGeometry(), renderList.getSectionsWithGeometryCount(),
                occlusionCamera.intX, occlusionCamera.intY, occlusionCamera.intZ)) {
            // Kora: runs merged across sections only where no GPU culler reads each command's section (BatchAssembler).
            // A renderer's batches are its own: its regions' storages are made and deleted with it (RenderSectionManager).
            cached = BatchAssembler.createCachedBatch(region, storage, renderList, occlusionCamera, renderPass,
                    useBlockFaceCulling, KoraFlags.MERGE_DRAWS && this.gpuCuller == null, commandList, this.tessellationProvider);

            storage.storeCachedMultiDrawBatch(cacheParams, cached);
            this.batchesChangedSinceTest = true;
        }

        return cached;
    }

    /**
     * Makes the given texture unit active. Platforms whose renderer caches the active unit must update that cache.
     *
     * @param unit the unit, as {@code GL_TEXTURE0 + n}
     * @return the unit that was active before, in the same form
     */
    protected int activateTextureUnit(int unit) {
        LWJGL.glActiveTexture(unit);
        // TODO: don't assume unit 0 was active before the pass
        return GL13.GL_TEXTURE0;
    }

    private static void setModelMatrixUniforms(ChunkShaderInterface shader, RenderRegion region, CameraTransform camera) {
        if (shader.takesCameraOffset()) {
            // Kora: vanilla's arithmetic (KoraFlags.VANILLA_TRANSFORM): the region's offset from the camera's block, a
            // whole number of blocks; the program adds the camera's offset within its block after the vertex's position
            // and the section's offset (setCameraOffsetUniform), as terrain.vsh does.
            shader.setRegionOffset((float) (region.getOriginX() - floorBlock(camera.x)),
                    (float) (region.getOriginY() - floorBlock(camera.y)),
                    (float) (region.getOriginZ() - floorBlock(camera.z)));
            return;
        }

        float x = getCameraTranslation(region.getOriginX(), camera.intX, camera.fracX);
        float y = getCameraTranslation(region.getOriginY(), camera.intY, camera.fracY);
        float z = getCameraTranslation(region.getOriginZ(), camera.intZ, camera.fracZ);

        shader.setRegionOffset(x, y, z);
    }

    private static float getCameraTranslation(int chunkBlockPos, int cameraBlockPos, float cameraPos) {
        return (chunkBlockPos - cameraBlockPos) - cameraPos;
    }

    /**
     * Kora: the camera's offset within its block, {@code (float) (block - camera)} as vanilla's GlobalSettingsUniform
     * makes it, once per pass, for a program that takes it (KoraFlags.VANILLA_TRANSFORM).
     */
    private static void setCameraOffsetUniform(ChunkShaderInterface shader, CameraTransform camera) {
        if (shader.takesCameraOffset()) {
            shader.setCameraOffset((float) (floorBlock(camera.x) - camera.x), (float) (floorBlock(camera.y) - camera.y),
                    (float) (floorBlock(camera.z) - camera.z));
        }
    }

    // Kora: Mth.floor's, the camera's block as vanilla takes it (CameraTransform's integral part truncates toward 0)
    private static int floorBlock(double value) {
        int i = (int) value;
        return value < i ? i - 1 : i;
    }

    private GlTessellation prepareTessellation(CommandList commandList, RenderRegion region, TerrainRenderPass pass) {
        var resources = region.getResources();
        var key = pass.tessellationKey();

        var tessellation = resources.getTessellation(key);

        if (tessellation == null) {
            tessellation = this.createRegionTessellation(commandList, resources);
            resources.updateTessellation(commandList, key, tessellation);
        }

        return tessellation;
    }

    protected TessellationBinding[] makeTessellationBindingArray(CommandList commandList, RenderRegion.DeviceResources resources) {
        return new TessellationBinding[] {
                TessellationBinding.forVertexBuffer(resources.getVertexBuffer(), this.currentVertexFormat),
                TessellationBinding.forElementBuffer(this.currentRenderPass.isSorted() ? resources.getIndexBuffer() : this.getSharedIndexBuffer(this.renderPassConfiguration.getPrimitiveTypeForPass(this.currentRenderPass), commandList).getBufferObject())
        };
    }

    protected GlTessellation createRegionTessellation(CommandList commandList, RenderRegion.DeviceResources resources) {
        var bindings = makeTessellationBindingArray(commandList, resources);
        GlVertexArrayTessellation tessellation = new GlVertexArrayTessellation(new GlVertexArray(), bindings);
        tessellation.init(commandList);

        return tessellation;
    }

    @Override
    public void delete(CommandList commandList) {
        super.delete(commandList);

        this.sharedIndexBuffers.values().forEach(buffer -> buffer.delete(commandList));

        if (this.gpuCuller != null) {
            this.gpuCuller.delete();
        }
    }
}
