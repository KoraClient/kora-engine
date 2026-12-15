package org.embeddedt.embeddium.impl.model.light.smooth;

import org.embeddedt.embeddium.impl.common.util.MathUtil;
import org.embeddedt.embeddium.impl.model.light.DiffuseProvider;
import org.embeddedt.embeddium.impl.model.light.LightPipeline;
import org.embeddedt.embeddium.impl.model.light.data.LightDataAccess;
import org.embeddedt.embeddium.impl.model.light.data.QuadLightData;
import org.embeddedt.embeddium.impl.model.quad.ModelQuadView;
import org.embeddedt.embeddium.impl.model.quad.properties.ModelQuadFacing;
import org.embeddedt.embeddium.impl.model.quad.properties.ModelQuadFlags;
import org.embeddedt.embeddium.api.util.NormI8;
import org.embeddedt.embeddium.impl.util.KoraFlags;
import org.embeddedt.embeddium.impl.util.PositionUtil;

/**
 * A light pipeline which produces smooth interpolated lighting and ambient occlusion for model quads. This
 * implementation makes a number of improvements over vanilla's own "smooth lighting" option. In no particular order:
 *
 * - Corner blocks are now selected from the correct set of neighbors above block faces (fixes MC-148689 and MC-12558)
 * - Shading issues caused by anisotropy are fixed by re-orientating quads to a consistent ordering (fixes MC-138211)
 * - Blocks next to emissive blocks are too bright (MC-260989)
 * - Synchronization issues between the main render thread's light engine and chunk build worker threads are corrected
 *   by copying light data alongside block states, fixing a number of inconsistencies in baked chunks (no open issue)
 *
 * This implementation also includes a significant number of optimizations:
 *
 * - Computed light data for a given block face is cached and re-used again when multiple quads exist for a given
 *   facing, making complex block models less expensive to render
 * - The light data cache encodes as much information as possible into integer words to improve cache locality and
 *   to eliminate the multiple array lookups that would otherwise be needed, significantly speeding up this section
 * - Block faces aligned to the block grid use a fast-path for mapping corner light values to vertices without expensive
 *   interpolation or blending, speeding up most block renders
 * - Some critical code paths have been re-written to hit the JVM's happy path, allowing it to perform auto-vectorization
 *   of the blend functions
 * - Information about a given model quad is cached to enable the light pipeline to make certain assumptions and skip
 *   unnecessary computation
 */
public class SmoothLightPipeline implements LightPipeline {
    /**
     * The cache which light data will be accessed from.
     */
    private final LightDataAccess lightCache;

    /**
     * The cached face data for each side of a block, both inset and outset.
     */
    private final AoFaceData[] cachedFaceData = new AoFaceData[6 * 2];

    /**
     * The position at which the cached face data was taken at.
     */
    private long cachedPos = Long.MIN_VALUE;

    /**
     * A temporary array for storing the intermediary results of weight data for non-aligned face blending.
     */
    private final float[] weights = new float[4];

    /**
     * Whether or not to even attempt to shade quads using their normals rather than light face.
     */
    private final boolean useQuadNormalsForShading;

    /**
     * Used to retrieve the directional shading value for quads.
     */
    private final DiffuseProvider diffuseProvider;

    private float lastAo, lastBl, lastSl;

    public SmoothLightPipeline(LightDataAccess cache, DiffuseProvider diffuseProvider, boolean useQuadNormalsForShading) {
        this.lightCache = cache;

        for (int i = 0; i < this.cachedFaceData.length; i++) {
            this.cachedFaceData[i] = new AoFaceData();
        }

        this.useQuadNormalsForShading = useQuadNormalsForShading;
        this.diffuseProvider = diffuseProvider;
    }

