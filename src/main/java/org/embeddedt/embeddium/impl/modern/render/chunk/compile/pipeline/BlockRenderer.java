package org.embeddedt.embeddium.impl.modern.render.chunk.compile.pipeline;

import org.embeddedt.embeddium.api.render.texture.SpriteUtil;
import org.embeddedt.embeddium.impl.Celeritas;
import org.embeddedt.embeddium.impl.model.color.ColorProvider;
import org.embeddedt.embeddium.impl.model.color.ColorProviderRegistry;
import org.embeddedt.embeddium.impl.model.light.LightMode;
import org.embeddedt.embeddium.impl.model.light.LightPipeline;
import org.embeddedt.embeddium.impl.model.light.LightPipelineProvider;
import org.embeddedt.embeddium.impl.model.light.data.QuadLightData;
import org.embeddedt.embeddium.impl.model.quad.BakedQuadView;
import org.embeddedt.embeddium.impl.model.quad.properties.ModelQuadFacing;
import org.embeddedt.embeddium.impl.model.quad.properties.ModelQuadOrientation;
import org.embeddedt.embeddium.impl.modern.render.chunk.ContextAwareChunkVertexEncoder;
import org.embeddedt.embeddium.impl.modern.render.chunk.MojangVertexConsumer;
import org.embeddedt.embeddium.impl.modern.util.ModernQuadFacing;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildBuffers;
import org.embeddedt.embeddium.impl.render.chunk.compile.buffers.ChunkModelBuilder;
import org.embeddedt.embeddium.impl.render.chunk.compile.pipeline.BakedQuadGroupAnalyzer;
import org.embeddedt.embeddium.impl.render.chunk.data.MinecraftBuiltRenderSectionData;
import org.embeddedt.embeddium.impl.render.chunk.terrain.material.Material;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkVertexEncoder;
import org.embeddedt.embeddium.impl.util.DirectionUtil;
import org.embeddedt.embeddium.impl.util.KoraFlags;
import org.embeddedt.embeddium.impl.util.ModelQuadUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.embeddedt.embeddium.impl.render.chunk.ChunkColorWriter;
import org.embeddedt.embeddium.impl.render.frapi.FRAPIModelUtils;
import org.embeddedt.embeddium.impl.render.frapi.FRAPIRenderHandler;
import org.embeddedt.embeddium.impl.render.frapi.IndigoBlockRenderContext;
import org.jetbrains.annotations.Nullable;

import java.util.*;

import static org.embeddedt.embeddium.impl.render.chunk.compile.pipeline.BakedQuadGroupAnalyzer.*;

/**
 * The Embeddium equivalent to vanilla's ModelBlockRenderer. This is the primary component of the chunk meshing logic;
 * it is responsible for accepting {@link BlockRenderContext} and generating the appropriate geometry.
 * <p>
 * This class does not need to be thread-safe, as a separate instance is allocated per meshing thread.
 */
public class BlockRenderer {
    private final BlockRendererConfig config;
    private final BlockOcclusionCache occlusionCache;

    private final QuadLightData quadLightData = new QuadLightData();

    private final ChunkVertexEncoder.Vertex[] vertices = ChunkVertexEncoder.Vertex.uninitializedQuad();

    private final boolean useAmbientOcclusion;

    private final int[] quadColors = new int[4];


    private final FRAPIRenderHandler fabricModelRenderingHandler;

    private final ChunkColorWriter colorEncoder;

    private final boolean isRenderPassOptEnabled;
    private final MojangVertexConsumer vertexConsumer = new MojangVertexConsumer();
    private final BakedQuadGroupAnalyzer analyzer = new BakedQuadGroupAnalyzer();

    private final ArrayList<ContextAwareChunkVertexEncoder> usedContextEncoders = new ArrayList<>(4);

    private Material defaultMaterial;

    public record BlockRendererConfig(ColorProviderRegistry colorProviderRegistry, LightPipelineProvider lighters
    ) {}

    public BlockRenderer(BlockRendererConfig config) {
        this.config = config;

        this.occlusionCache = new BlockOcclusionCache();
        this.useAmbientOcclusion = Minecraft.useAmbientOcclusion();
        this.fabricModelRenderingHandler = FRAPIRenderHandler.INDIGO_PRESENT ? new IndigoBlockRenderContext(config.lighters.getLightData()) : null;
        this.isRenderPassOptEnabled = Celeritas.options().performance.useRenderPassOptimization;

        // Kora: vanilla's color arithmetic to the bit by default (KoraFlags.VANILLA_COLOR, docs/close/PHASE1.md 13).
        this.colorEncoder = KoraFlags.VANILLA_COLOR ? ChunkColorWriter.VANILLA : ChunkColorWriter.EMBEDDIUM;
    }

