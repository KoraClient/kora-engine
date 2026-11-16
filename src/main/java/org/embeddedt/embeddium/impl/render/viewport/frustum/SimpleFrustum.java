package org.embeddedt.embeddium.impl.render.viewport.frustum;

import org.joml.FrustumIntersection;

public final class SimpleFrustum implements Frustum {
    // Kora: refillable (set), for the viewports FrustumMixin hands out in turn.
    private FrustumIntersection frustum;

    public SimpleFrustum(FrustumIntersection frustumIntersection) {
        this.frustum = frustumIntersection;
    }

    public SimpleFrustum set(FrustumIntersection frustumIntersection) {
        this.frustum = frustumIntersection;
        return this;
    }

    @Override
    public boolean testAab(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        return this.frustum.testAab(minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override
    public int intersectAab(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        return switch (this.frustum.intersectAab(minX, minY, minZ, maxX, maxY, maxZ)) {
            case FrustumIntersection.INSIDE -> Frustum.FULLY_INSIDE;
            case FrustumIntersection.INTERSECT -> Frustum.PARTIALLY_INSIDE;
            default -> Frustum.OUTSIDE;
        };
    }
}