    @Override
    public void calculate(ModelQuadView quad, int x, int y, int z, QuadLightData out, ModelQuadFacing cullFace, ModelQuadFacing lightFace,
                          boolean shade, boolean applyAoDepthBlending) {
        this.updateCachedData(PositionUtil.packBlock(x, y, z));

        int flags = quad.getFlags();

        final AoNeighborInfo neighborInfo = AoNeighborInfo.get(lightFace);

        // If the model quad is aligned to the block's face and covers it entirely, we can take a fast path and directly
        // map the corner values onto this quad's vertices. This covers most situations during rendering and provides
        // a modest speed-up.
        // To match vanilla behavior, also treat the face as aligned if it is parallel and the block state is a full cube
        if ((flags & ModelQuadFlags.IS_ALIGNED) != 0 || ((flags & ModelQuadFlags.IS_PARALLEL) != 0 && LightDataAccess.unpackFC(this.lightCache.get(x, y, z)))) {
            if ((flags & ModelQuadFlags.IS_PARTIAL) == 0) {
                this.applyAlignedFullFace(neighborInfo, x, y, z, lightFace, out);
            } else {
                this.applyAlignedPartialFace(neighborInfo, quad, x, y, z, lightFace, out);
            }
        } else {
            if ((flags & ModelQuadFlags.IS_VANILLA_SHADED) == 0 && quad.getNormalFace() == ModelQuadFacing.UNASSIGNED) {
                // Normal has multiple nonzero components
                if (KoraFlags.VANILLA_ROTATED) {
                    this.applyRotatedFace(neighborInfo, quad, x, y, z, lightFace, out);
                } else {
                    this.applyIrregularFace(quad, x, y, z, out, applyAoDepthBlending);
                }
            } else {
                // Normal has a single nonzero component
                this.applyNonParallelFace(neighborInfo, quad, x, y, z, lightFace, out, applyAoDepthBlending);
            }
        }

        if((flags & ModelQuadFlags.IS_VANILLA_SHADED) != 0 || !this.useQuadNormalsForShading) {
            this.applySidedBrightness(out, lightFace, shade);
        } else {
            this.applySidedBrightnessFromNormals(out, quad, shade);
        }
    }

    @Override
    public void reset() {
        this.cachedPos = Long.MIN_VALUE;
    }

    /**
     * Quickly calculates the light data for a full grid-aligned quad. This represents the most common case (outward
     * facing quads on a full-block model) and avoids interpolation between neighbors as each corner will only ever
     * have two contributing sides.
     * Flags: IS_ALIGNED, !IS_PARTIAL
     */
    private void applyAlignedFullFace(AoNeighborInfo neighborInfo, int x, int y, int z, ModelQuadFacing dir, QuadLightData out) {
        AoFaceData faceData = this.getCachedFaceData(x, y, z, dir, true);
        neighborInfo.mapCorners(faceData.lm, faceData.ao, out.lm, out.br);
    }

    /**
     * Calculates the light data for a grid-aligned quad that does not cover the entire block volume's face.
     * Flags: IS_ALIGNED, IS_PARTIAL
     */
    private void applyAlignedPartialFace(AoNeighborInfo neighborInfo, ModelQuadView quad, int x, int y, int z, ModelQuadFacing dir, QuadLightData out) {
        // Kora: weighted by the quad's own bounds, as vanilla's faceShape (KoraFlags.VANILLA_BOUNDS)
        boolean bounds = KoraFlags.VANILLA_BOUNDS;
        boolean partial = bounds && isVanillaPartial(quad, dir);

        for (int i = 0; i < 4; i++) {
            float[] weights = this.weights;

            if (bounds) {
                this.vanillaCornerWeights(neighborInfo, quad, dir, i, partial, weights);
            } else {
                // Clamp the vertex positions to the block's boundaries to prevent weird errors in lighting
                float cx = clamp(quad.getX(i));
                float cy = clamp(quad.getY(i));
                float cz = clamp(quad.getZ(i));

                neighborInfo.calculateCornerWeights(cx, cy, cz, weights);
            }

            this.applyAlignedPartialFaceVertex(x, y, z, dir, weights, true);
            out.br[i] = bounds ? clamp(lastAo) : lastAo;
            out.lm[i] = getLightMapCoord(lastSl, lastBl);
        }
    }