    /**
     * Renders all geometry for a block into the given chunk build buffers.
     * @param ctx the context for the current block being rendered
     * @param buffers the buffer to output geometry to
     */
    public void renderModel(BlockRenderContext ctx, ChunkBuildBuffers buffers) {
        // Kora: no reorienting (upstream's fix for MC-138211): vanilla splits every quad along the same diagonal, and
        // smooth lighting shows which one.
        int defaultQuadRenderingFlags = USE_ALL_THINGS & ~USE_REORIENTING;

        if (!isRenderPassOptEnabled) {
            defaultQuadRenderingFlags &= ~USE_RENDER_PASS_OPTIMIZATION;
        }

        var config = this.config;

        var blockRenderType = ctx.renderLayer();
        this.defaultMaterial = buffers.getRenderPassConfiguration().getMaterialForRenderType(blockRenderType);

        this.analyzer.setDefaultRenderingFlags(defaultQuadRenderingFlags);

        ColorProvider<BlockState> colorizer = config.colorProviderRegistry.getColorProvider(ctx.state().getBlock());

        LightMode mode = this.getLightingMode(ctx);
        LightPipeline lighter = config.lighters.getLighter(mode);
        Vec3 renderOffset;

        renderOffset = ctx.state().getOffset(ctx.pos());

        for (Direction face : DirectionUtil.ALL_DIRECTIONS) {
            List<BakedQuad> quads = this.getGeometry(ctx, face);

            if (!quads.isEmpty() && this.isFaceVisible(ctx, face)) {
                int flags = this.analyzer.getFlagsForRendering(ModernQuadFacing.fromDirection(face), BakedQuadView.ofList(quads));
                this.renderQuadList(ctx, lighter, colorizer, renderOffset, buffers, quads, face, flags);
            }
        }

        List<BakedQuad> all = this.getGeometry(ctx, null);

        if (!all.isEmpty()) {
            int flags = this.analyzer.getFlagsForRendering(ModelQuadFacing.UNASSIGNED, BakedQuadView.ofList(all));
            this.renderQuadList(ctx, lighter, colorizer, renderOffset, buffers, all, null, flags);
        }

        usedContextEncoders.forEach(ContextAwareChunkVertexEncoder::finishRenderingBlock);
        usedContextEncoders.clear();
    }

    /**
     * Kora: whether a block's model needs the Fabric Rendering API (Indigo's pipeline) rather than Celeritas's own
     * path over its parts' quads. On 1.21.11 the API's entry point is the block's whole model (emitQuads), so the
     * meshing task asks this once per block, with the parts the model chose.
     */
    public boolean needsFabricRenderer(BlockStateModel model, List<BlockModelPart> parts) {
        return this.fabricModelRenderingHandler != null && !FRAPIModelUtils.isVanillaModel(model, parts);
    }

    /** Kora: the block's model through the Fabric Rendering API, into this section's buffers. */
    public void renderFabricModel(BlockRenderContext ctx, BlockStateModel model, ChunkBuildBuffers buffers) {
        this.fabricModelRenderingHandler.reset();
        this.fabricModelRenderingHandler.renderEmbeddium(ctx, model, buffers);
    }

    private List<BakedQuad> getGeometry(BlockRenderContext ctx, Direction face) {
        return ctx.model().getQuads(face);
    }

    private boolean isFaceVisible(BlockRenderContext ctx, Direction face) {
        return this.occlusionCache.shouldDrawSide(ctx.state(), ctx.localSlice(), ctx.pos(), face);
    }

