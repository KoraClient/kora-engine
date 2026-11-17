package org.embeddedt.embeddium.impl.model.color;

import org.embeddedt.embeddium.api.world.EmbeddiumBlockAndTintGetter;
import org.embeddedt.embeddium.impl.model.quad.ModelQuadView;
import org.embeddedt.embeddium.api.util.ColorARGB;
import net.minecraft.core.BlockPos;

import java.util.Arrays;

public abstract class BlendedColorProvider<T> implements ColorProvider<T> {
    /** Kora: kept for callers; colors are per block whatever the Biome Blend radius (see getColors). */
    public static void checkBlendingEnabled() {
    }

    /**
     * Kora: one color per block, as vanilla tints a block's every face with the color at its position (the average over
     * the Biome Blend radius, BiomeColorCache). Upstream interpolated the neighbours' colors at each vertex, which drew
     * smooth gradients across biome borders where vanilla draws a step at each block.
     */
    @Override
    public void getColors(EmbeddiumBlockAndTintGetter view, BlockPos pos, T state, ModelQuadView quad, int[] output) {
        Arrays.fill(output, ColorARGB.toABGR(this.getColor(view, pos)));
    }

    protected abstract int getColor(EmbeddiumBlockAndTintGetter world, BlockPos pos);
}
