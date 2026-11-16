package org.embeddedt.embeddium.impl.model.light.smooth;

import org.embeddedt.embeddium.impl.model.light.data.LightDataAccess;
import org.embeddedt.embeddium.impl.model.quad.properties.ModelQuadFacing;

import static org.embeddedt.embeddium.impl.model.light.data.LightDataAccess.*;

class AoFaceData {
    public final int[] lm = new int[4];

    public final float[] ao = new float[4];
    public final float[] bl = new float[4];
    public final float[] sl = new float[4];

    private int flags;

    /**
     * Kora: vanilla 1.21.11's {@code ModelBlockRenderer.AmbientOcclusionRenderStorage.calculate}, sample for sample
     * (decision 2: vanilla's look), in place of upstream's corrected sampling, whose fixes (MC-148689, MC-12558, emissive
     * corners blended last, dark corners raised to the darkest lit one) change the look. {@code offset} is vanilla's
     * {@code faceCubic}: the corners come from the plane in front of the face, otherwise from the block's own plane.
     * The corner order of {@link AoNeighborInfo} is vanilla's {@code AdjacencyInfo}'s, face for face.
     */
    public void initLightData(LightDataAccess cache, int x, int y, int z, ModelQuadFacing direction, boolean offset) {
        final int adjX;
        final int adjY;
        final int adjZ;

        if (offset) {
            adjX = x + direction.getStepX();
            adjY = y + direction.getStepY();
            adjZ = z + direction.getStepZ();
        } else {
            adjX = x;
            adjY = y;
            adjZ = z;
        }

        final int adjWord = cache.get(adjX, adjY, adjZ);

        // The centre's light: the block in front of a cubic face; otherwise the block itself, or the block in front of
        // the face when that one isn't a solid render. Emissive blocks count as full bright, as getLightColor gives.
        final int calm;

        if (offset) {
            calm = getEmissiveLightmap(adjWord);
        } else {
            final int frontWord = cache.get(x, y, z, direction);
            calm = unpackFO(frontWord) ? getEmissiveLightmap(adjWord) : getEmissiveLightmap(frontWord);
        }

        // The centre's shade: the plane's own block.
        final float caao = unpackAO(adjWord);

        ModelQuadFacing[] faces = AoNeighborInfo.get(direction).faces;

        final int e0 = cache.get(adjX, adjY, adjZ, faces[0]);
        final int e0lm = getEmissiveLightmap(e0);
        final float e0ao = unpackAO(e0);

        final int e1 = cache.get(adjX, adjY, adjZ, faces[1]);
        final int e1lm = getEmissiveLightmap(e1);
        final float e1ao = unpackAO(e1);

        final int e2 = cache.get(adjX, adjY, adjZ, faces[2]);
        final int e2lm = getEmissiveLightmap(e2);
        final float e2ao = unpackAO(e2);

        final int e3 = cache.get(adjX, adjY, adjZ, faces[3]);
        final int e3lm = getEmissiveLightmap(e3);
        final float e3ao = unpackAO(e3);

        // Vanilla reaches a diagonal corner when the block one step out from a side (in front of the face) lets light
        // through: not view-blocking, or blocking no light. Upstream tested the side blocks themselves.
        final boolean t0 = !unpackOP(cache.get(adjX, adjY, adjZ, faces[0], direction));
        final boolean t1 = !unpackOP(cache.get(adjX, adjY, adjZ, faces[1], direction));
        final boolean t2 = !unpackOP(cache.get(adjX, adjY, adjZ, faces[2], direction));
        final boolean t3 = !unpackOP(cache.get(adjX, adjY, adjZ, faces[3], direction));

        // A diagonal corner neither side reaches takes the first side's values, for all four corners, as vanilla does.
        final int c0lm;
        final float c0ao;

        if (!t2 && !t0) {
            c0lm = e0lm;
            c0ao = e0ao;
        } else {
            int d0 = cache.get(adjX, adjY, adjZ, faces[0], faces[2]);
            c0lm = getEmissiveLightmap(d0);
            c0ao = unpackAO(d0);
        }

        final int c1lm;
        final float c1ao;

        if (!t3 && !t0) {
            c1lm = e0lm;
            c1ao = e0ao;
        } else {
            int d1 = cache.get(adjX, adjY, adjZ, faces[0], faces[3]);
            c1lm = getEmissiveLightmap(d1);
            c1ao = unpackAO(d1);
        }

        final int c2lm;
        final float c2ao;

        if (!t2 && !t1) {
            c2lm = e0lm;
            c2ao = e0ao;
        } else {
            int d2 = cache.get(adjX, adjY, adjZ, faces[1], faces[2]);
            c2lm = getEmissiveLightmap(d2);
            c2ao = unpackAO(d2);
        }

        final int c3lm;
        final float c3ao;

        if (!t3 && !t1) {
            c3lm = e0lm;
            c3ao = e0ao;
        } else {
            int d3 = cache.get(adjX, adjY, adjZ, faces[1], faces[3]);
            c3lm = getEmissiveLightmap(d3);
            c3ao = unpackAO(d3);
        }

        float[] ao = this.ao;
        ao[0] = (e3ao + e0ao + c1ao + caao) * 0.25f;
        ao[1] = (e2ao + e0ao + c0ao + caao) * 0.25f;
        ao[2] = (e2ao + e1ao + c2ao + caao) * 0.25f;
        ao[3] = (e3ao + e1ao + c3ao + caao) * 0.25f;

        int[] cb = this.lm;
        cb[0] = blend(e3lm, e0lm, c1lm, calm);
        cb[1] = blend(e2lm, e0lm, c0lm, calm);
        cb[2] = blend(e2lm, e1lm, c2lm, calm);
        cb[3] = blend(e3lm, e1lm, c3lm, calm);

        this.flags |= AoCompletionFlags.HAS_LIGHT_DATA;
    }

