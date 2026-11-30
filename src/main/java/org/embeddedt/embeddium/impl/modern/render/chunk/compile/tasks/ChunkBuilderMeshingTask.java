package org.embeddedt.embeddium.impl.modern.render.chunk.compile.tasks;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceMap;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.level.block.AirBlock;
import org.embeddedt.embeddium.api.render.chunk.SectionInfoBuilder;
import org.embeddedt.embeddium.api.render.texture.SpriteUtil;
import org.embeddedt.embeddium.impl.modern.render.chunk.compile.ModernChunkBuildContext;
import org.embeddedt.embeddium.impl.render.chunk.RenderSection;
import org.embeddedt.embeddium.impl.render.chunk.compile.*;
import org.embeddedt.embeddium.impl.modern.render.chunk.compile.pipeline.BlockRenderCache;
import org.embeddedt.embeddium.impl.modern.render.chunk.compile.pipeline.BlockRenderContext;
import org.embeddedt.embeddium.impl.modern.render.chunk.compile.pipeline.GeometryCategory;
import org.embeddedt.embeddium.impl.render.chunk.compile.tasks.ChunkBuilderTask;
import org.embeddedt.embeddium.impl.render.chunk.data.BuiltSectionMeshParts;
import org.embeddedt.embeddium.impl.render.chunk.data.MinecraftBuiltRenderSectionData;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.SectionVisibilityBuilder;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.util.WorldUtil;
import org.embeddedt.embeddium.impl.util.task.CancellationToken;
import org.embeddedt.embeddium.impl.world.WorldSlice;
import org.embeddedt.embeddium.impl.world.cloned.ChunkRenderContext;
import net.minecraft.CrashReport;
import net.minecraft.CrashReportCategory;
import net.minecraft.ReportedException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.embeddedt.embeddium.api.ChunkDataBuiltEvent;
import org.embeddedt.embeddium.impl.chunk.MeshAppenderRenderer;
import org.joml.Vector3d;

import java.util.*;
import java.util.function.Predicate;

/**
 * Rebuilds all the meshes of a chunk for each given render pass with non-occluded blocks. The result is then uploaded
 * to graphics memory on the main thread.
 *
 * This task takes a slice of the world from the thread it is created on. Since these slices require rather large
 * array allocations, they are pooled to ensure that the garbage collector doesn't become overloaded.
 */
public class ChunkBuilderMeshingTask extends ChunkBuilderTask<ChunkBuildOutput> {
    private final RenderSection render;
    private final ChunkRenderContext renderContext;

    private final int buildTime;
    private final Vector3d camera;
    private final boolean rasterOcclusion;
    // Kora: when this task copied the world, on the render thread (ChangeTimes)
    private final long createdNanos = org.embeddedt.embeddium.impl.render.chunk.ChangeTimes.ENABLED ? System.nanoTime() : 0L;


    public ChunkBuilderMeshingTask(RenderSection render, ChunkRenderContext renderContext, int time, Vector3d camera,
                                   boolean rasterOcclusion) {
        this.render = render;
        this.renderContext = renderContext;
        this.buildTime = time;
        this.camera = camera;
        this.rasterOcclusion = rasterOcclusion;
    }

