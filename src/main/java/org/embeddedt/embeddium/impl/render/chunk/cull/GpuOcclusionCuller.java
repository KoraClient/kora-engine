package org.embeddedt.embeddium.impl.render.chunk.cull;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.embeddedt.embeddium.impl.gl.device.DirectMultiDrawBatch;
import org.embeddedt.embeddium.impl.gl.shader.GlProgram;
import org.embeddedt.embeddium.impl.gl.shader.GlShader;
import org.embeddedt.embeddium.impl.gl.shader.ShaderConstants;
import org.embeddedt.embeddium.impl.gl.shader.ShaderType;
import org.embeddedt.embeddium.impl.render.chunk.region.RenderRegion;
import org.embeddedt.embeddium.impl.render.shader.ShaderLoader;
import org.embeddedt.embeddium.impl.render.viewport.CameraTransform;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryUtil;
import org.taumc.celeritas.lwjgl.GLExtension;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

/**
 * Kora: occlusion culling of the terrain on the GPU, in two phases, so that nothing that shows is ever left out.
 * <p>
 * The terrain is drawn as items: one region's batch in one pass. When the items or the camera change, their commands
 * (as the CPU's batches hold them) are copied into a persistently mapped buffer with a table of the items, and a compute
 * pass writes the first draw lists: for each item the commands of the sections the last test found visible, compacted
 * into a draw buffer on the GPU with their number, which {@code glMultiDrawElementsIndirectCount} draws. The opaque
 * passes draw them. Then a depth pyramid is built from what they drew, every command's section is tested against it,
 * and a second pass writes the second lists: for the opaque passes the sections now visible that weren't drawn, which
 * they draw next, and for the later passes (translucent, tripwire) every section now visible. What a section's box
 * hides behind is real geometry drawn in this frame, so a section found hidden can't show.
 * <p>
 * When neither the items nor the camera nor the projection have changed since the last frame, nothing is copied,
 * tested or written: the first lists still hold every visible command and are drawn again as they are. Needs OpenGL
 * 4.3 (compute shaders, storage buffers), buffer storage and indirect draws with a count (OpenGL 4.6 or
 * ARB_indirect_parameters); {@code -Dkora.engine.gpuCulling=false} turns it off, for comparisons.
 */
public final class GpuOcclusionCuller {
    private static final Logger LOGGER = LogManager.getLogger("Kora");

    /** {@code -Dkora.engine.gpuCulling=false}: the terrain drawn from the CPU's lists alone, as before. */
    public static final boolean ENABLED = !"false".equals(System.getProperty("kora.engine.gpuCulling"));

    /** A {@code DrawElementsIndirectCommand}: count, instance count, first index, base vertex, base instance. */
    public static final int COMMAND_STRIDE = 20;

    /** The draw lists: the first phase's (the later passes' too when no test runs), and the test's. */
    public static final int LIST_FIRST = 0;
    public static final int LIST_TEST = 1;

    // A command as the CPU's batch holds it, field by field: element count, element offset (64-bit), base vertex, section.
    private static final int SOURCE_STRIDE = 20;

    // An item: its first command, its number of commands, its region's id, flags (bit 0: an opaque pass).
    private static final int ITEM_STRIDE = 16;

    private static final int REGION_STRIDE = 16;

    /** Frames whose commands may still be read by the GPU; each writing frame has its own part of the mapped buffers. */
    private static final int SEGMENTS = 4;

    private static final int PYRAMID_GROUP_SIZE = 8;

    /**
     * The pyramid's levels at most (its level 0 being half the depth buffer's size). The test reads at most nine texels
     * each way at the level where a box spans eight, so a box that would need a coarser level spans over 256 texels of
     * level 0, 512 pixels: a section by the camera, which is kept without a test. Each level is a dispatch and a barrier;
     * at 1920 x 1080 this builds 6 instead of 11.
     */
    private static final int PYRAMID_MAX_LEVELS = 6;

