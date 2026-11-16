package org.embeddedt.embeddium.impl.render.chunk.compile;

import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import org.embeddedt.embeddium.impl.gl.util.VertexRange;
import org.embeddedt.embeddium.impl.model.quad.properties.ModelQuadFacing;
import org.embeddedt.embeddium.impl.render.chunk.RenderPassConfiguration;
import org.embeddedt.embeddium.impl.render.chunk.RenderSection;
import org.embeddedt.embeddium.impl.render.chunk.compile.buffers.BakedChunkModelBuilder;
import org.embeddedt.embeddium.impl.render.chunk.compile.buffers.ChunkModelBuilder;
import org.embeddedt.embeddium.impl.render.chunk.data.BuiltRenderSectionData;
import org.embeddedt.embeddium.impl.render.chunk.data.BuiltSectionMeshParts;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.render.chunk.terrain.material.Material;
import org.embeddedt.embeddium.impl.common.util.NativeBuffer;
import org.embeddedt.embeddium.impl.render.chunk.sorting.SortState;
import org.embeddedt.embeddium.impl.render.chunk.vertex.builder.ChunkMeshBufferBuilder;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkVertexEncoder;

import java.nio.ByteBuffer;
import java.util.*;

/**
 * A collection of temporary buffers for each worker thread which will be used to build chunk meshes for given render
 * passes. This makes a best-effort attempt to pick a suitable size for each scratch buffer, but will never try to
 * shrink a buffer.
 */
public final class ChunkBuildBuffers {
    private static final ModelQuadFacing[] ONLY_UNASSIGNED = new ModelQuadFacing[] { ModelQuadFacing.UNASSIGNED };
    /** Kora: {@code -Dkora.engine.translucentFacings=false} keeps every translucent quad unassigned, as upstream does. */
    private static final boolean GROUP_TRANSLUCENT_BY_FACING = !"false".equals(System.getProperty("kora.engine.translucentFacings"));
    private final Reference2ReferenceOpenHashMap<TerrainRenderPass, BakedChunkModelBuilder> builders = new Reference2ReferenceOpenHashMap<>();

    private final RenderPassConfiguration<?> renderPassConfiguration;

    public RenderPassConfiguration<?> getRenderPassConfiguration() {
        return this.renderPassConfiguration;
    }

    private BuiltRenderSectionData renderData;
    private int sectionIndex;

    public ChunkBuildBuffers(RenderPassConfiguration<?> configuration) {
        this.renderPassConfiguration = configuration;
    }

    public void init(BuiltRenderSectionData renderData, int sectionIndex) {
        this.renderData = renderData;
        this.sectionIndex = sectionIndex;
        for (var builder : this.builders.values()) {
            builder.begin(renderData, sectionIndex);
        }
    }

    public BuiltRenderSectionData getSectionContextBundle() {
        return this.renderData;
    }

    public ChunkModelBuilder get(Material material) {
        return this.get(material.pass);
    }

    private ChunkModelBuilder createBuilder(TerrainRenderPass pass) {
        var vertexType = this.renderPassConfiguration.getVertexTypeForPass(pass);
        var builder = new BakedChunkModelBuilder(vertexType.createEncoder(), pass);
        Objects.requireNonNull(renderData, "Buffers have not been started");
        builder.begin(renderData, sectionIndex);
        this.builders.put(pass, builder);
        return builder;
    }

    public ChunkModelBuilder get(TerrainRenderPass pass) {
        var builder = this.builders.get(pass);
        return builder != null ? builder : createBuilder(pass);
    }

    public Set<TerrainRenderPass> getBuilderPasses() {
        return this.builders.keySet();
    }

    /**
     * Creates immutable baked chunk meshes from all non-empty scratch buffers. This is used after all blocks
     * have been rendered to pass the finished meshes over to the graphics card. This function can be called multiple
     * times to return multiple copies.
     */
    public BuiltSectionMeshParts createMesh(TerrainRenderPass pass, float camX, float camY, float camZ) {
        var builder = this.builders.get(pass);

        if (builder == null || builder.isEmpty()) {
            return null;
        }

        List<ByteBuffer> vertexBuffers = new ArrayList<>();
        var vertexRanges = new EnumMap<ModelQuadFacing, VertexRange>(ModelQuadFacing.class);

        int vertexCount = 0;

        ModelQuadFacing[] facingsToUpload = pass.isSorted() ? ONLY_UNASSIGNED : ModelQuadFacing.VALUES;
        SortState sortState = pass.isSorted() ? builder.getVertexBuffer(ModelQuadFacing.UNASSIGNED).getSortState() : null;

        if (pass.isSorted()) {
            var grouped = this.createFacingGroupedMesh(pass, builder.getVertexBuffer(ModelQuadFacing.UNASSIGNED), sortState);

            if (grouped != null) {
                return grouped;
            }
        }

        for (ModelQuadFacing facing : facingsToUpload) {
            var buffer = builder.getVertexBuffer(facing);

            if (buffer.isEmpty()) {
                continue;
            }

            vertexBuffers.add(buffer.slice());
            vertexRanges.put(facing, new VertexRange(vertexCount, buffer.count()));

            vertexCount += buffer.count();
        }

        if (vertexCount == 0) {
            return null;
        }

        var vertexType = renderPassConfiguration.getVertexTypeForPass(pass);
        var primitiveType = renderPassConfiguration.getPrimitiveTypeForPass(pass);

        int numPrimitives = vertexCount / primitiveType.getVerticesPerPrimitive();
        var mergedBuffer = new NativeBuffer(numPrimitives * vertexType.getLayout().bytesPerPrimitive(primitiveType));
        var mergedBufferBuilder = mergedBuffer.getDirectBuffer();

        for (var buffer : vertexBuffers) {
            mergedBufferBuilder.put(buffer);
        }

        mergedBufferBuilder.flip();

        NativeBuffer mergedIndexBuffer;

        if (pass.isSorted()) {
            // Generate the canonical index buffer
            mergedIndexBuffer = new NativeBuffer(primitiveType.getIndexBufferSize(numPrimitives));

            // Do the initial sort now
            primitiveType.generateSortedIndexBuffer(mergedIndexBuffer.getDirectBuffer(), numPrimitives, sortState, camX, camY, camZ);
        } else {
            mergedIndexBuffer = null;
        }

        // Uncompacted: the consumer needs the sorting level before it throws away the data behind it.
        return new BuiltSectionMeshParts(mergedBuffer, mergedIndexBuffer, sortState, vertexRanges);
    }

