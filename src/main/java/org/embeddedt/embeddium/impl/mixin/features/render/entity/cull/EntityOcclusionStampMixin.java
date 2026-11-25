package org.embeddedt.embeddium.impl.mixin.features.render.entity.cull;

import net.minecraft.world.entity.Entity;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.OcclusionStamped;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * KORA: an entity's occlusion verdict (EntityOcclusion): the stamp of the search that found it hidden and the box, in
 * whole blocks, that search tested, and the stamp of the last search that tested it (EntityOcclusion#RETEST). Written and
 * read on the render thread only. Eight ints per entity, no initializers.
 */
@Mixin(Entity.class)
public abstract class EntityOcclusionStampMixin implements OcclusionStamped {
    @Unique
    private int kora$stamp;
    @Unique
    private int kora$x0, kora$y0, kora$z0, kora$x1, kora$y1, kora$z1;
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
        return x0 >= this.kora$x0 && y0 >= this.kora$y0 && z0 >= this.kora$z0
                && x1 <= this.kora$x1 && y1 <= this.kora$y1 && z1 <= this.kora$z1;
    }

    @Override
    public void kora$setOccluded(int stamp, int x0, int y0, int z0, int x1, int y1, int z1) {
        this.kora$stamp = stamp;
        this.kora$x0 = x0;
        this.kora$y0 = y0;
        this.kora$z0 = z0;
        this.kora$x1 = x1;
        this.kora$y1 = y1;
        this.kora$z1 = z1;
    }
}