    /** Texture units for the depth buffer and the pyramid: above Blaze3D's samplers, below the engine's vertex data (15). */
    private static final int DEPTH_UNIT = 13;
    private static final int PYRAMID_UNIT = 14;

    /** GL_PARAMETER_BUFFER: the same value in OpenGL 4.6 and in ARB_indirect_parameters. */
    private static final int PARAMETER_BUFFER = 0x80EE;

    private static final int MAP_FLAGS = GL30C.GL_MAP_WRITE_BIT | GL44C.GL_MAP_PERSISTENT_BIT | GL44C.GL_MAP_COHERENT_BIT;

    private final GlProgram<Void> selectProgram;
    private final GlProgram<Void> pyramidProgram;
    private final GlProgram<Void> testProgram;

    private final int selectPointersBase, selectBaseVertexBase, selectSectionsBase, selectCountsOffset;
    private final int pyramidSourceSize, pyramidDestinationSize, pyramidFromDepth;
    private final int testViewProjection, testPyramidSize, testPyramidLevels, testScreenSize, testPointersBase,
            testBaseVertexBase, testSectionsBase, testCountsOffset;

    private final int storageAlignment;
    private final boolean directStateAccess;

    private final int depthSampler;
    private final int pyramidSampler;

    // The commands, the items and the regions' origins, mapped, a segment per writing frame.
    private int sourceBuffer;
    private long sourceAddress;
    private long sourceSegmentBytes;
    private int commandCapacity;

    private int itemBuffer;
    private long itemAddress;
    private long itemSegmentBytes;
    private int itemCapacity;

    private int regionBuffer;
    private long regionAddress;
    private long regionSegmentBytes;
    private int regionCapacity;

    private final long[] fences = new long[SEGMENTS];
    private int segment = -1;

    // The draw lists (on the GPU only), LIST_FIRST's and LIST_TEST's, commandCapacity commands each, and their counts:
    // itemCapacity of LIST_FIRST's, then itemCapacity of LIST_TEST's.
    private final int[] drawBuffers = new int[2];
    private int countBuffer;

    // Whether LIST_FIRST holds the current items' visible commands under the last test's visibility.
    private boolean firstListValid;

    // Each section's visibility (a uint), by region id * 256 + section: the last test's result, and the next one's.
    private final int[] visibility = new int[2];
    private int visibilityRegions;
    private int current;

    private int pyramidTexture;
    private int pyramidWidth, pyramidHeight, pyramidLevels;
    private int depthWidth, depthHeight;

    // What the last test saw: its result stands while these and the batches stay the same.
    private final Matrix4f lastViewProjection = new Matrix4f();
    private int lastIntX, lastIntY, lastIntZ;
    private float lastFracX, lastFracY, lastFracZ;
    private boolean hasLastTest;

    private final Matrix4f viewProjection = new Matrix4f();
    private final FloatBuffer matrixBuffer = MemoryUtil.memAllocFloat(16);