    @Override
    public ChunkBuildOutput execute(ChunkBuildContext jobContext, CancellationToken cancellationToken) {
        ModernChunkBuildContext buildContext = (ModernChunkBuildContext)jobContext;
        MinecraftBuiltRenderSectionData<TextureAtlasSprite, BlockEntity> renderData = new MinecraftBuiltRenderSectionData<>();
        SectionVisibilityBuilder occluder = new SectionVisibilityBuilder();

        ChunkBuildBuffers buffers = buildContext.buffers;
        buffers.init(renderData, this.render.getSectionIndex());

        BlockRenderCache cache = buildContext.cache;
        cache.init(this.renderContext);

        WorldSlice slice = cache.getWorldSlice();

        int minX = this.render.getOriginX();
        int minY = this.render.getOriginY();
        int minZ = this.render.getOriginZ();

        int maxX = minX + 16;
        int maxY = minY + 16;
        int maxZ = minZ + 16;

        // Initialise with minX/minY/minZ so initial getBlockState crash context is correct
        BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos(minX, minY, minZ);
        BlockPos.MutableBlockPos modelOffset = new BlockPos.MutableBlockPos();

        BlockRenderContext context = new BlockRenderContext(slice);



        ObjectArrayList<BlockModelPart> partsList = new ObjectArrayList<>();

        try {
            for (int y = minY; y < maxY; y++) {
                if (cancellationToken.isCancelled()) {
                    return null;
                }

                for (int z = minZ; z < maxZ; z++) {
                    for (int x = minX; x < maxX; x++) {
                        BlockState blockState = slice.getBlockState(x, y, z);

                        // Fast path - skip blocks that are air and don't have any custom logic
                        if (blockState.getBlock().getClass() == AirBlock.class) {
                            continue;
                        }

                        blockPos.set(x, y, z);
                        modelOffset.set(x & 15, y & 15, z & 15);

                        if (this.rasterOcclusion) {
                            occluder.markRenderable(x, y, z);
                        }


                        if (blockState.getRenderShape() == RenderShape.MODEL) {
                            long seed = blockState.getSeed(blockPos);
                            context.update(GeometryCategory.BLOCK, blockPos, modelOffset, blockState, seed);
                            // Kora: one section layer per block state on 1.21.11, as vanilla's SectionCompiler picks it.
                            context.renderLayer(ItemBlockRenderTypes.getChunkRenderType(blockState));

                            var blockRenderer = cache.getBlockRenderer();
                            var model = cache.getBlockModels().getBlockModel(blockState);
                            context.random().setSeed(seed);
                            model.collectParts(context.random(), partsList);

                            if (blockRenderer.needsFabricRenderer(model, partsList)) {
                                // Kora: a model only the Fabric Rendering API can draw (connected textures, a mod's own).
                                blockRenderer.renderFabricModel(context, model, buffers);
                            } else if (!partsList.isEmpty()) {
                                context.blockUsesAO(partsList.get(0).useAmbientOcclusion());
                                //noinspection ForLoopReplaceableByForEach
                                for (int i = 0; i < partsList.size(); i++) {
                                    context.model(partsList.get(i));
                                    blockRenderer.renderModel(context, buffers);
                                }
                            }
                            partsList.clear();

                        }

                        FluidState fluidState = blockState.getFluidState();

                        if (!fluidState.isEmpty()) {
                            context.model(null);
                            context.update(GeometryCategory.FLUID, blockPos, modelOffset, blockState, 42L);
                            context.renderLayer(ItemBlockRenderTypes.getRenderLayer(fluidState));
                            cache.getFluidRenderer().render(context, buffers);
                        }

                        if (WorldUtil.hasBlockEntity(blockState)) {
                            BlockEntity entity = slice.getBlockEntity(blockPos);

                            if (entity != null) {
                                BlockEntityRenderer<BlockEntity , net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState > renderer = Minecraft.getInstance().getBlockEntityRenderDispatcher().getRenderer(entity);

                                if (renderer != null) {
                                    (renderer.shouldRenderOffScreen()
                                            ? renderData.globalBlockEntities
                                            : renderData.culledBlockEntities).add(entity);
                                }
                            }
                        }

                        if (blockState.isSolidRender()) {
                            occluder.markOpaque(x, y, z);
                        }
                    }
                }
            }

            var meshAppenders = renderContext.getMeshAppenders();

            if (this.rasterOcclusion && !meshAppenders.isEmpty()) {
                occluder.markSectionRenderable();
            }

            MeshAppenderRenderer.renderMeshAppenders(meshAppenders, context.localSlice(), renderContext.getOrigin(), buffers);
        } catch (ReportedException ex) {
            // Propagate existing crashes (add context)
            throw fillCrashInfo(ex.getReport(), slice, blockPos);
        } catch (Throwable ex) {
            // Create a new crash report for other exceptions (e.g. thrown in getQuads)
            throw fillCrashInfo(CrashReport.forThrowable(ex, "Encountered exception while building chunk meshes"), slice, blockPos);
        }

        Reference2ReferenceMap<TerrainRenderPass, BuiltSectionMeshParts> meshes = BuiltSectionMeshParts.groupFromBuildBuffers(buffers, (float) (camera.x - minX), (float) (camera.y - minY), (float) (camera.z - minZ));

        if (!meshes.isEmpty()) {
            renderData.hasBlockGeometry = true;
        }

        if (this.rasterOcclusion) {
            // Kora: the blocks just past the section, read as the section's own are marked opaque (OccluderBoxes)
            renderData.occluderBoxes = occluder.computeOccluderBoxes(
                    (x, y, z) -> slice.getBlockState(minX + x, minY + y, minZ + z).isSolidRender());
        }

        renderData.visibilityData = occluder.computeVisibilityEncoding();

        postSectionDataBuiltEvent(renderData);

        ChunkBuildOutput output = new ChunkBuildOutput(this.render, renderData, meshes, this.buildTime);
        output.createdNanos = this.createdNanos;
        output.submitted = this.submitted;
        return output;
    }

    private static void postSectionDataBuiltEvent(MinecraftBuiltRenderSectionData<TextureAtlasSprite, BlockEntity> renderData) {
        ChunkDataBuiltEvent.BUS.post(new ChunkDataBuiltEvent(new SectionInfoBuilder() {
            @Override
            public void addSprite(TextureAtlasSprite sprite) {
                if (!SpriteUtil.hasAnimation(sprite)) {
                    return;
                }
                renderData.animatedSprites.add(sprite);
            }

            @Override
            public void addBlockEntity(BlockEntity entity, boolean cull) {
                (cull ? renderData.culledBlockEntities : renderData.globalBlockEntities).add(entity);
            }

            @Override
            public void removeBlockEntitiesIf(Predicate<BlockEntity> filter) {
                renderData.culledBlockEntities.removeIf(filter);
                renderData.globalBlockEntities.removeIf(filter);
            }
        }));
    }

    private ReportedException fillCrashInfo(CrashReport report, WorldSlice slice, BlockPos pos) {
        CrashReportCategory crashReportSection = report.addCategory("Block being rendered", 1);

        BlockState state = null;
        try {
            state = slice.getBlockState(pos);
        } catch (Exception ignored) {}
        CrashReportCategory.populateBlockDetails(crashReportSection,  slice,  pos, state);

        crashReportSection.setDetail("Chunk section", this.render);
        if (this.renderContext != null) {
            crashReportSection.setDetail("Render context volume", this.renderContext.getVolume());
        }

        return new ReportedException(report);
    }
}
