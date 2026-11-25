package org.embeddedt.embeddium.impl.render.chunk;

/**
 * KORA: a count of the world's changes the engine hears of (docs/blockentities/PHASE4.md): every section marked dirty
 * (a block changed, light changed: vanilla's setBlockDirty, setSectionDirty and setSectionDirtyWithNeighbors all reach
 * SimpleWorldRenderer#scheduleRebuildForChunk; the client's light engine marks each section whose light it changes, and
 * light data from the server is applied before the frame's extraction), every chunk's blocks or light arriving or
 * leaving (ChunkTracker, from the packet's handler), every reload of the renderer and change of world. A value read from the world (a block entity's light, a chest's other half) and kept with this count
 * holds while the count is unchanged. Never zero, so a field left at zero never matches. Render thread only.
 */
public final class WorldChanges {
    private WorldChanges() {
    }

    private static int version = 1;

    public static int version() {
        return version;
    }

    public static void bump() {
        version = version == Integer.MAX_VALUE ? 1 : version + 1;
    }
}