    private GpuOcclusionCuller(GlProgram<Void> selectProgram, GlProgram<Void> pyramidProgram, GlProgram<Void> testProgram) {
        this.selectProgram = selectProgram;
        this.pyramidProgram = pyramidProgram;
        this.testProgram = testProgram;

        int select = selectProgram.handle();
        this.selectPointersBase = GL20C.glGetUniformLocation(select, "u_PointersBase");
        this.selectBaseVertexBase = GL20C.glGetUniformLocation(select, "u_BaseVertexBase");
        this.selectSectionsBase = GL20C.glGetUniformLocation(select, "u_SectionsBase");
        this.selectCountsOffset = GL20C.glGetUniformLocation(select, "u_CountsOffset");

        int pyramid = pyramidProgram.handle();
        this.pyramidSourceSize = GL20C.glGetUniformLocation(pyramid, "u_SourceSize");
        this.pyramidDestinationSize = GL20C.glGetUniformLocation(pyramid, "u_DestinationSize");
        this.pyramidFromDepth = GL20C.glGetUniformLocation(pyramid, "u_FromDepth");
        GL41C.glProgramUniform1i(pyramid, GL20C.glGetUniformLocation(pyramid, "u_Depth"), DEPTH_UNIT);

        int test = testProgram.handle();
        this.testViewProjection = GL20C.glGetUniformLocation(test, "u_ViewProjection");
        this.testPyramidSize = GL20C.glGetUniformLocation(test, "u_PyramidSize");
        this.testPyramidLevels = GL20C.glGetUniformLocation(test, "u_PyramidLevels");
        this.testScreenSize = GL20C.glGetUniformLocation(test, "u_ScreenSize");
        this.testPointersBase = GL20C.glGetUniformLocation(test, "u_PointersBase");
        this.testBaseVertexBase = GL20C.glGetUniformLocation(test, "u_BaseVertexBase");
        this.testSectionsBase = GL20C.glGetUniformLocation(test, "u_SectionsBase");
        this.testCountsOffset = GL20C.glGetUniformLocation(test, "u_CountsOffset");
        GL41C.glProgramUniform1i(test, GL20C.glGetUniformLocation(test, "u_Pyramid"), PYRAMID_UNIT);

        this.storageAlignment = Math.max(16, GL11C.glGetInteger(GL43C.GL_SHADER_STORAGE_BUFFER_OFFSET_ALIGNMENT));
        this.directStateAccess = GL.getCapabilities().OpenGL45;

        this.depthSampler = GL33C.glGenSamplers();
        GL33C.glSamplerParameteri(this.depthSampler, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GL33C.glSamplerParameteri(this.depthSampler, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        GL33C.glSamplerParameteri(this.depthSampler, GL30C.GL_TEXTURE_COMPARE_MODE, GL11C.GL_NONE);

        this.pyramidSampler = GL33C.glGenSamplers();
        GL33C.glSamplerParameteri(this.pyramidSampler, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST_MIPMAP_NEAREST);
        GL33C.glSamplerParameteri(this.pyramidSampler, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);

        this.allocateCommands(64 * 1024);
        this.allocateItems(1024);
        this.allocateRegions(1024);
    }

    /**
     * {@return a culler, or null when it's turned off, the driver lacks what it needs, or its programs don't build}
     * Logs which, once.
     */
    public static GpuOcclusionCuller createIfSupported() {
        if (!ENABLED) {
            LOGGER.info("GPU occlusion culling: off (-Dkora.engine.gpuCulling=false)");
            return null;
        }

        boolean bufferStorage = LWJGL.isOpenGLVersionSupported(4, 4) || LWJGL.isExtensionSupported(GLExtension.ARB_buffer_storage);

        if (!LWJGL.isOpenGLVersionSupported(4, 3) || !bufferStorage) {
            LOGGER.info("GPU occlusion culling: off (needs OpenGL 4.3 and buffer storage)");
            return null;
        }

        GLCapabilities capabilities = GL.getCapabilities();

        if (!capabilities.OpenGL46 && !capabilities.GL_ARB_indirect_parameters) {
            LOGGER.info("GPU occlusion culling: off (needs OpenGL 4.6 or ARB_indirect_parameters)");
            return null;
        }

        if (LWJGL.getPointerSize() != 8) {
            LOGGER.info("GPU occlusion culling: off (needs a 64-bit Java)");
            return null;
        }

        GlProgram<Void> select = null, pyramid = null, test = null;

        try {
            select = link("kora:cull_select", "sodium:cull/cull_select.csh");
            pyramid = link("kora:cull_depth_pyramid", "sodium:cull/cull_depth_pyramid.csh");
            test = link("kora:cull_test", "sodium:cull/cull_test.csh");
        } catch (RuntimeException e) {
            LOGGER.error("GPU occlusion culling: off (its programs didn't build)", e);
            if (select != null) select.delete();
            if (pyramid != null) pyramid.delete();
            if (test != null) test.delete();
            return null;
        }

        LOGGER.info("GPU occlusion culling: on");
        return new GpuOcclusionCuller(select, pyramid, test);
    }

    private static GlProgram<Void> link(String name, String path) {
        GlShader shader = ShaderLoader.loadShader(ShaderType.COMPUTE, path, ShaderConstants.EMPTY);

        try {
            return GlProgram.builder(name).attachShader(shader).link(context -> null);
        } finally {
            shader.delete();
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Buffers
    // ---------------------------------------------------------------------------------------------------------------

    private long roundUp(long bytes) {
        long alignment = Math.max(256, this.storageAlignment);
        return ((bytes + alignment - 1) / alignment) * alignment;
    }

    private final long[] mappedAddress = new long[1];

    private static int createMappedBuffer(long bytes, long[] address) {
        int buffer = GL15C.glGenBuffers();
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, buffer);
        GL44C.glBufferStorage(GL31C.GL_COPY_WRITE_BUFFER, bytes, MAP_FLAGS);
        address[0] = GL30C.nglMapBufferRange(GL31C.GL_COPY_WRITE_BUFFER, 0, bytes, MAP_FLAGS);
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, 0);

        if (address[0] == MemoryUtil.NULL) {
            throw new IllegalStateException("Couldn't map a buffer of " + bytes + " bytes");
        }

        return buffer;
    }

    private static int createDeviceBuffer(long bytes) {
        int buffer = GL15C.glGenBuffers();
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, buffer);
        GL44C.glBufferStorage(GL31C.GL_COPY_WRITE_BUFFER, bytes, 0);
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, 0);
        return buffer;
    }

