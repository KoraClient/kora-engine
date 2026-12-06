package org.embeddedt.embeddium.impl.render.chunk.multidraw;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.embeddedt.embeddium.impl.gl.device.DirectMultiDrawBatch;
import org.embeddedt.embeddium.impl.gl.device.MultiDrawBatch;
import org.embeddedt.embeddium.impl.render.chunk.compile.sorting.ChunkPrimitiveType;
import org.embeddedt.embeddium.impl.render.chunk.data.SectionRenderDataUnsafe;

import java.util.Arrays;

import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

/**
 * Kora: {@code -Dkora.engine.drawStats=true} (KoraFlags#DRAW_STATS). The unsorted terrain passes' draws counted where
 * {@code DefaultChunkRenderer#render} makes them (the renderer without the GPU culler), logged once a second: the
 * multi-draw calls and their sub-draws, and of the batches built in that second, their sub-draws, the merges across
 * sections that saved some ({@code BatchAssembler#writeUnsorted}), and the sub-draws they'd come to if every command
 * that ends where another begins were merged (the batch's commands taken in buffer order, which would change the draw
 * order: a bound, not something drawn). For the checks only: it runs on the render thread, and a build sorts a copy of
 * the batch's commands.
 */
public final class DrawStats {
    private static final Logger LOGGER = LogManager.getLogger("Kora");

    /** The merges across sections in the batch being built (BatchAssembler#writeUnsorted). */
    static int merged;

    private static long nextLog;
    private static int draws, subDraws, built, builtCommands, builtMerged, bufferOrder;
    private static long[] scratch = new long[1024];

    private DrawStats() {
    }

    /** A batch of an unsorted pass drawn, with {@code commands} sub-draws. */
    public static void countDraw(int commands) {
        draws++;
        subDraws += commands;

        long now = System.nanoTime();

        if (now - nextLog >= 0) {
            if (nextLog != 0) {
                LOGGER.info("Kora draws: {} multi-draws a second with {} sub-draws (unsorted terrain); batches built: {}, "
                                + "{} sub-draws, {} without the merges across sections, {} if merged in buffer order",
                        draws, subDraws, built, builtCommands, builtCommands + builtMerged, bufferOrder);
            }

            draws = subDraws = built = builtCommands = builtMerged = bufferOrder = 0;
            nextLog = now + 1_000_000_000L;
        }
    }

    /** A batch of an unsorted pass built (or none, for a region with nothing to draw). */
    static void countBuild(MultiDrawBatch batch, ChunkPrimitiveType primitiveType) {
        int mergedHere = merged;
        merged = 0;

        if (batch == null) {
            return;
        }

        int n = batch.size();
        built++;
        builtCommands += n;
        builtMerged += mergedHere;

        if (!(batch instanceof DirectMultiDrawBatch direct) || n == 0) {
            bufferOrder += n;
            return;
        }

        if (scratch.length < n) {
            scratch = new long[Math.max(n, scratch.length * 2)];
        }

        // Each command as its vertex range (start in the high half, end in the low), sorted by where it starts.
        for (int i = 0; i < n; i++) {
            int start = LWJGL.memGetInt(direct.pBaseVertex + ((long) i << 2));
            int elements = LWJGL.memGetInt(direct.pElementCount + ((long) i << 2));
            int end = start + SectionRenderDataUnsafe.verticesForElements(elements, primitiveType);
            scratch[i] = ((long) start << 32) | (end & 0xFFFFFFFFL);
        }

        Arrays.sort(scratch, 0, n);

        int commands = 1;

        for (int i = 1; i < n; i++) {
            if ((int) scratch[i - 1] != (int) (scratch[i] >>> 32)) {
                commands++;
            }
        }

        bufferOrder += commands;
    }
}