    private void renderQuadList(BlockRenderContext ctx, LightPipeline lighter, ColorProvider<BlockState> colorizer, Vec3 offset,
                                ChunkBuildBuffers buffers, List<BakedQuad> quads, Direction cullFace, int flags) {
        var renderPassConfig = buffers.getRenderPassConfiguration();

        boolean reorient = (flags & USE_REORIENTING) != 0;

        var material = this.defaultMaterial;
        var usedContextEncoders = this.usedContextEncoders;

        // This is a very hot allocation, iterate over it manually
        // noinspection ForLoopReplaceableByForEach
        for (int i = 0, quadsSize = quads.size(); i < quadsSize; i++) {
            BakedQuadView quad = BakedQuadView.of(quads.get(i));

            final var lightData = this.getVertexLight(ctx, quad.hasAmbientOcclusion() ? lighter : config.lighters.getLighter(LightMode.FLAT), cullFace, quad);
            final var vertexColors = this.getVertexColors(ctx, colorizer, quad);

            var quadMaterial = BakedQuadGroupAnalyzer.chooseOptimalMaterial(flags, material, renderPassConfig, quad);
            ChunkModelBuilder builder = buffers.get(quadMaterial);

            if (builder.getEncoder() instanceof ContextAwareChunkVertexEncoder encoder) {
                if (!usedContextEncoders.contains(encoder)) {
                    usedContextEncoders.add(encoder);
                }
                encoder.prepareToRenderBlockFace(ctx, cullFace, quad);
            }

            this.writeGeometry(ctx, builder, offset, quadMaterial, quad, vertexColors, lightData, reorient);

            TextureAtlasSprite sprite = (TextureAtlasSprite)quad.celeritas$getSprite();

            if (SpriteUtil.hasAnimation(sprite) && builder.getSectionContextBundle() instanceof MinecraftBuiltRenderSectionData<?,?> mcData) {
                //noinspection unchecked
                ((Collection<TextureAtlasSprite>)mcData.animatedSprites).add(sprite);
            }
        }

        if (colorizer != null) {
            colorizer.reset();
        }
    }

    private QuadLightData getVertexLight(BlockRenderContext ctx, LightPipeline lighter, Direction cullFace, BakedQuadView quad) {
        QuadLightData light = this.quadLightData;
        var pos = ctx.pos();
        lighter.calculate(quad, pos.getX(), pos.getY(), pos.getZ(), light, ModernQuadFacing.fromDirectionOrUnassigned(cullFace), quad.getLightFace(), quad.hasShade(), false);

        return light;
    }

    private int[] getVertexColors(BlockRenderContext ctx, ColorProvider<BlockState> colorProvider, BakedQuadView quad) {
        final int[] vertexColors = this.quadColors;

        if (colorProvider != null && quad.hasColor()) {
            colorProvider.getColors(ctx.localSlice(), ctx.pos(), ctx.state(), quad, vertexColors);
            // Force full alpha on all colors
            for(int i = 0; i < vertexColors.length; i++) {
                vertexColors[i] |= 0xFF000000;
            }
        } else {
            Arrays.fill(vertexColors, 0xFFFFFFFF);
        }

        return vertexColors;
    }

    private void writeGeometry(BlockRenderContext ctx,
                               ChunkModelBuilder builder,
                               Vec3 offset,
                               Material material,
                               BakedQuadView quad,
                               int[] colors,
                               QuadLightData light,
                               boolean reorient)
    {
        ModelQuadOrientation orientation = reorient ? ModelQuadOrientation.orientByBrightness(light.br, light.lm) : ModelQuadOrientation.NORMAL;
        var vertices = this.vertices;

        ModelQuadFacing normalFace = quad.getNormalFace();

        int vanillaNormal = DirectionUtil.PACKED_NORMALS[quad.getLightFace().ordinal()];
        int trueNormal = quad.getComputedFaceNormal();

        for (int dstIndex = 0; dstIndex < 4; dstIndex++) {
            int srcIndex = orientation.getVertexIndex(dstIndex);

            var out = vertices[dstIndex];
            out.x = ctx.origin().x() + quad.getX(srcIndex) + (float) offset.x();
            out.y = ctx.origin().y() + quad.getY(srcIndex) + (float) offset.y();
            out.z = ctx.origin().z() + quad.getZ(srcIndex) + (float) offset.z();

            out.color = colorEncoder.writeColor(ModelQuadUtil.mixARGBColors(colors[srcIndex], quad.getColor(srcIndex)), light.br[srcIndex]);

            out.u = quad.getTexU(srcIndex);
            out.v = quad.getTexV(srcIndex);

            out.light = ModelQuadUtil.mergeBakedLight(quad.getLight(srcIndex), quad.getVanillaLightEmission(), light.lm[srcIndex]);

            out.vanillaNormal = vanillaNormal;
            out.trueNormal = trueNormal;
        }

        var vertexBuffer = builder.getVertexBuffer(normalFace);
        vertexBuffer.push(vertices, material);
    }

    /**
     * Kora: vanilla 1.21.11's rule (ModelBlockRenderer.tesselateBlock): smooth lighting when the option is on, the
     * block emits no light and the block's first model part asks for ambient occlusion. Upstream's 1.21.11 code also
     * asked Forge's per-model light-emission override (EmbeddiumBakedModelExtension), which Fabric doesn't have.
     */
    private LightMode getLightingMode(BlockRenderContext ctx) {
        if (this.useAmbientOcclusion && ctx.blockUsesAO() && ctx.lightEmission() == 0) {
            return LightMode.SMOOTH;
        } else {
            return LightMode.FLAT;
        }
    }
}