    // A new buffer has no frames in flight; the fences keep guarding the old buffer's parts, so they stay. The driver
    // keeps a deleted buffer until the frames that read it are done.
    private void allocateCommands(int commands) {
        if (this.sourceBuffer != 0) {
            GL15C.glDeleteBuffers(this.sourceBuffer);
        }

        for (int i = 0; i < 2; i++) {
            if (this.drawBuffers[i] != 0) {
                GL15C.glDeleteBuffers(this.drawBuffers[i]);
            }
        }

        this.commandCapacity = commands;
        this.sourceSegmentBytes = this.roundUp((long) commands * SOURCE_STRIDE);
        this.sourceBuffer = createMappedBuffer(this.sourceSegmentBytes * SEGMENTS, this.mappedAddress);
        this.sourceAddress = this.mappedAddress[0];

        for (int i = 0; i < 2; i++) {
            this.drawBuffers[i] = createDeviceBuffer((long) commands * COMMAND_STRIDE);
        }

        this.firstListValid = false;
    }

    private void allocateItems(int items) {
        if (this.itemBuffer != 0) {
            GL15C.glDeleteBuffers(this.itemBuffer);
        }

        if (this.countBuffer != 0) {
            GL15C.glDeleteBuffers(this.countBuffer);
        }

        this.itemCapacity = items;
        this.itemSegmentBytes = this.roundUp((long) items * ITEM_STRIDE);
        this.itemBuffer = createMappedBuffer(this.itemSegmentBytes * SEGMENTS, this.mappedAddress);
        this.itemAddress = this.mappedAddress[0];
        this.countBuffer = createDeviceBuffer(2L * items * Integer.BYTES);

        this.firstListValid = false;
    }

    private void allocateRegions(int regions) {
        if (this.regionBuffer != 0) {
            GL15C.glDeleteBuffers(this.regionBuffer);
        }

        this.regionCapacity = regions;
        this.regionSegmentBytes = this.roundUp((long) regions * REGION_STRIDE);
        this.regionBuffer = createMappedBuffer(this.regionSegmentBytes * SEGMENTS, this.mappedAddress);
        this.regionAddress = this.mappedAddress[0];
    }