    /**
     * Flags: !IS_ALIGNED, !IS_PARALLEL
     */
    private void applyNonParallelFace(AoNeighborInfo neighborInfo, ModelQuadView quad, int x, int y, int z, ModelQuadFacing dir,
                                      QuadLightData out, boolean applyAoDepthBlending) {
        // Kora: weighted by the quad's own bounds, as vanilla's faceShape (KoraFlags.VANILLA_BOUNDS); which block's light
        // it takes still by the clamped depth below, which is vanilla's faceCubic for a quad flat along its direction
        boolean bounds = KoraFlags.VANILLA_BOUNDS && !applyAoDepthBlending;
        boolean partial = bounds && isVanillaPartial(quad, dir);

        for (int i = 0; i < 4; i++) {
            // Clamp the vertex positions to the block's boundaries to prevent weird errors in lighting
            float cx = clamp(quad.getX(i));
            float cy = clamp(quad.getY(i));
            float cz = clamp(quad.getZ(i));

            float[] weights = this.weights;

            if (bounds) {
                this.vanillaCornerWeights(neighborInfo, quad, dir, i, partial, weights);
            } else {
                neighborInfo.calculateCornerWeights(cx, cy, cz, weights);
            }

            float depth = neighborInfo.getDepth(cx, cy, cz);

            if (applyAoDepthBlending) {
                // Blend the occlusion factor between the blocks directly beside this face and the blocks above it
                // based on how inset the face is. This fixes a few issues with blocks such as farmland and paths.
                this.applyInsetPartialFaceVertex(x, y, z, dir, depth, 1.0f - depth, weights);
            } else {
                this.applyAlignedPartialFaceVertex(x, y, z, dir, weights, MathUtil.roughlyEqual(depth, 0.0F));
            }

            out.br[i] = bounds ? clamp(lastAo) : lastAo;
            out.lm[i] = getLightMapCoord(lastSl, lastBl);
        }
    }

    /**
     * Kora: the corner of a face's bounds at which vanilla's {@code ModelBlockRenderer} weights each vertex, by the
     * vertex's index (KoraFlags.VANILLA_CORNERS): FaceInfo's order, which its AdjacencyInfo's weights and its
     * AmbientVertexRemap follow. Four to a facing, in ModelQuadFacing's order; in each, 1 for the bounds' greatest x, 2
     * for their greatest y, 4 for their greatest z, their least otherwise.
     */
    private static final byte[] VANILLA_CORNERS = {
            7, 5, 1, 3, // POS_X (east)
            2, 6, 7, 3, // POS_Y (up)
            6, 4, 5, 7, // POS_Z (south)
            2, 0, 4, 6, // NEG_X (west)
            4, 0, 1, 5, // NEG_Y (down)
            3, 1, 0, 2, // NEG_Z (north)
    };

    // Kora: the quad's bounds, not clamped to the block (vanilla's faceShape), as isVanillaPartial last found them
    private float boundsMinX, boundsMinY, boundsMinZ, boundsMaxX, boundsMaxY, boundsMaxZ;