    /** Kora: vanilla's blend: a corner with no light at all takes the centre's, then the four are averaged. */
    private static int blend(int a, int b, int c, int centre) {
        if (a == 0) {
            a = centre;
        }
        if (b == 0) {
            b = centre;
        }
        if (c == 0) {
            c = centre;
        }

        return ((a + b + c + centre) >> 2) & 0xFF00FF;
    }

    public void unpackLightData() {
        int[] lm = this.lm;

        float[] bl = this.bl;
        float[] sl = this.sl;

        bl[0] = unpackBlockLight(lm[0]);
        bl[1] = unpackBlockLight(lm[1]);
        bl[2] = unpackBlockLight(lm[2]);
        bl[3] = unpackBlockLight(lm[3]);

        sl[0] = unpackSkyLight(lm[0]);
        sl[1] = unpackSkyLight(lm[1]);
        sl[2] = unpackSkyLight(lm[2]);
        sl[3] = unpackSkyLight(lm[3]);

        this.flags |= AoCompletionFlags.HAS_UNPACKED_LIGHT_DATA;
    }

    public float getBlendedSkyLight(float[] w) {
        return weightedSum(this.sl, w);
    }

    public float getBlendedBlockLight(float[] w) {
        return weightedSum(this.bl, w);
    }

    public float getBlendedShade(float[] w) {
        return weightedSum(this.ao, w);
    }

    private static float weightedSum(float[] v, float[] w) {
        float t0 = v[0] * w[0];
        float t1 = v[1] * w[1];
        float t2 = v[2] * w[2];
        float t3 = v[3] * w[3];

        return t0 + t1 + t2 + t3;
    }

    private static float unpackSkyLight(int i) {
        return (i >> 16) & 0xFF;
    }

    private static float unpackBlockLight(int i) {
        return i & 0xFF;
    }

    public boolean hasLightData() {
        return (this.flags & AoCompletionFlags.HAS_LIGHT_DATA) != 0;
    }

    public boolean hasUnpackedLightData() {
        return (this.flags & AoCompletionFlags.HAS_UNPACKED_LIGHT_DATA) != 0;
    }

    public void reset() {
        this.flags = 0;
    }
}