    /** Grows both visibility buffers to hold {@code regions} regions, keeping what they hold. */
    private void ensureVisibility(int regions) {
        if (regions <= this.visibilityRegions) {
            return;
        }

        int capacity = Math.max(regions, Math.max(1024, this.visibilityRegions * 2));
        long bytes = (long) capacity * 256 * Integer.BYTES;
        long oldBytes = (long) this.visibilityRegions * 256 * Integer.BYTES;

        for (int i = 0; i < 2; i++) {
            int buffer = GL15C.glGenBuffers();
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, buffer);
            GL44C.glBufferStorage(GL31C.GL_COPY_WRITE_BUFFER, bytes, 0);
            GL43C.glClearBufferData(GL31C.GL_COPY_WRITE_BUFFER, GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT, (ByteBuffer) null);

            int old = this.visibility[i];

            if (old != 0) {
                GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, old);
                GL31C.glCopyBufferSubData(GL31C.GL_COPY_READ_BUFFER, GL31C.GL_COPY_WRITE_BUFFER, 0, 0, oldBytes);
                GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, 0);
                GL15C.glDeleteBuffers(old);
            }

            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, 0);
            this.visibility[i] = buffer;
        }

        this.visibilityRegions = capacity;
    }

    private void releaseFences() {
        for (int i = 0; i < SEGMENTS; i++) {
            if (this.fences[i] != 0) {
                GL32C.glDeleteSync(this.fences[i]);
                this.fences[i] = 0;
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // A frame
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * Starts a frame that writes its items: fences the last written part of the mapped buffers and moves to the next,
     * waiting for the GPU if it still reads it (it's normally done long before: the engine renders at most three frames
     * ahead), and makes room for the frame's commands and items.
     *
     * @param regionIdsLength one past the highest region id in use
     */
    public void beginWrite(int regionIdsLength, int commands, int items) {
        if (this.segment >= 0) {
            this.fences[this.segment] = GL32C.glFenceSync(GL32C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        }

        this.segment = (this.segment + 1) % SEGMENTS;

        long fence = this.fences[this.segment];

        if (fence != 0) {
            int status = GL32C.glClientWaitSync(fence, 0, 0L);

            while (status == GL32C.GL_TIMEOUT_EXPIRED) {
                status = GL32C.glClientWaitSync(fence, GL32C.GL_SYNC_FLUSH_COMMANDS_BIT, 1_000_000L);
            }

            GL32C.glDeleteSync(fence);
            this.fences[this.segment] = 0;
        }

        if (commands > this.commandCapacity) {
            this.allocateCommands(Math.max(commands, this.commandCapacity * 2));
        }

        if (items > this.itemCapacity) {
            this.allocateItems(Math.max(items, this.itemCapacity * 2));
        }

        if (regionIdsLength > this.regionCapacity) {
            this.allocateRegions(Math.max(regionIdsLength, this.regionCapacity * 2));
        }

        this.ensureVisibility(regionIdsLength);
    }

    /**
     * Writes an item into this frame's part of the mapped buffers: its commands as its batch holds them (four copies,
     * one per field), its entry in the item table, and its region's origin relative to the camera.
     *
     * @param first the index of the item's first command in this frame
     */
    public void writeItem(int item, int first, RenderRegion region, DirectMultiDrawBatch batch, boolean opaque, CameraTransform camera) {
        int count = batch.size();
        long capacity = this.commandCapacity;
        long sources = this.sourceAddress + this.segment * this.sourceSegmentBytes;

        MemoryUtil.memCopy(batch.pElementCount, sources + (long) first * 4, (long) count * 4);
        MemoryUtil.memCopy(batch.pElementPointer, sources + capacity * 4 + (long) first * 8, (long) count * 8);
        MemoryUtil.memCopy(batch.pBaseVertex, sources + capacity * 12 + (long) first * 4, (long) count * 4);
        MemoryUtil.memCopy(batch.pSection, sources + capacity * 16 + (long) first * 4, (long) count * 4);

        long entry = this.itemAddress + this.segment * this.itemSegmentBytes + (long) item * ITEM_STRIDE;
        MemoryUtil.memPutInt(entry, first);
        MemoryUtil.memPutInt(entry + 4, count);
        MemoryUtil.memPutInt(entry + 8, region.getId());
        MemoryUtil.memPutInt(entry + 12, opaque ? 1 : 0);

        long origin = this.regionAddress + this.segment * this.regionSegmentBytes + (long) region.getId() * REGION_STRIDE;
        MemoryUtil.memPutFloat(origin, (region.getOriginX() - camera.intX) - camera.fracX);
        MemoryUtil.memPutFloat(origin + 4, (region.getOriginY() - camera.intY) - camera.fracY);
        MemoryUtil.memPutFloat(origin + 8, (region.getOriginZ() - camera.intZ) - camera.fracZ);
    }

    /** {@return whether the first lists hold the current items' visible commands} */
    public boolean isFirstListValid() {
        return this.firstListValid;
    }

    /**
     * Writes the first draw lists, from the items last written and the last test's visibility: each item's commands
     * of the sections found visible, in their order.
     */
    public void select(int items) {
        int program = this.selectProgram.handle();
        int capacity = this.commandCapacity;
        GL41C.glProgramUniform1ui(program, this.selectPointersBase, capacity);
        GL41C.glProgramUniform1ui(program, this.selectBaseVertexBase, capacity * 3);
        GL41C.glProgramUniform1ui(program, this.selectSectionsBase, capacity * 4);
        GL41C.glProgramUniform1ui(program, this.selectCountsOffset, 0);

        GL20C.glUseProgram(program);
        this.bindSources();
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 3, this.visibility[this.current]);
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 5, this.drawBuffers[LIST_FIRST]);
        GL30C.glBindBufferRange(GL43C.GL_SHADER_STORAGE_BUFFER, 6, this.countBuffer, 0, (long) this.itemCapacity * Integer.BYTES);
        GL43C.glDispatchCompute(items, 1, 1);
        GL42C.glMemoryBarrier(GL42C.GL_COMMAND_BARRIER_BIT | GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
        GL20C.glUseProgram(0);

        this.firstListValid = true;
    }

    /**
     * {@return whether the last test's result may have changed} It holds while the camera, the projection and the
     * draw batches stay the same.
     */
    public boolean needsTest(Matrix4fc projection, Matrix4fc modelView, CameraTransform camera, boolean batchesChanged) {
        projection.mul(modelView, this.viewProjection);

        return !this.hasLastTest || batchesChanged
                || camera.intX != this.lastIntX || camera.intY != this.lastIntY || camera.intZ != this.lastIntZ
                || camera.fracX != this.lastFracX || camera.fracY != this.lastFracY || camera.fracZ != this.lastFracZ
                || !this.viewProjection.equals(this.lastViewProjection);
    }

    /**
     * Builds the depth pyramid from the depth buffer and tests every command's section against it, writing the second
     * draw lists: the opaque items' commands of sections now visible that weren't drawn, the later items' of every
     * section now visible. Call {@link #needsTest} first, which takes the view-projection matrix, and write the items
     * this frame.
     */
    public void test(int depthTexture, int width, int height, CameraTransform camera, int items) {
        this.ensurePyramid(width, height);
        this.buildPyramid(depthTexture, width, height);

        int program = this.testProgram.handle();
        int capacity = this.commandCapacity;
        this.viewProjection.get(this.matrixBuffer);
        GL41C.glProgramUniformMatrix4fv(program, this.testViewProjection, false, this.matrixBuffer);
        GL41C.glProgramUniform2i(program, this.testPyramidSize, this.pyramidWidth, this.pyramidHeight);
        GL41C.glProgramUniform1i(program, this.testPyramidLevels, this.pyramidLevels);
        GL41C.glProgramUniform2f(program, this.testScreenSize, width, height);
        GL41C.glProgramUniform1ui(program, this.testPointersBase, capacity);
        GL41C.glProgramUniform1ui(program, this.testBaseVertexBase, capacity * 3);
        GL41C.glProgramUniform1ui(program, this.testSectionsBase, capacity * 4);
        GL41C.glProgramUniform1ui(program, this.testCountsOffset, this.itemCapacity);

        GL20C.glUseProgram(program);
        this.bindTexture(PYRAMID_UNIT, this.pyramidTexture, this.pyramidSampler);
        this.bindSources();
        GL30C.glBindBufferRange(GL43C.GL_SHADER_STORAGE_BUFFER, 2, this.regionBuffer,
                this.segment * this.regionSegmentBytes, this.regionSegmentBytes);
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 3, this.visibility[this.current]);
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 4, this.visibility[this.current ^ 1]);
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 5, this.drawBuffers[LIST_TEST]);
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 6, this.countBuffer);
        GL43C.glDispatchCompute(items, 1, 1);
        GL42C.glMemoryBarrier(GL42C.GL_COMMAND_BARRIER_BIT | GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
        this.bindTexture(PYRAMID_UNIT, 0, 0);
        GL20C.glUseProgram(0);

        this.current ^= 1;

        // The first lists were written with the visibility this test replaced.
        this.firstListValid = false;

        this.lastViewProjection.set(this.viewProjection);
        this.lastIntX = camera.intX;
        this.lastIntY = camera.intY;
        this.lastIntZ = camera.intZ;
        this.lastFracX = camera.fracX;
        this.lastFracY = camera.fracY;
        this.lastFracZ = camera.fracZ;
        this.hasLastTest = true;
    }

    private void bindSources() {
        GL30C.glBindBufferRange(GL43C.GL_SHADER_STORAGE_BUFFER, 0, this.sourceBuffer,
                this.segment * this.sourceSegmentBytes, this.sourceSegmentBytes);
        GL30C.glBindBufferRange(GL43C.GL_SHADER_STORAGE_BUFFER, 1, this.itemBuffer,
                this.segment * this.itemSegmentBytes, this.itemSegmentBytes);
    }

    /** Binds a draw list and the counts for {@code glMultiDrawElementsIndirectCount}. */
    public void bindDrawList(int list) {
        GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, this.drawBuffers[list]);
        GL15C.glBindBuffer(PARAMETER_BUFFER, this.countBuffer);
    }

    public void unbindDrawList() {
        GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, 0);
        GL15C.glBindBuffer(PARAMETER_BUFFER, 0);
    }

    /** {@return the byte offset of a command in a draw list} An item's list starts where its commands start. */
    public static long commandOffset(int command) {
        return (long) command * COMMAND_STRIDE;
    }

    /** {@return the byte offset of an item's count in a list} */
    public long countOffset(int list, int item) {
        return ((long) list * this.itemCapacity + item) * Integer.BYTES;
    }

    /** Leaves the storage buffer bindings empty, so nothing of the culler's stays bound past the terrain. */
    public void unbindStorage() {
        for (int i = 0; i <= 6; i++) {
            GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, i, 0);
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // The depth pyramid
    // ---------------------------------------------------------------------------------------------------------------

    private void ensurePyramid(int width, int height) {
        if (this.pyramidTexture != 0 && width == this.depthWidth && height == this.depthHeight) {
            return;
        }

        if (this.pyramidTexture != 0) {
            GL11C.glDeleteTextures(this.pyramidTexture);
        }

        this.depthWidth = width;
        this.depthHeight = height;
        this.pyramidWidth = Math.max(1, width >> 1);
        this.pyramidHeight = Math.max(1, height >> 1);
        this.pyramidLevels = Math.min(PYRAMID_MAX_LEVELS,
                32 - Integer.numberOfLeadingZeros(Math.max(this.pyramidWidth, this.pyramidHeight)));

        if (this.directStateAccess) {
            this.pyramidTexture = GL45C.glCreateTextures(GL11C.GL_TEXTURE_2D);
            GL45C.glTextureStorage2D(this.pyramidTexture, this.pyramidLevels, GL30C.GL_R32F, this.pyramidWidth, this.pyramidHeight);
        } else {
            this.pyramidTexture = GL11C.glGenTextures();
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + PYRAMID_UNIT);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, this.pyramidTexture);
            GL42C.glTexStorage2D(GL11C.GL_TEXTURE_2D, this.pyramidLevels, GL30C.GL_R32F, this.pyramidWidth, this.pyramidHeight);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, 0);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        }

        // A new pyramid has seen nothing yet.
        this.hasLastTest = false;
    }

    private void buildPyramid(int depthTexture, int width, int height) {
        int program = this.pyramidProgram.handle();
        GL20C.glUseProgram(program);
        this.bindTexture(DEPTH_UNIT, depthTexture, this.depthSampler);

        int sourceWidth = width, sourceHeight = height;

        for (int level = 0; level < this.pyramidLevels; level++) {
            int destinationWidth = Math.max(1, this.pyramidWidth >> level);
            int destinationHeight = Math.max(1, this.pyramidHeight >> level);

            GL41C.glProgramUniform2i(program, this.pyramidSourceSize, sourceWidth, sourceHeight);
            GL41C.glProgramUniform2i(program, this.pyramidDestinationSize, destinationWidth, destinationHeight);
            GL41C.glProgramUniform1i(program, this.pyramidFromDepth, level == 0 ? 1 : 0);

            GL42C.glBindImageTexture(0, this.pyramidTexture, Math.max(0, level - 1), false, 0, GL15C.GL_READ_ONLY, GL30C.GL_R32F);
            GL42C.glBindImageTexture(1, this.pyramidTexture, level, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R32F);

            GL43C.glDispatchCompute((destinationWidth + PYRAMID_GROUP_SIZE - 1) / PYRAMID_GROUP_SIZE,
                    (destinationHeight + PYRAMID_GROUP_SIZE - 1) / PYRAMID_GROUP_SIZE, 1);
            GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);

            sourceWidth = destinationWidth;
            sourceHeight = destinationHeight;
        }

        GL42C.glBindImageTexture(0, 0, 0, false, 0, GL15C.GL_READ_ONLY, GL30C.GL_R32F);
        GL42C.glBindImageTexture(1, 0, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R32F);
        this.bindTexture(DEPTH_UNIT, 0, 0);
        GL20C.glUseProgram(0);
    }

    /**
     * Binds a texture and a sampler object to a unit. Without direct state access, through the active unit, which is
     * left at unit 0 as the terrain's passes leave it (Blaze3D's cache of the active unit stays right).
     */
    private void bindTexture(int unit, int texture, int sampler) {
        if (this.directStateAccess) {
            GL45C.glBindTextureUnit(unit, texture);
        } else {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, texture);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        }

        GL33C.glBindSampler(unit, sampler);
    }

    public void delete() {
        this.releaseFences();

        int[] buffers = { this.sourceBuffer, this.itemBuffer, this.regionBuffer, this.drawBuffers[0], this.drawBuffers[1],
                this.countBuffer, this.visibility[0], this.visibility[1] };

        for (int buffer : buffers) {
            if (buffer != 0) {
                GL15C.glDeleteBuffers(buffer);
            }
        }

        this.sourceBuffer = this.itemBuffer = this.regionBuffer = this.countBuffer = 0;
        this.drawBuffers[0] = this.drawBuffers[1] = 0;
        this.visibility[0] = this.visibility[1] = 0;

        if (this.pyramidTexture != 0) {
            GL11C.glDeleteTextures(this.pyramidTexture);
            this.pyramidTexture = 0;
        }

        GL33C.glDeleteSamplers(this.depthSampler);
        GL33C.glDeleteSamplers(this.pyramidSampler);

        this.selectProgram.delete();
        this.pyramidProgram.delete();
        this.testProgram.delete();

        MemoryUtil.memFree(this.matrixBuffer);
    }
}