    /**
     * Kora: vanilla's {@code facePartial} ({@code ModelBlockRenderer.calculateShape}): whether the quad's bounds, not
     * clamped to the block, stop short of the block's edges on either axis across its direction. Keeps the bounds for
     * vanillaCornerWeights.
     */
    private boolean isVanillaPartial(ModelQuadView quad, ModelQuadFacing dir) {
        float minX = 32.0f, minY = 32.0f, minZ = 32.0f;
        float maxX = -32.0f, maxY = -32.0f, maxZ = -32.0f;

        for (int i = 0; i < 4; i++) {
            minX = Math.min(minX, quad.getX(i));
            minY = Math.min(minY, quad.getY(i));
            minZ = Math.min(minZ, quad.getZ(i));
            maxX = Math.max(maxX, quad.getX(i));
            maxY = Math.max(maxY, quad.getY(i));
            maxZ = Math.max(maxZ, quad.getZ(i));
        }

        this.boundsMinX = minX;
        this.boundsMinY = minY;
        this.boundsMinZ = minZ;
        this.boundsMaxX = maxX;
        this.boundsMaxY = maxY;
        this.boundsMaxZ = maxZ;

        return switch (dir) {
            case NEG_Y, POS_Y -> minX >= 1.0E-4F || minZ >= 1.0E-4F || maxX <= 0.9999F || maxZ <= 0.9999F;
            case NEG_Z, POS_Z -> minX >= 1.0E-4F || minY >= 1.0E-4F || maxX <= 0.9999F || maxY <= 0.9999F;
            case NEG_X, POS_X -> minY >= 1.0E-4F || minZ >= 1.0E-4F || maxY <= 0.9999F || maxZ <= 0.9999F;
            default -> true;
        };
    }

    /**
     * Kora: a vertex's corner weights as vanilla's {@code faceShape} gives them, the quad's bounds read by
     * isVanillaPartial first. On a partial face, the weights of the corner of its bounds that vanilla gives the vertex's
     * index (VANILLA_CORNERS), past the block's edges too (vanilla's weights there go below 0 or past 1, and the result is
     * clamped after); on a face that reaches every edge, that corner of the block's face, whose values vanilla maps onto
     * the vertex unweighted. A vertex lies elsewhere only on a rotated element's face, which FaceBakery doesn't wind: a
     * lectern board's sides, turned in their own plane, and its top on a lectern turned east, south or west.
     * {@code -Dkora.engine.vanillaCorners=false}: where the vertex lies, as window 8's build had it.
     */
    private void vanillaCornerWeights(AoNeighborInfo neighborInfo, ModelQuadView quad, ModelQuadFacing dir, int i, boolean partial, float[] weights) {
        float cx;
        float cy;
        float cz;

        if (KoraFlags.VANILLA_CORNERS && dir.isDirection()) {
            int corner = VANILLA_CORNERS[dir.ordinal() * 4 + i];

            if (partial) {
                cx = (corner & 1) != 0 ? this.boundsMaxX : this.boundsMinX;
                cy = (corner & 2) != 0 ? this.boundsMaxY : this.boundsMinY;
                cz = (corner & 4) != 0 ? this.boundsMaxZ : this.boundsMinZ;
            } else {
                cx = (corner & 1) != 0 ? 1.0f : 0.0f;
                cy = (corner & 2) != 0 ? 1.0f : 0.0f;
                cz = (corner & 4) != 0 ? 1.0f : 0.0f;
            }
        } else {
            cx = quad.getX(i);
            cy = quad.getY(i);
            cz = quad.getZ(i);

            if (!partial) {
                cx = Math.round(clamp(cx));
                cy = Math.round(clamp(cy));
                cz = Math.round(clamp(cz));
            }
        }

        neighborInfo.calculateCornerWeights(cx, cy, cz, weights);
    }

