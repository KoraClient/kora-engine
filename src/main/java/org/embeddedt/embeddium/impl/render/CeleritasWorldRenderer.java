package org.embeddedt.embeddium.impl.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexMultiConsumer;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.EntityOcclusion;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.CullInputs;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.EntityCullData;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.OcclusionStamped;
import org.embeddedt.embeddium.impl.util.KoraFlags;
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

    // Kora: the copies the chunk renderer draws with, refilled for each layer (nothing keeps them past the draw call)
    // instead of a record and two matrices allocated per layer per frame.
    private final Matrix4f chunkRenderProjection = new Matrix4f();
    private final Matrix4f chunkRenderModelView = new Matrix4f();
    private final ChunkRenderMatrices chunkRenderMatrices = new ChunkRenderMatrices(this.chunkRenderProjection, this.chunkRenderModelView);

    @Override
    protected ChunkRenderMatrices createChunkRenderMatrices() {
        this.chunkRenderProjection.set(currentChunkRenderProjection);
        this.chunkRenderModelView.set(currentChunkRenderPose);
        return this.chunkRenderMatrices;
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
        // Kora: the culled ones only. On 1.21.11 vanilla's extractVisibleBlockEntities, which runs first, already
        // extracts every globally rendered block entity from the level's own set (ClientLevel.onBlockEntityAdded fills
        // it, whatever compiles the sections); extracting the engine's global list as well gave beacons, end gateways
        // and structure blocks two render states each.
        return this.renderCulledBlockEntities(blockEntityRenderContext);
    }

    @Override
    protected void renderBlockEntityList(List<BlockEntity> list, BlockEntityRenderContext blockEntityRenderContext) {
        var blockEntityFilter = blockEntityRenderContext.blockEntityFilter();
        var viewport = this.currentViewport;
        var dispatcher = Minecraft.getInstance().getBlockEntityRenderDispatcher();
        boolean occlusion = EntityOcclusion.enabled();
        int stamp = EntityOcclusion.currentStamp();

        // Kora: by index (the lists are List.copyOf's, random access), without an iterator per section per frame.
        for (int i = 0, n = list.size(); i < n; i++) {
            var blockEntity = list.get(i);
            if (blockEntityFilter != null && !blockEntityFilter.test(blockEntity)) {
                continue;
            }

            // Kora: the occlusion culling (EntityOcclusion), for vanilla's block entity types, whose renderers draw within
            // a block of their own (beacons, end gateways and structure blocks draw farther and are globally rendered,
            // never here); a modded type may draw anywhere, so it's always drawn. Not stamped when the entity culling's
            // mixins are turned off in the engine's config file (the kora-terrain reference): then nothing is culled.
            if (occlusion && blockEntity instanceof OcclusionStamped stamped && this.isVanillaBlockEntity(blockEntity)) {
                BlockPos pos = blockEntity.getBlockPos();
                EntityOcclusion.recordBlockEntity(stamped, pos.getX(), pos.getY(), pos.getZ());

                if (stamped.kora$occlusionStamp() == stamp) {
                    continue;
                }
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

    // Kora: whether each block entity type is vanilla's, looked up once per type (render thread only).
    private final Reference2BooleanOpenHashMap<BlockEntityType<?>> vanillaBlockEntityTypes = new Reference2BooleanOpenHashMap<>();

    private boolean isVanillaBlockEntity(BlockEntity blockEntity) {
        BlockEntityType<?> type = blockEntity.getType();
        var map = this.vanillaBlockEntityTypes;

        if (map.containsKey(type)) {
            return map.getBoolean(type);
        }

        var key = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
        boolean vanilla = key != null && Identifier.DEFAULT_NAMESPACE.equals(key.getNamespace());
        map.put(type, vanilla);
        return vanilla;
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
     *
     * <p>Kora (decision 23: nothing a pixel would show is hidden): the box tested holds what the entity draws past its
     * culling box: its shadow (out to the renderer's radius, times the entity's scale, and down to the block tops up
     * to two blocks below its feet: EntityRenderer.extractShadow) and its fire when burning (FlameFeatureRenderer's
     * quads reach 0.35 of its width past its sides and less than twice its width above it). Display entities are never
     * skipped: a text or item display may be scaled far past the box its maker set. Then the occlusion culling's verdict
     * (EntityOcclusion): the box, grown by how far the entity may move, is recorded for the next search, and the entity
     * skipped while a current verdict hides a box it lies in; players and mannequins only with entities.culling.players.
     * The entity's own inputs to it (glowing, its name shown, its fire, its scale) are kept on it until what they read
     * changes, where its class reads them as vanilla's own do (CullInputs: the Close prompt's culling test).
     *
     * @param boundingBox the renderer's culling box, grown by half a block (EntityRenderer.shouldRender)
     * @param shadowRadius the renderer's shadow radius
     * @return True if the entity is visible, otherwise false
     */
    public boolean isEntityVisible(Entity entity, AABB boundingBox, float shadowRadius) {
        if (!this.useEntityCulling || this.renderSectionManager.isInShadowPass()) {
            if (EntityOcclusion.DEBUG) {
                EntityOcclusion.countEarly++;
            }
            return true;
        }

        // KORA: what the engine keeps on every entity (its stamps, its section answer, its inputs), asked for once
        EntityCullData data = entity instanceof EntityCullData d ? d : null;
        // KORA: its own inputs kept (CullInputs); 0 where its class or type keeps none, or they aren't kept
        int kept = data != null && CullInputs.keep() ? CullInputs.flags(data, entity) : 0;

        if (KoraFlags.REUSE_COMPARE && kept != 0) {
            CullInputs.compare(data, entity, kept);
        }

        // Ensure entities with outlines or nametags are always visible
        if (kept != 0 ? CullInputs.drawnAlways(kept) : ClientUtil.shouldEntityAppearGlowing(entity) || entity.shouldShowName()) {
            if (EntityOcclusion.DEBUG) {
                EntityOcclusion.countEarly++;
            }
            return true;
        }

        if (entity instanceof Display) {
            if (EntityOcclusion.DEBUG) {
                EntityOcclusion.countEarly++;
            }
            return true;
        }

        double minX = boundingBox.minX, minY = boundingBox.minY, minZ = boundingBox.minZ;
        double maxX = boundingBox.maxX, maxY = boundingBox.maxY, maxZ = boundingBox.maxZ;
        double x = entity.getX(), y = entity.getY(), z = entity.getZ();

        float radius = shadowRadius;

        if (entity instanceof LivingEntity living) {
            radius = shadowRadius * Math.max(1.0F, (kept & CullInputs.LIVING) != 0 ? CullInputs.scale(data, living) : living.getScale());
        }

        if (radius > 0.0F) {
            minX = Math.min(minX, x - radius);
            maxX = Math.max(maxX, x + radius);
            minZ = Math.min(minZ, z - radius);
            maxZ = Math.max(maxZ, z + radius);
        }

        // the shadow lies on block tops from its feet down to one block below them (extractShadow); for an entity on the
        // ground the lower ones are inside the block it stands on, which no pixel shows
        minY = Math.min(minY, entity.onGround() ? y : Math.floor(y - 1.0));

        if (kept != 0 ? CullInputs.onFire(data, entity, kept) : entity.displayFireAnimation()) {
            double width = entity.getBbWidth();
            minX -= 0.35 * width;
            maxX += 0.35 * width;
            minZ -= 0.35 * width;
            maxZ += 0.35 * width;
            maxY += 2.0 * width;
        }

        // KORA: the section test's answer kept with the sections the box covers and the search it read (the Reuse prompt's
        // culling work kept): the same answer, without the lattice reads
        boolean inSections = KoraFlags.KEEP_SECTION_ANSWERS && data != null
                ? this.isBoxVisible(data, minX, minY, minZ, maxX, maxY, maxZ)
                : this.isBoxVisible(minX, minY, minZ, maxX, maxY, maxZ);

        if (!inSections) {
            if (EntityOcclusion.DEBUG) {
                EntityOcclusion.countOutside++;
            }
            return false;
        }

        if (EntityOcclusion.enabled() && data != null && (EntityOcclusion.cullPlayers() || !(entity instanceof Avatar))) {
            // How far it may move before a later frame draws the next search: three ticks at its last tick's pace. Only
            // how often the verdict holds depends on it: one for a box the entity has left is never taken.
            double dx = x - entity.xOld, dy = y - entity.yOld, dz = z - entity.zOld;
            double margin = 0.0625 + 3.0 * Math.sqrt(dx * dx + dy * dy + dz * dz);
            EntityOcclusion.recordEntity(data, minX - margin, minY - margin, minZ - margin, maxX + margin, maxY + margin, maxZ + margin);

            if (EntityOcclusion.DEBUG) {
                EntityOcclusion.countRecorded++;
            }

            if (EntityOcclusion.isHidden(data, minX, minY, minZ, maxX, maxY, maxZ)) {
                // KORA: counted for the debug log, and for the performance overlay while it shows the count
                if (EntityOcclusion.DEBUG || EntityOcclusion.counting) {
                    EntityOcclusion.countHidden++;
                }
                return false;
            }
        } else if (EntityOcclusion.DEBUG) {
            EntityOcclusion.countEarly++;
        }

        return true;
    }

    public boolean isBoxVisible(AABB box) {
        return this.isBoxVisible(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
    }


    public void setCurrentViewport(Viewport viewport) {
        this.currentViewport = viewport;
    }

    /**
     * What one frame's block-entity extraction needs. Kora: a holder refilled every frame (upstream: a record allocated
     * per frame; CLAUDE.md decision 3), with the record's accessor names.
     */
    public static final class BlockEntityRenderContext {
        private PoseStack pose;
        private net.minecraft.client.renderer.state.LevelRenderState renderState;
        private double x, y, z;
        private Long2ObjectMap<SortedSet<BlockDestructionProgress>> blockBreakingProgressions;
        private float tickDelta;
        private @Nullable Predicate<BlockEntity> blockEntityFilter;

        public BlockEntityRenderContext set(PoseStack pose, net.minecraft.client.renderer.state.LevelRenderState renderState,
                                            double x, double y, double z,
                                            Long2ObjectMap<SortedSet<BlockDestructionProgress>> blockBreakingProgressions,
                                            float tickDelta, @Nullable Predicate<BlockEntity> blockEntityFilter) {
            this.pose = pose;
            this.renderState = renderState;
            this.x = x;
            this.y = y;
            this.z = z;
            this.blockBreakingProgressions = blockBreakingProgressions;
            this.tickDelta = tickDelta;
            this.blockEntityFilter = blockEntityFilter;
            return this;
        }

        public PoseStack pose() { return this.pose; }
        public net.minecraft.client.renderer.state.LevelRenderState renderState() { return this.renderState; }
        public double x() { return this.x; }
        public double y() { return this.y; }
        public double z() { return this.z; }
        public Long2ObjectMap<SortedSet<BlockDestructionProgress>> blockBreakingProgressions() { return this.blockBreakingProgressions; }
        public float tickDelta() { return this.tickDelta; }
        public @Nullable Predicate<BlockEntity> blockEntityFilter() { return this.blockEntityFilter; }
    }
}
