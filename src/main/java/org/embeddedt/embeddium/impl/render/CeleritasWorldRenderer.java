package org.embeddedt.embeddium.impl.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexMultiConsumer;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import org.embeddedt.embeddium.impl.Celeritas;
import org.embeddedt.embeddium.impl.gl.device.CommandList;
import org.embeddedt.embeddium.impl.model.color.BlendedColorProvider;
import org.embeddedt.embeddium.impl.modern.render.chunk.ModernRenderSectionManager;
import org.embeddedt.embeddium.impl.render.chunk.ChunkRenderMatrices;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkMeshFormats;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkVertexType;
import org.embeddedt.embeddium.impl.render.terrain.SimpleWorldRenderer;
import org.embeddedt.embeddium.impl.render.viewport.Viewport;
import org.embeddedt.embeddium.impl.util.ClientUtil;
import org.embeddedt.embeddium.impl.util.WorldUtil;
import org.embeddedt.embeddium.impl.world.WorldRendererExtended;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.List;
import java.util.Objects;
import java.util.SortedSet;
import java.util.function.Predicate;

public class CeleritasWorldRenderer extends SimpleWorldRenderer<ClientLevel,
        ModernRenderSectionManager,
        net.minecraft.client.renderer.chunk.ChunkSectionLayer,
        BlockEntity, CeleritasWorldRenderer.BlockEntityRenderContext> {
    private final Minecraft client;

    // We track whether a block entity uses custom block outline rendering, so that the outline postprocessing
    // shader will be enabled appropriately
    private boolean blockEntityRequestedOutline;

    private Matrix4f currentChunkRenderPose;

    public Matrix4f getCurrentChunkRenderPose() {
        return this.currentChunkRenderPose;
    }

    public void setCurrentChunkRenderPose(Matrix4f currentChunkRenderPose) {
        this.currentChunkRenderPose = currentChunkRenderPose;
    }

    // Kora: the projection and the shared frame counter serve the postmodern renderer, which 1.21.11 runs as 26.1
    // does (upstream gates both to 26.1 since it stopped building 1.21.11).
    private Matrix4f currentChunkRenderProjection;

    // Shared by the terrain and shadow passes, since each search must use a frame number no other has used.
    private int frame;

    public Matrix4f getCurrentChunkRenderProjection() {
        return this.currentChunkRenderProjection;
    }

    public void setCurrentChunkRenderProjection(Matrix4f currentChunkRenderProjection) {
        this.currentChunkRenderProjection = currentChunkRenderProjection;
    }

    public int nextFrame() {
        return this.frame++;
    }


    private boolean useEntityCulling;



    public CeleritasWorldRenderer(Minecraft client) {
        this.client = client;
    }

    /**
     * @return The CeleritasWorldRenderer based on the current dimension
     */
    public static CeleritasWorldRenderer instance() {
        var instance = instanceNullable();

        if (instance == null) {
            throw new IllegalStateException("No renderer attached to active world");
        }

        return instance;
    }

    /**
     * @return The CeleritasWorldRenderer based on the current dimension, or null if none is attached
     */
    public static CeleritasWorldRenderer instanceNullable() {
        var world = Minecraft.getInstance().levelRenderer;

        if (world instanceof WorldRendererExtended) {
            return ((WorldRendererExtended) world).sodium$getWorldRenderer();
        }

        return null;
    }

    @Override
    public int getMinimumBuildHeight() {
        return WorldUtil.getMinBuildHeight(this.world);
    }

    @Override
    public int getMaximumBuildHeight() {
        return WorldUtil.getMaxBuildHeight(this.world);
    }

    @Override
    protected void initRenderer(CommandList commandList) {
        super.initRenderer(commandList);

        // Forge workaround - reset VSync flag
        var window = Minecraft.getInstance().getWindow();
        if (window != null) {
            window.updateVsync(Minecraft.getInstance().options.enableVsync().get());
        }

        BlendedColorProvider.checkBlendingEnabled();
    }

    @Override
    public void setupTerrain(Viewport viewport, CameraState cameraState, int frame, boolean spectator, boolean updateChunksImmediately) {
        super.setupTerrain(viewport, cameraState, frame, spectator, updateChunksImmediately);

        double entityDistanceScale;

        entityDistanceScale = this.client.options.entityDistanceScaling().get();

        Entity.setViewScale(Mth.clamp((double) getEffectiveRenderDistance() / 8.0D, 1.0D, 2.5D) * entityDistanceScale);

        this.useEntityCulling = Celeritas.options().performance.useEntityCulling;
    }

    @Override
    public int getEffectiveRenderDistance() {
        return Minecraft.getInstance().options.getEffectiveRenderDistance();
    }

    @Override
    protected ChunkRenderMatrices createChunkRenderMatrices() {
        return new ChunkRenderMatrices(new Matrix4f(currentChunkRenderProjection), new Matrix4f(currentChunkRenderPose));
    }

    private ChunkVertexType chooseVertexType() {

        if (Celeritas.canUseVanillaVertices()) {
            return ChunkMeshFormats.VANILLA_LIKE;
        }

        return ChunkMeshFormats.COMPACT;
    }

    @Override
    protected ModernRenderSectionManager createRenderSectionManager(CommandList commandList) {
        return ModernRenderSectionManager.create(chooseVertexType(), this.world, this.renderDistance, commandList);
    }

    @Override
    public int renderBlockEntities(BlockEntityRenderContext blockEntityRenderContext) {
        this.blockEntityRequestedOutline = false;
        return super.renderBlockEntities(blockEntityRenderContext);
    }

    @Override
    protected void renderBlockEntityList(List<BlockEntity> list, BlockEntityRenderContext blockEntityRenderContext) {
        var blockEntityFilter = blockEntityRenderContext.blockEntityFilter();
        var viewport = this.currentViewport;
        var dispatcher = Minecraft.getInstance().getBlockEntityRenderDispatcher();

        for (var blockEntity : list) {
            if (blockEntityFilter != null && !blockEntityFilter.test(blockEntity)) {
                continue;
            }

            // Disabled for now as it is relatively expensive to do virtual dispatch on getRenderBoundingBox when most
            // TEs fit within the 1x1x1 area, and are thus likely to be visible anyway
            /*
            var aabb = blockEntity.getRenderBoundingBox();
            if (!viewport.isBoxVisible(aabb.minX, aabb.minY, aabb.minZ, aabb.maxX, aabb.maxY, aabb.maxZ)) {
                continue;
            }
             */


            renderBlockEntity(blockEntityRenderContext, dispatcher, blockEntity);
        }

    }

    private static void renderBlockEntity(BlockEntityRenderContext context,
                                          BlockEntityRenderDispatcher dispatcher,
                                          BlockEntity entity) {
        BlockPos pos = entity.getBlockPos();

        var matrices = context.pose();

        matrices.pushPose();
        matrices.translate((double) pos.getX() - context.x(), (double) pos.getY() - context.y(), (double) pos.getZ() - context.z());

        SortedSet<BlockDestructionProgress> breakingInfo = context.blockBreakingProgressions().get(pos.asLong());

        ModelFeatureRenderer.CrumblingOverlay crumblingOverlay;
        if (breakingInfo != null && !breakingInfo.isEmpty()) {
            crumblingOverlay = new ModelFeatureRenderer.CrumblingOverlay(breakingInfo.last().getProgress(), matrices.last());
        } else {
            crumblingOverlay = null;
        }
        // Kora: vanilla 1.21.11 takes no frustum here (NeoForge's added one, which upstream passed as null).
        var state = dispatcher.tryExtractRenderState(entity, context.tickDelta(), crumblingOverlay);
        if (state != null) {
            context.renderState().blockEntityRenderStates.add(state);
        }

        matrices.popPose();
    }

    public boolean didBlockEntityRequestOutline() {
        return blockEntityRequestedOutline;
    }

    /**
     * Returns whether or not the entity intersects with any visible chunks in the graph.
     * @return True if the entity is visible, otherwise false
     */
    public boolean isEntityVisible(Entity entity, AABB boundingBox) {
        if (!this.useEntityCulling || this.renderSectionManager.isInShadowPass()) {
            return true;
        }

        // Ensure entities with outlines or nametags are always visible
        if (ClientUtil.shouldEntityAppearGlowing(entity) || entity.shouldShowName()) {
            return true;
        }

        return this.isBoxVisible(boundingBox);
    }

    public boolean isBoxVisible(AABB box) {
        return this.isBoxVisible(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
    }


    public void setCurrentViewport(Viewport viewport) {
        this.currentViewport = viewport;
    }

    public record BlockEntityRenderContext(
            PoseStack pose,
            net.minecraft.client.renderer.state.LevelRenderState renderState,
            double x,
            double y,
            double z,
            Long2ObjectMap<SortedSet<BlockDestructionProgress>> blockBreakingProgressions,
            float tickDelta,
            @Nullable Predicate<BlockEntity> blockEntityFilter
    ) {

    }
}