    private void applyInsetPartialFaceVertex(int x, int y, int z, ModelQuadFacing dir, float n1d, float n2d, float[] w) {
        // Avoid blending when the depth is close to one value or the other
        if (MathUtil.roughlyEqual(n1d, 0.0f)) {
            this.applyAlignedPartialFaceVertex(x, y, z, dir, w, true);
            return;
        } else if (MathUtil.roughlyEqual(n1d, 1.0f)) {
            this.applyAlignedPartialFaceVertex(x, y, z, dir, w, false);
            return;
        }

        AoFaceData n1 = this.getCachedFaceData(x, y, z, dir, false);
        if (!n1.hasUnpackedLightData()) {
            n1.unpackLightData();
        }

        AoFaceData n2 = this.getCachedFaceData(x, y, z, dir, true);
        if (!n2.hasUnpackedLightData()) {
            n2.unpackLightData();
        }

        // Blend between the direct neighbors and above based on the passed weights
        this.lastAo = (n1.getBlendedShade(w) * n1d) + (n2.getBlendedShade(w) * n2d);
        this.lastSl = (n1.getBlendedSkyLight(w) * n1d) + (n2.getBlendedSkyLight(w) * n2d);
        this.lastBl = (n1.getBlendedBlockLight(w) * n1d) + (n2.getBlendedBlockLight(w) * n2d);
    }

    /**
     * Kora: a quad whose normal lies along no axis (a rotated element's face: a lectern's top board) lit as vanilla's
     * {@code ModelBlockRenderer} lights it (KoraFlags.VANILLA_ROTATED): by its own direction, the axis nearest its normal
     * (vanilla's {@code BakedQuad.direction()}, the light face), from the block's own plane, since vanilla's
     * {@code faceCubic} needs the quad flat along that axis, which a rotated quad never is, and each vertex weighted at
     * the corner of the quad's bounds (not clamped to the block) that vanilla's {@code faceShape} gives its index
     * (vanillaCornerWeights; a face turned about an axis across its light face projects its corners onto those), the
     * result clamped as vanilla clamps it; a face whose bounds reach the block's edges (vanilla's {@code facePartial}
     * false) takes its corners' values as they are.
     * Upstream blended the occlusion of every axis its normal has a part of, a quarter of the result the brightest, which
     * lit the frozen shots' lecterns up to 9 levels brighter than vanilla's (window 7's A, docs/close/PHASE1.md 20).
     */
    private void applyRotatedFace(AoNeighborInfo neighborInfo, ModelQuadView quad, int x, int y, int z, ModelQuadFacing dir, QuadLightData out) {
        boolean partial = isVanillaPartial(quad, dir);

        for (int i = 0; i < 4; i++) {
            float[] weights = this.weights;
            this.vanillaCornerWeights(neighborInfo, quad, dir, i, partial, weights);
            this.applyAlignedPartialFaceVertex(x, y, z, dir, weights, false);

            out.br[i] = clamp(lastAo);
            out.lm[i] = getLightMapCoord(lastSl, lastBl);
        }
    }

    private static final float BLENDED_WEIGHT = 0.75f;
    private static final float MAX_WEIGHT = 1f - BLENDED_WEIGHT;

