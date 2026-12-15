package org.embeddedt.embeddium.impl.modern.render.chunk;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.embeddedt.embeddium.api.ChunkMeshEvent;
import org.embeddedt.embeddium.api.render.texture.SpriteUtil;
import org.embeddedt.embeddium.impl.Celeritas;
import org.embeddedt.embeddium.impl.gl.compat.FogHelper;
import org.embeddedt.embeddium.impl.gl.device.CommandList;
import org.embeddedt.embeddium.impl.modern.render.chunk.compile.ModernChunkBuildContext;
import org.embeddedt.embeddium.impl.modern.render.chunk.compile.tasks.ChunkBuilderMeshingTask;
import org.embeddedt.embeddium.impl.render.ShaderModBridge;
import org.embeddedt.embeddium.impl.render.chunk.RenderPassConfiguration;
import org.embeddedt.embeddium.impl.render.chunk.RenderSection;
import org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager;
import org.embeddedt.embeddium.impl.render.chunk.fog.FogService;
import org.embeddedt.embeddium.impl.render.chunk.lists.SectionTicker;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.AsyncOcclusionMode;
import org.embeddedt.embeddium.impl.render.chunk.sprite.GenericSectionSpriteTicker;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkVertexType;
import org.embeddedt.embeddium.impl.render.viewport.Viewport;
import org.embeddedt.embeddium.impl.util.KoraFlags;
import org.embeddedt.embeddium.impl.util.WorldUtil;
import org.embeddedt.embeddium.impl.util.sodium.FlawlessFrames;
import org.embeddedt.embeddium.impl.world.WorldSlice;
import org.embeddedt.embeddium.impl.world.cloned.ChunkRenderContext;
import org.embeddedt.embeddium.impl.world.cloned.ClonedChunkSectionCache;
import org.embeddedt.embeddium.impl.world.cloned.FreshCopies;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.Collection;
import java.util.Iterator;
import java.util.List;

public class ModernRenderSectionManager extends RenderSectionManager {
    private final ClientLevel world;
    private final ClonedChunkSectionCache sectionCache;

    public ClonedChunkSectionCache getSectionCache() {
        return this.sectionCache;
    }

    protected ModernRenderSectionManager(RenderPassConfiguration<?> configuration, ClientLevel world, int renderDistance, CommandList commandList) {
        super(configuration,
                () -> new ModernChunkBuildContext(world, configuration),
                ModernChunkRenderer::new,
                renderDistance,
                commandList,
                WorldUtil.getMinSection(world),
                WorldUtil.getMaxSection(world),
                Celeritas.options().performance.chunkBuilderThreads,
                ShaderModBridge.areShadersEnabled());
        this.world = world;
        this.sectionCache = new ClonedChunkSectionCache(this.world);
    }

    public static ModernRenderSectionManager create(ChunkVertexType vertexType, ClientLevel world, int renderDistance, CommandList commandList) {
        var renderPassConfiguration = org.embeddedt.embeddium.impl.render.terrain.PostmodernRenderPassConfigurationBuilder.createRenderPassConfiguration(vertexType);
        return new ModernRenderSectionManager(renderPassConfiguration, world, renderDistance, commandList);
    }

    protected boolean isSectionVisuallyEmpty(int x, int y, int z) {
        ChunkAccess chunk = this.world.getChunk(x, z);
        LevelChunkSection section = chunk.getSections()[WorldUtil.getSectionIndexFromSectionY(this.world, y)];

        return WorldUtil.isSectionEmpty(section) && ChunkMeshEvent.post(this.world, SectionPos.of(x, y, z)).isEmpty();
    }


    @Override
    protected AsyncOcclusionMode getAsyncOcclusionMode() {
        return Celeritas.options().performance.asyncOcclusionMode;
    }

    @Override
    protected boolean shouldUseOcclusionCulling(Viewport viewport, boolean spectator) {
        final boolean useOcclusionCulling;
        var camBlockPos = viewport.getBlockCoord();
        BlockPos origin = new BlockPos(camBlockPos.x(), camBlockPos.y(), camBlockPos.z());

        if (spectator && this.world.getBlockState(origin).isSolidRender(
        ))
        {
            useOcclusionCulling = false;
        } else {
            useOcclusionCulling = Minecraft.getInstance().smartCull;
        }
        return useOcclusionCulling;
    }

    @Override
    public void updateChunks(boolean updateImmediately) {
        this.sectionCache.cleanup();

        if (KoraFlags.FRESH_COPIES_DEBUG) {
            FreshCopies.tick();
        }

        super.updateChunks(updateImmediately);
    }

    @Override
    protected @Nullable ChunkBuilderMeshingTask createRebuildTask(RenderSection render, int frame) {
        ChunkRenderContext context = WorldSlice.prepare(this.world, SectionPos.of(render.getChunkX(), render.getChunkY(), render.getChunkZ()), this.sectionCache);

        if (context == null) {
            return null;
        }

        // Kora: the raster's occluders whenever a search can use the raster (also Kora's raster while still, and the
        // raster for the entities' occlusion culling alone), and a copy of the camera position, which the task reads
        // later on a builder thread while the render thread reuses its own (RenderSectionManager.cameraPositions).
        return new ChunkBuilderMeshingTask(render, context, frame, new Vector3d(this.cameraPosition),
                this.buildsOccluders());
    }

    @Override
    protected void invalidateCachedSectionData(RenderSection section) {
        super.invalidateCachedSectionData(section);
        this.sectionCache.invalidate(section.getChunkX(), section.getChunkY(), section.getChunkZ());
    }

    @Override
    protected void untrackedSectionChanged(int x, int y, int z) {
        super.untrackedSectionChanged(x, y, z);

        // Kora: a neighbor's build copies a section before the engine has one there; the copy goes with the change, as
        // a section's own does (KoraFlags#FRESH_COPIES)
        if (KoraFlags.FRESH_COPIES) {
            boolean held = this.sectionCache.invalidate(x, y, z);

            if (KoraFlags.FRESH_COPIES_DEBUG) {
                FreshCopies.count(held, x, y, z);
            }
        } else if (KoraFlags.FRESH_COPIES_DEBUG) {
            FreshCopies.count(this.sectionCache.holds(x, y, z), x, y, z);
        }
    }

    @Override
    protected @Nullable SectionTicker createSectionTicker() {
        return new GenericSectionSpriteTicker<>(SpriteUtil::markSpriteActive);
    }

    @Override
    protected boolean useRasterOcclusionCulling() {
        return Celeritas.options().performance.useRasterOcclusionCulling;
    }

    @Override
    public FogService getFogService() {
        return FogHelper.INSTANCE;
    }

    @Override
    protected boolean useFogOcclusion() {
        // TODO: does *every* shaderpack really disable fog?
        return Celeritas.options().performance.useFogOcclusion && !ShaderModBridge.areShadersEnabled();
    }

    @Override
    protected boolean allowImportantRebuilds() {
        return !Celeritas.options().performance.alwaysDeferChunkUpdates;
    }

    @Override
    protected boolean shouldRespectUpdateTaskQueueSizeLimit() {
        return !FlawlessFrames.isActive();
    }

    public void markShadowGraphDirty() {
        if (this.shadowRenderListManager != null) {
            this.shadowRenderListManager.setNeedsUpdate(true);
        }
    }
}
