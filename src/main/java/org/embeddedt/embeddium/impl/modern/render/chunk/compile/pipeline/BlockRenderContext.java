package org.embeddedt.embeddium.impl.modern.render.chunk.compile.pipeline;

import com.mojang.blaze3d.vertex.PoseStack;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;
import org.embeddedt.embeddium.api.world.EmbeddiumBlockAndTintGetter;
import org.embeddedt.embeddium.impl.asm.ProxyClassGenerator;
import org.embeddedt.embeddium.impl.util.WorldUtil;
import org.embeddedt.embeddium.impl.world.WorldSlice;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Holds the context for the current block being rendered in a chunk section. This container is reused rather than
 * being freshly constructed for each block to avoid allocations.
 */
@Accessors(fluent = true)
public class BlockRenderContext {
    private static final ProxyClassGenerator<WorldSlice, EmbeddiumBlockAndTintGetter> WORLD_SLICE_LOCAL_GENERATOR = new ProxyClassGenerator<>(WorldSlice.class, "WorldSliceLocal", EmbeddiumBlockAndTintGetter.class);

    private final EmbeddiumBlockAndTintGetter localSlice;

    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

    private final Vector3f origin = new Vector3f();

    private PoseStack stack;

    private BlockState state;

    /**
     * The model used for this block.
     */
    @Getter
    @Setter
    private net.minecraft.client.renderer.block.dispatch.BlockStateModelPart model;

    private long seed;


    @Getter
    @Setter
    private RenderType renderLayer;

    private int lightValue = -1;

    @Getter
    private final net.minecraft.util.RandomSource random = new net.minecraft.world.level.levelgen.SingleThreadedRandomSource(42L);

    /**
     * Increments each time the block being rendered changes; used to efficiently avoid re-retrieving data
     * in lower-level constructs (e.g. vertex encoder).
     */
    @Getter
    private int updateVersion;

    @Getter
    private GeometryCategory category = GeometryCategory.BLOCK;

    public BlockRenderContext(WorldSlice world) {
        this.localSlice = WORLD_SLICE_LOCAL_GENERATOR.generateWrapper(world);
    }

    public void update(GeometryCategory category, BlockPos pos, BlockPos origin, BlockState state,
                       long seed) {
        this.category = category;
        this.pos.set(pos);
        this.origin.set(origin.getX(), origin.getY(), origin.getZ());

        this.state = state;

        this.seed = seed;

        this.random.setSeed(seed);

        this.lightValue = -1;

        this.updateVersion++;
    }

    /**
     * @return The position (in world space) of the block being rendered
     */
    public BlockPos pos() {
        return this.pos;
    }

    /**
     * @return The world which the block is being rendered from. Guaranteed to be a new object for each subchunk.
     */
    public EmbeddiumBlockAndTintGetter localSlice() {
        return this.localSlice;
    }

    /**
     * @return The state of the block being rendered
     */
    public BlockState state() {
        return this.state;
    }

    /**
     * @return A PoseStack for custom renderers
     */
    public PoseStack stack() {
        if (this.stack == null) {
            this.stack = new PoseStack();
        }
        return this.stack;
    }

    /**
     * @return The origin of the block within the model
     */
    public Vector3fc origin() {
        return this.origin;
    }

    /**
     * @return The PRNG seed for rendering this block
     */
    public long seed() {
        return this.seed;
    }



    /**
     * @return The light emission of the current block
     */
    public int lightEmission() {
        if (this.lightValue == -1) {
            this.lightValue = WorldUtil.getLightEmission(this.state, this.localSlice, this.pos);
        }
        return this.lightValue;
    }

    @Override
    public String toString() {
        return "BlockRenderContext{state=" + this.state + ",pos=" + this.pos + "}";
    }
}
