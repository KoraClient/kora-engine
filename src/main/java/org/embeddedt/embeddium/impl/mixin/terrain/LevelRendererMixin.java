package org.embeddedt.embeddium.impl.mixin.terrain;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.vertex.PoseStack;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.world.phys.Vec3;
import org.embeddedt.embeddium.impl.blaze3d.CeleritasCommandEncoder;
import org.embeddedt.embeddium.impl.gl.device.RenderDevice;
import org.embeddedt.embeddium.impl.render.CeleritasWorldRenderer;
import org.embeddedt.embeddium.impl.gl.compat.FogHelper;
import org.embeddedt.embeddium.impl.render.terrain.PostmodernRenderPassConfigurationBuilder;
import org.embeddedt.embeddium.impl.render.terrain.SimpleWorldRenderer;
import org.embeddedt.embeddium.impl.render.viewport.ViewportProvider;
import org.embeddedt.embeddium.impl.world.WorldRendererExtended;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.EnumMap;
import java.util.SortedSet;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin implements WorldRendererExtended {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    @Final
    private SectionOcclusionGraph sectionOcclusionGraph;

    @Shadow
    @Final
    private Long2ObjectMap<SortedSet<BlockDestructionProgress>> destructionProgress;
    @Shadow
    @Final
    private LevelRenderState levelRenderState;
    @Unique
    private CeleritasWorldRenderer celeritas$renderer;

    // Kora: per-frame holders, refilled each frame instead of allocated (CLAUDE.md decision 3).
    @Unique
    private final SimpleWorldRenderer.CameraState celeritas$cameraState = new SimpleWorldRenderer.CameraState();
    @Unique
    private final Matrix4f celeritas$chunkRenderPose = new Matrix4f();
    @Unique
    private ChunkSectionsToRender celeritas$emptySections;
    @Unique
    private final PoseStack celeritas$blockEntityPose = new PoseStack();
    @Unique
    private final CeleritasWorldRenderer.BlockEntityRenderContext celeritas$blockEntityContext = new CeleritasWorldRenderer.BlockEntityRenderContext();

    @Inject(method = "<init>", at = @At("RETURN"))
    private void initializeRenderer(CallbackInfo ci) {
        this.celeritas$renderer = new CeleritasWorldRenderer(this.minecraft);
    }

    /**
     * Kora: the frame's projection matrix, the second Matrix4f renderLevel takes (as upstream captured it on 1.21.11,
     * a0c0a9e4f; 26.1 takes it from GameRenderer). A variable injector: renderLevel runs every frame.
     */
    @ModifyVariable(method = "renderLevel", at = @At("HEAD"), argsOnly = true, ordinal = 1)
    private Matrix4f celeritas$captureProjectionMatrix(Matrix4f projectionMatrix) {
        this.celeritas$renderer.setCurrentChunkRenderProjection(projectionMatrix);
        return projectionMatrix;
    }

    @Redirect(method = "allChanged()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;getEffectiveRenderDistance()I", ordinal = 1))
    private int nullifyBuiltChunkStorage(Options options) {
        // Do not allow any resources to be allocated
        return 0;
    }

    /**
     * Kora: set while {@code setLevel} runs after giving the engine a world it just made a renderer for, so the
     * {@code allChanged} that setLevel calls itself doesn't make a second one (KoraFlags.RESTART_ONCE).
     */
    @Unique
    private boolean celeritas$freshWorld;

    @Inject(method = "allChanged()V", at = @At("RETURN"))
    private void onReload(CallbackInfo ci) {
        if (this.celeritas$freshWorld) {
            // Kora: setLevel's own allChanged, right after setWorld made this world's renderer with the same options
            this.celeritas$freshWorld = false;
            return;
        }

        RenderDevice.enterManagedCode();

        try {
            this.celeritas$renderer.reload();
        } finally {
            RenderDevice.exitManagedCode();
        }
    }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void onWorldChanged(ClientLevel world, CallbackInfo ci) {
        RenderDevice.enterManagedCode();

        try {
            int starts = this.celeritas$renderer.getRendererStarts();
            this.celeritas$renderer.setWorld(world);
            this.celeritas$freshWorld = org.embeddedt.embeddium.impl.util.KoraFlags.RESTART_ONCE && world != null
                    && this.celeritas$renderer.getRendererStarts() != starts;
        } finally {
            RenderDevice.exitManagedCode();
        }
    }

    /** Kora: whatever happened in setLevel, the next allChanged (a reload of options or resources) reloads. */
    @Inject(method = "setLevel", at = @At("RETURN"))
    private void celeritas$afterWorldChanged(ClientLevel world, CallbackInfo ci) {
        this.celeritas$freshWorld = false;
    }

    @Inject(method = "needsUpdate", at = @At("RETURN"))
    private void onTerrainUpdateScheduled(CallbackInfo ci) {
        this.celeritas$renderer.scheduleTerrainUpdate();
    }

    /**
     * @reason Redirect the check to our renderer
     * @author JellySquid
     */
    @Overwrite
    public int countRenderedSections() {
        return this.celeritas$renderer.getVisibleChunkCount();
    }

    /**
     * @reason Redirect the check to our renderer
     * @author JellySquid
     */
    @Overwrite
    public boolean hasRenderedAllSections() {
        return this.celeritas$renderer.isTerrainRenderComplete();
    }

    /**
     * @reason Redirect the check to our renderer
     * @author JellySquid
     */
    @Overwrite
    public String getSectionStatistics() {
        return this.celeritas$renderer.getChunksDebugString();
    }

    @Overwrite
    private void cullTerrain(Camera camera, Frustum frustum, boolean spectator) {
        var viewport = ((ViewportProvider) frustum).sodium$createViewport();

        if (this.sectionOcclusionGraph.consumeFrustumUpdate()) {
            this.celeritas$renderer.scheduleTerrainUpdate();
        }

        Vec3 pos = camera.position();
        float pitch = camera.xRot();
        float yaw = camera.yRot();
        float fogDistance = FogHelper.INSTANCE.getFogCutoff();

        // Kora: one holder, refilled every frame.
        var cameraState = this.celeritas$cameraState.set(
                pos.x, pos.y, pos.z,
                pitch, yaw, fogDistance
        );

        RenderDevice.enterManagedCode();

        try {
            this.celeritas$renderer.setupTerrain(viewport, cameraState, this.celeritas$renderer.nextFrame(), spectator, false);
        } finally {
            RenderDevice.exitManagedCode();
        }
    }

    /**
     * @author embeddedt
     * @reason Celeritas renders the chunks itself, so we return a blank list here.
     */
    @Overwrite
    private ChunkSectionsToRender prepareChunkRenders(Matrix4fc matrix, double cameraX, double cameraY, double cameraZ) {
        // Kora: one matrix refilled every frame (the renderer copies what it keeps).
        celeritas$renderer.setCurrentChunkRenderPose(this.celeritas$chunkRenderPose.set(matrix));
        // Kora: vanilla only calls renderGroup on the result, which the engine redirects, so one empty instance serves
        // every frame until the block atlas's texture changes (a resource reload). 1.21.11's texture manager knows the
        // atlas by its texture's location (26.1: by its atlas id; AtlasIds.BLOCKS here registered an empty texture and
        // logged "Missing resource minecraft:blocks").
        var blocksAtlas = this.minecraft.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
        var sections = this.celeritas$emptySections;
        if (sections == null || sections.textureView() != blocksAtlas) {
            // Kora: an empty draw list for every layer, so vanilla's renderGroup can run on it (below) and draw nothing.
            var draws = new EnumMap<ChunkSectionLayer, java.util.List<com.mojang.blaze3d.systems.RenderPass.Draw<GpuBufferSlice[]>>>(ChunkSectionLayer.class);
            for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
                draws.put(layer, java.util.List.of());
            }
            sections = new ChunkSectionsToRender(blocksAtlas, draws, 0, new GpuBufferSlice[0]);
            this.celeritas$emptySections = sections;
        }
        return sections;
    }


    // Kora: on Fabric the main pass's lambda keeps its intermediary name (lambda$addMainPass$0 on 26.1's Mojang names).
    @Redirect(method = "method_62214", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/blaze3d/textures/GpuSampler;)V"))
    private void renderChunksWithCeleritas(ChunkSectionsToRender sectionsToRender, ChunkSectionLayerGroup group, GpuSampler terrainSampler) {
        // Kora: mods that inject into renderGroup must still see the call this redirect replaces. Distant Horizons draws
        // its fade between its far terrain and the real chunks at the head of the translucent and tripwire groups;
        // without it, its far terrain showed over near chunks at the edge of the render distance (docs/PHASE1.md 3.4).
        // With such a mod loaded, vanilla's renderGroup runs first on the empty list: their injections run where they do
        // in vanilla, and vanilla's own body opens and closes a render pass and draws nothing. Without one it isn't
        // called, since it allocates a render pass and a label each time.
        if (org.embeddedt.embeddium.impl.util.KoraFlags.CALL_RENDER_GROUP) {
            sectionsToRender.renderGroup(group, terrainSampler);
        }

        RenderDevice.enterManagedCode();
        var cameraPos = this.levelRenderState.cameraRenderState.pos;
        PostmodernRenderPassConfigurationBuilder.PostmodernPipeline.vanillaTerrainSampler = terrainSampler;
        try {
            // Kora: with GPU occlusion culling (the engine's GpuOcclusionCuller), the opaque group records the whole
            // terrain's draw commands and draws its own layers culled against its depth target; the later groups draw
            // what it recorded. Without it, every layer as before.
            boolean drawn;

            if (group == ChunkSectionLayerGroup.OPAQUE) {
                if (this.celeritas$allLayers == null) {
                    this.celeritas$allLayers = ChunkSectionLayer.values();
                }

                var depth = group.outputTarget().getDepthTextureView();
                // Kora: the depth texture's name as the engine's service knows it, asked of the encoder
                // (docs/vulkan/PHASE3.md): OpenGL's own, or the one Kora's Vulkan layer gives it; 0 where it has none.
                int depthName = depth == null ? 0
                        : ((CeleritasCommandEncoder) RenderSystem.getDevice().createCommandEncoder()).celeritas$textureName(depth.texture());
                drawn = depthName != 0 && celeritas$renderer.drawTerrainCulled(group.layers(),
                        this.celeritas$allLayers, cameraPos.x, cameraPos.y, cameraPos.z,
                        depthName, depth.getWidth(0), depth.getHeight(0));

                // The culler's compute passes bind their programs without Blaze3D's encoder. A terrain pass after them
                // makes the encoder forget its program as it ends; when none drew (only translucent terrain in view),
                // this does, so the next draw binds its own.
                if (drawn) {
                    ((CeleritasCommandEncoder) RenderSystem.getDevice().createCommandEncoder()).celeritas$invalidateAppliedState();
                }
            } else {
                drawn = celeritas$renderer.drawRecordedLayers(group.layers(), cameraPos.x, cameraPos.y, cameraPos.z);
            }

            if (!drawn) {
                for (ChunkSectionLayer layer : group.layers()) {
                    celeritas$renderer.drawChunkLayer(layer, cameraPos.x, cameraPos.y, cameraPos.z);
                }
            }
        } finally {
            RenderDevice.exitManagedCode();
        }
    }

    // Kora: every terrain layer, in order (values() copies its array on each call). No initializer: a mixin's
    // instance fields with initializers and a static initializer don't mix (CLAUDE.md, the mixin check).
    @Unique
    private ChunkSectionLayer[] celeritas$allLayers;

    // Kora: vanilla 1.21.11's extraction takes no frustum and has no block-entity outlines (NeoForge adds both). It runs
    // every frame, so a variable injector at its end (it has one return) rather than an @Inject, which allocates a
    // CallbackInfo per call, and one context and pose stack refilled per frame.
    @ModifyVariable(method = "extractVisibleBlockEntities(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/state/LevelRenderState;)V", at = @At("TAIL"), argsOnly = true)
    private LevelRenderState extractCeleritasBlockEntities(LevelRenderState renderState, @Local(argsOnly = true) Camera camera, @Local(argsOnly = true) float partialTick) {
        var cameraPos = camera.position();
        celeritas$renderer.renderBlockEntities(this.celeritas$blockEntityContext.set(
                this.celeritas$blockEntityPose,
                renderState,
                cameraPos.x,
                cameraPos.y,
                cameraPos.z,
                this.destructionProgress,
                partialTick,
                null
        ));
        return renderState;
    }

    @Override
    public CeleritasWorldRenderer sodium$getWorldRenderer() {
        return celeritas$renderer;
    }

    @Overwrite
    public boolean isSectionCompiledAndVisible(BlockPos pos) {
        return this.celeritas$renderer.isSectionReady(
                SectionPos.blockToSectionCoord(pos.getX()),
                SectionPos.blockToSectionCoord(pos.getY()),
                SectionPos.blockToSectionCoord(pos.getZ())
        );
    }

    /**
     * @reason Redirect chunk updates to our renderer
     * @author JellySquid
     */
    @Overwrite
    public void setBlocksDirty(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        this.celeritas$renderer.scheduleRebuildForBlockArea(minX, minY, minZ, maxX, maxY, maxZ, false);
    }

    /**
     * @reason Redirect chunk updates to our renderer
     * @author JellySquid
     */
    @Overwrite
    public void setSectionDirtyWithNeighbors(int x, int y, int z) {
        this.celeritas$renderer.scheduleRebuildForChunks(x - 1, y - 1, z - 1, x + 1, y + 1, z + 1, false);
    }

    /**
     * @reason Redirect chunk updates to our renderer
     * @author JellySquid
     */
    @Overwrite
    private void setBlockDirty(BlockPos pos, boolean important) {
        this.celeritas$renderer.scheduleRebuildForBlockArea(pos.getX() - 1, pos.getY() - 1, pos.getZ() - 1, pos.getX() + 1, pos.getY() + 1, pos.getZ() + 1, important);
    }

    /**
     * @reason Redirect chunk updates to our renderer
     * @author JellySquid
     */
    @Overwrite
    private void setSectionDirty(int x, int y, int z, boolean important) {
        this.celeritas$renderer.scheduleRebuildForChunk(x, y, z, important);
    }
}
