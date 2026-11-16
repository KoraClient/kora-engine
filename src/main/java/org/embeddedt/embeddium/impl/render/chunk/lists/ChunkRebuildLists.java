package org.embeddedt.embeddium.impl.render.chunk.lists;

import org.embeddedt.embeddium.impl.render.chunk.ChunkUpdateType;
import org.embeddedt.embeddium.impl.render.chunk.RenderSection;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.Map;

/**
 * The list of render sections that need to be rebuilt.
 * @param byUpdateType a map from update type to the appropriate list of sections
 * @param hasAdditionalUpdates whether there were additional updates not queued for efficiency reasons
 * @param queueOverflowCounts per update type (by ordinal), the sections left out of its queue. Kora: an array the search
 *                            collector keeps, rather than a map of boxed counts built per search.
 */
public record ChunkRebuildLists(Map<ChunkUpdateType, ArrayDeque<RenderSection>> byUpdateType, boolean hasAdditionalUpdates, int[] queueOverflowCounts) {
    public int getUpdateCount(ChunkUpdateType type) {
        return byUpdateType.get(type).size() + queueOverflowCounts[type.ordinal()];
    }

    public boolean isEmpty() {
        if (hasAdditionalUpdates) {
            return false;
        }
        // Kora: by type, without an iterator over the map's values.
        for (var type : ChunkUpdateType.VALUES) {
            if (!byUpdateType.get(type).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    public static ChunkRebuildLists empty() {
        Map<ChunkUpdateType, ArrayDeque<RenderSection>> rebuildLists = new EnumMap<>(ChunkUpdateType.class);

        for (var type : ChunkUpdateType.values()) {
            rebuildLists.put(type, new ArrayDeque<>());
        }

        return new ChunkRebuildLists(rebuildLists, false, new int[ChunkUpdateType.VALUES.length]);
    }
}
