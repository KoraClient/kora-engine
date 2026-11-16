package org.embeddedt.embeddium.impl.mixin.features.render.immediate.buffer_builder.intrinsics;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.util.ARGB;
import org.embeddedt.embeddium.impl.render.vertex.FastVertexWriter;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(BufferBuilder.class)
public abstract class BufferBuilderMixin implements VertexConsumer, FastVertexWriter {
    @Shadow
    @Final
    private VertexFormat format;

    @Shadow
    private long beginVertex() {
        throw new AssertionError();
    }

    @Shadow
    private static void putRgba(long pointer, int argb) {
        throw new AssertionError();
    }

    @Shadow
    private static void putPackedUv(long pointer, int packedUv) {
        throw new AssertionError();
    }

    // Position, UV0, Color, UV2: DefaultVertexFormat.PARTICLE on 1.21.11.
    @Override
    public boolean celeritas$putParticleVertex(float x, float y, float z, float u, float v, int color, int light) {
        if (this.format != DefaultVertexFormat.PARTICLE) {
            return false;
        }

        long pointer = this.beginVertex();
        MemoryUtil.memPutFloat(pointer + 0L, x);
        MemoryUtil.memPutFloat(pointer + 4L, y);
        MemoryUtil.memPutFloat(pointer + 8L, z);
        MemoryUtil.memPutFloat(pointer + 12L, u);
        MemoryUtil.memPutFloat(pointer + 16L, v);
        putRgba(pointer + 20L, color);
        putPackedUv(pointer + 24L, light);
        return true;
    }

    // Position, Color, UV0, UV2: DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP on 1.21.11.
    @Override
    public boolean celeritas$putTextVertex(Matrix4fc pose, float x, float y, float z, int color, float u, float v, int light) {
        if (this.format != DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP) {
            return false;
        }

        int prop = pose.properties();
        long pointer = this.beginVertex();
        MemoryUtil.memPutFloat(pointer + 0L, celeritas$transformX(pose, prop, x, y, z));
        MemoryUtil.memPutFloat(pointer + 4L, celeritas$transformY(pose, prop, x, y, z));
        MemoryUtil.memPutFloat(pointer + 8L, celeritas$transformZ(pose, prop, x, y, z));
        putRgba(pointer + 12L, color);
        MemoryUtil.memPutFloat(pointer + 16L, u);
        MemoryUtil.memPutFloat(pointer + 20L, v);
        putPackedUv(pointer + 24L, light);
        return true;
    }

    /**
     * Same as the default implementation, but transforms the position in scalars rather than allocating a vector.
     */
    @Override
    public VertexConsumer addVertex(Matrix4fc pose, float x, float y, float z) {
        int prop = pose.properties();
        return this.addVertex(celeritas$transformX(pose, prop, x, y, z), celeritas$transformY(pose, prop, x, y, z), celeritas$transformZ(pose, prop, x, y, z));
    }

    // These match Matrix4fc.transformPosition, including its shortcuts for identity and translation-only matrices
    // (JOML's fma is a plain multiply and add unless joml.useMathFma is set, which Minecraft doesn't).
    @Unique
    private static float celeritas$transformX(Matrix4fc mat, int prop, float x, float y, float z) {
        if ((prop & Matrix4fc.PROPERTY_IDENTITY) != 0) {
            return x;
        } else if ((prop & Matrix4fc.PROPERTY_TRANSLATION) != 0) {
            return x + mat.m30();
        }
        return mat.m00() * x + (mat.m10() * y + (mat.m20() * z + mat.m30()));
    }

    @Unique
    private static float celeritas$transformY(Matrix4fc mat, int prop, float x, float y, float z) {
        if ((prop & Matrix4fc.PROPERTY_IDENTITY) != 0) {
            return y;
        } else if ((prop & Matrix4fc.PROPERTY_TRANSLATION) != 0) {
            return y + mat.m31();
        }
        return mat.m01() * x + (mat.m11() * y + (mat.m21() * z + mat.m31()));
    }

    @Unique
    private static float celeritas$transformZ(Matrix4fc mat, int prop, float x, float y, float z) {
        if ((prop & Matrix4fc.PROPERTY_IDENTITY) != 0) {
            return z;
        } else if ((prop & Matrix4fc.PROPERTY_TRANSLATION) != 0) {
            return z + mat.m32();
        }
        return mat.m02() * x + (mat.m12() * y + (mat.m22() * z + mat.m32()));
    }

    /**
     * Kora, for 1.21.11's putBulkData (upstream replaces NeoForge's putBakedQuad on 26.1): the same vertices as the
     * default implementation, which allocates a brightness and a light array per quad and forwards to the other form.
     * Every vertex there has brightness 1 (1 * c is exactly c) and the same light.
     */
    @Override
    public void putBulkData(PoseStack.Pose pose, BakedQuad quad, float red, float green, float blue, float alpha, int light, int overlay) {
        this.celeritas$putQuad(pose, quad, null, red, green, blue, alpha, null, light, overlay);
    }

    /**
     * Kora: the same vertices as the default implementation, which allocates a vector for the normal and one per vertex.
     */
    @Override
    public void putBulkData(PoseStack.Pose pose, BakedQuad quad, float[] brightness, float red, float green, float blue, float alpha, int[] lights, int overlay) {
        this.celeritas$putQuad(pose, quad, brightness, red, green, blue, alpha, lights, 0, overlay);
    }

    @Unique
    private void celeritas$putQuad(PoseStack.Pose pose, BakedQuad quad, float[] brightness, float red, float green, float blue,
                                   float alpha, int[] lights, int light, int overlay) {
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        // PoseStack.Pose.transformNormal: Matrix3f.transform, then Vector3f.normalize unless the normals are trusted.
        Vector3fc direction = quad.direction().getUnitVec3f();
        float dx = direction.x(), dy = direction.y(), dz = direction.z();
        float nx = normalMat.m00() * dx + (normalMat.m10() * dy + normalMat.m20() * dz);
        float ny = normalMat.m01() * dx + (normalMat.m11() * dy + normalMat.m21() * dz);
        float nz = normalMat.m02() * dx + (normalMat.m12() * dy + normalMat.m22() * dz);
        if (!pose.trustedNormals) {
            float scalar = 1.0F / (float) Math.sqrt(nx * nx + (ny * ny + nz * nz));
            nx *= scalar;
            ny *= scalar;
            nz *= scalar;
        }

        int lightEmission = quad.lightEmission();
        int sharedColor = brightness == null ? ARGB.colorFromFloat(alpha, red, green, blue) : 0;
        int sharedLight = lights == null ? LightTexture.lightCoordsWithEmission(light, lightEmission) : 0;
        int prop = mat.properties();

        for (int vertex = 0; vertex < 4; vertex++) {
            Vector3fc position = quad.position(vertex);
            float x = position.x(), y = position.y(), z = position.z();
            long packedUv = quad.packedUV(vertex);

            int color;
            if (brightness == null) {
                color = sharedColor;
            } else {
                float b = brightness[vertex];
                color = ARGB.colorFromFloat(alpha, b * red, b * green, b * blue);
            }
            int vertexLight = lights == null ? sharedLight : LightTexture.lightCoordsWithEmission(lights[vertex], lightEmission);

            this.addVertex(celeritas$transformX(mat, prop, x, y, z), celeritas$transformY(mat, prop, x, y, z), celeritas$transformZ(mat, prop, x, y, z),
                    color, UVPair.unpackU(packedUv), UVPair.unpackV(packedUv), overlay, vertexLight, nx, ny, nz);
        }
    }
}
