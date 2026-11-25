package org.embeddedt.embeddium.impl.mixin.features.render.entity.cull;

import net.minecraft.world.level.block.entity.BlockEntity;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.OcclusionStamped;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * KORA: a block entity's occlusion verdict (EntityOcclusion): the stamp of the search that found it hidden, and of the
 * last search that tested it (EntityOcclusion#RETEST). A block entity doesn't move, so the box its search tested (its
 * block and one around it) always holds it. Written and read on the render thread only.
 */
@Mixin(BlockEntity.class)
public abstract class BlockEntityOcclusionStampMixin implements OcclusionStamped {
    @Unique
    private int kora$stamp;
    @Unique
    private int kora$tested;

    @Override
    public int kora$testedStamp() {
        return this.kora$tested;
    }

    @Override
    public void kora$setTested(int stamp) {
        this.kora$tested = stamp;
    }

    @Override
    public int kora$occlusionStamp() {
        return this.kora$stamp;
    }

    @Override
    public boolean kora$insideOccludedBox(double x0, double y0, double z0, double x1, double y1, double z1) {
        return true;
    }

    @Override
    public void kora$setOccluded(int stamp, int x0, int y0, int z0, int x1, int y1, int z1) {
        this.kora$stamp = stamp;
    }
}
