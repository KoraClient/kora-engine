package org.embeddedt.embeddium.impl.render.chunk.occlusion;

/**
 * KORA: an entity or block entity that the occlusion culling can find hidden (EntityOcclusion): the stamp of the search
 * that found it hidden, and for entities the box (whole blocks) that search tested, which the entity must still lie in
 * for the verdict to hold. Implemented by mixins on Entity and BlockEntity.
 */
public interface OcclusionStamped {
    int kora$occlusionStamp();

    /** Whether the box from (x0, y0, z0) to (x1, y1, z1), in blocks, lies inside the box the hiding search tested. */
    boolean kora$insideOccludedBox(double x0, double y0, double z0, double x1, double y1, double z1);

    void kora$setOccluded(int stamp, int x0, int y0, int z0, int x1, int y1, int z1);
}