    private void applyIrregularFace(ModelQuadView quad, int x, int y, int z, QuadLightData out, boolean applyAoDepthBlending) {
        for (int i = 0; i < 4; i++) {
            // Clamp the vertex positions to the block's boundaries to prevent weird errors in lighting
            float cx = clamp(quad.getX(i));
            float cy = clamp(quad.getY(i));
            float cz = clamp(quad.getZ(i));

            int normal = quad.getForgeNormal(i);
            if (normal == 0) {
                normal = quad.getComputedFaceNormal();
            }

            float weightedAo = 0, weightedBl = 0, weightedSl = 0;
            float maxAo = 0, maxBl = 0, maxSl = 0;

            // Compute the values that each axis would contribute, then combine them
            for (int axis = 0; axis < 3; axis++) {
                // Unpack the desired normal component
                float projectedNormal = NormI8.unpackX(normal >> (axis * 8));

                // Skip any components that are zero (they will never contribute anything)
                if (projectedNormal == 0) {
                    continue;
                }

                var dir = ModelQuadFacing.AXES[axis].getFacing(projectedNormal > 0);

                var neighborInfo = AoNeighborInfo.get(dir);

                float[] weights = this.weights;
                neighborInfo.calculateCornerWeights(cx, cy, cz, weights);

                float depth = neighborInfo.getDepth(cx, cy, cz);

                if (applyAoDepthBlending) {
                    // Blend the occlusion factor between the blocks directly beside this face and the blocks above it
                    // based on how inset the face is. This fixes a few issues with blocks such as farmland and paths.
                    this.applyInsetPartialFaceVertex(x, y, z, dir, depth, 1.0f - depth, weights);
                } else {
                    // Use inset data as soon as the face is even partially inset
                    this.applyAlignedPartialFaceVertex(x, y, z, dir, weights, MathUtil.roughlyEqual(depth, 0.0F));
                }

                float ao = this.lastAo, sl = this.lastSl, bl = this.lastBl;

                float combineWeight = projectedNormal * projectedNormal;

                weightedAo += ao * combineWeight;
                weightedBl += bl * combineWeight;
                weightedSl += sl * combineWeight;

                maxAo = Math.max(ao, maxAo);
                maxSl = Math.max(sl, maxSl);
                maxBl = Math.max(bl, maxBl);
            }

            out.br[i] = clamp(weightedAo * BLENDED_WEIGHT + maxAo * MAX_WEIGHT);
            out.lm[i] = getLightMapCoord(weightedSl * BLENDED_WEIGHT + maxSl * MAX_WEIGHT, weightedBl * BLENDED_WEIGHT + maxBl * MAX_WEIGHT);
        }
    }

    private void applyAlignedPartialFaceVertex(int x, int y, int z, ModelQuadFacing dir, float[] w, boolean offset) {
        AoFaceData faceData = this.getCachedFaceData(x, y, z, dir, offset);

        if (!faceData.hasUnpackedLightData()) {
            faceData.unpackLightData();
        }

        this.lastSl = faceData.getBlendedSkyLight(w);
        this.lastBl = faceData.getBlendedBlockLight(w);
        this.lastAo = faceData.getBlendedShade(w);
    }

    private void applySidedBrightness(QuadLightData out, ModelQuadFacing face, boolean shade) {
        float brightness = this.diffuseProvider.getDiffuse(face, shade);
        float[] br = out.br;

        for (int i = 0; i < br.length; i++) {
            br[i] *= brightness;
        }
    }

    private void applySidedBrightnessFromNormals(QuadLightData out, ModelQuadView quad, boolean shade) {
        // TODO: consider calculating for vertex if mods actually change normals per-vertex
        int normal = quad.getModFaceNormal();
        float brightness = this.diffuseProvider.getDiffuse(NormI8.unpackX(normal), NormI8.unpackY(normal), NormI8.unpackZ(normal), shade);
        float[] br = out.br;

        for (int i = 0; i < br.length; i++) {
            br[i] *= brightness;
        }
    }

    /**
     * Returns the cached data for a given facing or calculates it if it hasn't been cached.
     */
    private AoFaceData getCachedFaceData(int x, int y, int z, ModelQuadFacing face, boolean offset) {
        AoFaceData data = this.cachedFaceData[offset ? face.ordinal() : face.ordinal() + 6];

        if (!data.hasLightData()) {
            data.initLightData(this.lightCache, x, y, z, face, offset);
        }

        return data;
    }

    private void updateCachedData(long key) {
        if (this.cachedPos != key) {
            for (AoFaceData data : this.cachedFaceData) {
                data.reset();
            }

            this.cachedPos = key;
        }
    }

    /**
     * Clamps the given float to the range [0.0, 1.0].
     */
    private static float clamp(float v) {
        if (v < 0.0f) {
            return 0.0f;
        } else if (v > 1.0f) {
            return 1.0f;
        }

        return v;
    }

    /**
     * Returns a texture coordinate on the light map texture for the given block and sky light values.
     */
    private static int getLightMapCoord(float sl, float bl) {
        return (((int) sl & 0xFF) << 16) | ((int) bl & 0xFF);
    }

}