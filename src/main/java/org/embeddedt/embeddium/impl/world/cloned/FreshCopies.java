package org.embeddedt.embeddium.impl.world.cloned;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.embeddedt.embeddium.impl.util.KoraFlags;

/**
 * Kora: {@code -Dkora.engine.freshCopies.debug=true} (KoraFlags#FRESH_COPIES_DEBUG). The changes to sections the engine
 * has no section for yet, counted where {@code RenderSectionManager#scheduleSectionForRebuild} hears of them, and of
 * those the ones whose copy the builders' cache held ({@link ClonedChunkSectionCache}): dropped with
 * KoraFlags#FRESH_COPIES, kept and read stale by the next build beside them without it. Logged once a second, with the
 * last such section. For the checks only: render thread.
 */
public final class FreshCopies {
    private static final Logger LOGGER = LogManager.getLogger("Kora");

    private static long nextLog;
    private static int changes, held;
    private static int lastX, lastY, lastZ;

    private FreshCopies() {
    }

    /** A change to section (x, y, z), which the engine has no section for; {@code copyHeld} if the cache held a copy. */
    public static void count(boolean copyHeld, int x, int y, int z) {
        changes++;

        if (copyHeld) {
            held++;
            lastX = x;
            lastY = y;
            lastZ = z;
        }
    }

    /** Once a frame (ModernRenderSectionManager#updateChunks): the counts since the last line, if any, logged. */
    public static void tick() {
        long now = System.nanoTime();

        if (now - nextLog < 0) {
            return;
        }

        if (changes != 0) {
            if (held != 0) {
                LOGGER.info("Kora fresh copies: {} changes to sections the engine has no section for, {} to a copy the "
                                + "builders' cache held ({}), the last at section {} {} {}", changes, held,
                        KoraFlags.FRESH_COPIES ? "dropped" : "kept, as upstream", lastX, lastY, lastZ);
            } else {
                LOGGER.info("Kora fresh copies: {} changes to sections the engine has no section for, none to a copy the "
                        + "builders' cache held", changes);
            }
        }

        changes = held = 0;
        nextLog = now + 1_000_000_000L;
    }
}