    /**
     * Kora: a sorted pass's quads grouped by facing, so the draw can leave out the facings that turn away from the camera
     * as it does for opaque geometry (BatchAssembler.fillSorted). Sodium leaves those out; the engine drew them all, and
     * the GPU shaded their vertices only to discard them: a water surface's downward copy, which shows only from below,
     * is half the translucent quads of a sea seen from above.
     * <p>
     * Only for sections whose quads need no camera-dependent order: any order ({@link SortState#NONE}), or one order
     * per facing ({@link SortState.Static#parallel()}: within each facing the order is kept, and the front-facing quads
     * of two opposite facings are on opposite sides of the camera, never on the same pixel). Quads whose normal isn't
     * along an axis stay unassigned, which is always drawn. Each facing's vertices are contiguous and its indices count
     * from its own first vertex, the layout the sorted pass's storage keeps per facing.
     *
     * @return the mesh, or null when the section needs its sorted order or has nothing to group
     */
    private BuiltSectionMeshParts createFacingGroupedMesh(TerrainRenderPass pass, ChunkMeshBufferBuilder buffer, SortState sortState) {
        if (!GROUP_TRANSLUCENT_BY_FACING || buffer.isEmpty()) {
            return null;
        }

        int[] order;

        if (sortState == SortState.NONE) {
            order = null;
        } else if (sortState instanceof SortState.Static staticState && staticState.parallel()) {
            order = staticState.order();
        } else {
            return null;
        }

        byte[] facings = buffer.getQuadFacings();
        var primitiveType = renderPassConfiguration.getPrimitiveTypeForPass(pass);
        int quadCount = buffer.count() / primitiveType.getVerticesPerPrimitive();

        if (facings == null || facings.length != quadCount || (order != null && order.length != quadCount)) {
            return null;
        }

        int[] counts = new int[ModelQuadFacing.COUNT];

        for (byte facing : facings) {
            counts[facing]++;
        }

        if (counts[ModelQuadFacing.UNASSIGNED.ordinal()] == quadCount) {
            return null;
        }

        int bytesPerQuad = renderPassConfiguration.getVertexTypeForPass(pass).getLayout().bytesPerPrimitive(primitiveType);
        int[] next = new int[ModelQuadFacing.COUNT];
        var vertexRanges = new EnumMap<ModelQuadFacing, VertexRange>(ModelQuadFacing.class);
        int quadStart = 0;

        for (int facing = 0; facing < ModelQuadFacing.COUNT; facing++) {
            next[facing] = quadStart;

            if (counts[facing] > 0) {
                vertexRanges.put(ModelQuadFacing.VALUES[facing], new VertexRange(quadStart * primitiveType.getVerticesPerPrimitive(),
                        counts[facing] * primitiveType.getVerticesPerPrimitive()));
            }

            quadStart += counts[facing];
        }

        var source = buffer.slice();
        var mergedBuffer = new NativeBuffer(quadCount * bytesPerQuad);
        var merged = mergedBuffer.getDirectBuffer();

        for (int i = 0; i < quadCount; i++) {
            int quad = order != null ? order[i] : i;
            int to = next[facings[quad]]++;
            merged.put(to * bytesPerQuad, source, quad * bytesPerQuad, bytesPerQuad);
        }

        var mergedIndexBuffer = new NativeBuffer(primitiveType.getIndexBufferSize(quadCount));
        primitiveType.generateGroupedIndexBuffer(mergedIndexBuffer.getDirectBuffer(), counts);

        return new BuiltSectionMeshParts(mergedBuffer, mergedIndexBuffer, sortState, vertexRanges);
    }

    public void destroy() {
        this.sectionIndex = 0;
        this.renderData = null;
        for (var builder : this.builders.values()) {
            builder.destroy();
        }
    }
}
