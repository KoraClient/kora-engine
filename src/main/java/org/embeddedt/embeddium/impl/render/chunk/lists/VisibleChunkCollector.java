package org.embeddedt.embeddium.impl.render.chunk.lists;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongComparators;
import it.unimi.dsi.fastutil.longs.LongHeaps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.embeddedt.embeddium.impl.render.chunk.ChunkUpdateType;
import org.embeddedt.embeddium.impl.render.chunk.PackedSectionMetadata;
import org.embeddedt.embeddium.impl.render.chunk.RenderSection;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.EnumMap;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.OcclusionCuller;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.SectionLattice;
import org.embeddedt.embeddium.impl.render.chunk.region.RenderRegion;
import org.joml.Vector3ic;

/**
 * Collects a search's visible sections into render lists and rebuild queues.
 * <p>
 * Kora: one collector serves many searches (reset before each), keeping its render lists, queues, candidate arrays and
 * result objects instead of allocating them per search, which moving the camera does nearly every frame (CLAUDE.md
 * decision 3). Its results are drawn until the next search's replace them, so RenderListManager keeps two collectors and
 * uses them in turn: a collector is reset only once its own results are no longer installed.
 */
public class VisibleChunkCollector implements OcclusionCuller.Visitor {
    private final ObjectArrayList<ChunkRenderList> sortedRenderLists = new ObjectArrayList<>();
    private final EnumMap<ChunkUpdateType, ArrayDeque<RenderSection>> sortedRebuildLists = new EnumMap<>(ChunkUpdateType.class);

    ObjectArrayList<ChunkRenderList> getSortedRenderLists() {
        return this.sortedRenderLists;
    }
    private final int[] rebuildQueueOverflowCounts = new int[ChunkUpdateType.VALUES.length];
    private ChunkRenderList[] renderListsByRegion = new ChunkRenderList[0];

    private final LongArrayList[] rebuildCandidates = new LongArrayList[ChunkUpdateType.VALUES.length];

    // Kora: the render lists of earlier searches, reset and handed out again.
    private final ArrayDeque<ChunkRenderList> freeRenderLists = new ArrayDeque<>();
    // Kora: the heap selectSmallest builds, kept between searches.
    private long[] heapScratch = new long[0];
    // Kora: this collector's results, kept and refilled (one per value of hasAdditionalUpdates for the rebuild lists).
    private final SortedRenderLists renderListsResult = new SortedRenderLists(this.sortedRenderLists);
    private final ChunkRebuildLists rebuildListsResult;
    private final ChunkRebuildLists rebuildListsResultWithAdditional;

    private int frame;

    private int targetQueueSize;

    private SectionLattice lattice;

    // Camera position in blocks, used as the origin for the rebuild ordering
    private int cameraX, cameraY, cameraZ;

    private boolean hasAdditionalUpdates;
    private boolean rebuildListsFinished;

    public VisibleChunkCollector() {
        for (var type : ChunkUpdateType.VALUES) {
            this.sortedRebuildLists.put(type, new ArrayDeque<>());
            this.rebuildCandidates[type.ordinal()] = new LongArrayList();
        }
        this.rebuildListsResult = new ChunkRebuildLists(this.sortedRebuildLists, false, this.rebuildQueueOverflowCounts);
        this.rebuildListsResultWithAdditional = new ChunkRebuildLists(this.sortedRebuildLists, true, this.rebuildQueueOverflowCounts);
    }

    public VisibleChunkCollector(SectionLattice lattice, int frame, int regionIdsLength, int targetQueueSize, Vector3ic cameraBlockPos) {
        this();
        this.reset(lattice, frame, regionIdsLength, targetQueueSize, cameraBlockPos);
    }

    /**
     * Kora: readies this collector for a search, as a new one would be. Its previous results must no longer be in use.
     */
    public void reset(SectionLattice lattice, int frame, int regionIdsLength, int targetQueueSize, Vector3ic cameraBlockPos) {
        this.lattice = lattice;
        this.frame = frame;
        this.targetQueueSize = targetQueueSize;
        this.cameraX = cameraBlockPos.x();
        this.cameraY = cameraBlockPos.y();
        this.cameraZ = cameraBlockPos.z();

        for (int i = 0, n = this.sortedRenderLists.size(); i < n; i++) {
            this.freeRenderLists.add(this.sortedRenderLists.get(i));
        }
        this.sortedRenderLists.clear();

        if (this.renderListsByRegion.length < regionIdsLength) {
            this.renderListsByRegion = new ChunkRenderList[regionIdsLength];
        } else {
            Arrays.fill(this.renderListsByRegion, null);
        }

        for (var type : ChunkUpdateType.VALUES) {
            this.sortedRebuildLists.get(type).clear();
            this.rebuildCandidates[type.ordinal()].clear();
        }
        Arrays.fill(this.rebuildQueueOverflowCounts, 0);

        this.hasAdditionalUpdates = false;
        this.rebuildListsFinished = false;
    }

    private ChunkRenderList createRenderList(RenderRegion region) {
        ChunkRenderList renderList = this.freeRenderLists.poll();
        if (renderList == null) {
            renderList = new ChunkRenderList(region);
        } else {
            renderList.reset(region);
        }
        this.sortedRenderLists.add(renderList);
        this.renderListsByRegion[region.getId()] = renderList;
        return renderList;
    }

    @Override
    public void visit(int latticeIndex, int regionId, int sectionIndex, int chunkX, int chunkY, int chunkZ, int meta, boolean visible) {
        // Note: even if a section does not have render objects, we must ensure the render list is initialized and put
        // into the sorted queue of lists, so that we maintain the correct order of draw calls.
        ChunkRenderList renderList = this.renderListsByRegion[regionId];

        if (renderList == null) {
            renderList = this.createRenderList(this.lattice.sectionAt(latticeIndex).getRegion());
        }

        if (visible) {
            int visualsFlags = PackedSectionMetadata.getCompactVisualsFlags(meta);
            if (visualsFlags != 0) {
                renderList.add(sectionIndex, visualsFlags);
            }

            ChunkUpdateType type = PackedSectionMetadata.getCompactPendingUpdate(meta);

            // Skip sections with an in-flight build to avoid redundant work. This is an advisory
            // check only: submitRebuildTasks() will validate getPendingUpdate() independently before
            // scheduling, so a stale read here cannot cause a double submission.
            if (type != null && !PackedSectionMetadata.isCompactBuildInFlight(meta)) {
                this.addRebuildCandidate(latticeIndex, chunkX, chunkY, chunkZ, type);
            }
        }
    }

    private void addRebuildCandidate(int latticeIndex, int chunkX, int chunkY, int chunkZ, ChunkUpdateType type) {
        long dx = ((long) chunkX << 4) + 8 - this.cameraX;
        long dy = ((long) chunkY << 4) + 8 - this.cameraY;
        long dz = ((long) chunkZ << 4) + 8 - this.cameraZ;
        long distanceSq = Math.min(dx * dx + dy * dy + dz * dz, Integer.MAX_VALUE);

        this.rebuildCandidates[type.ordinal()].add((distanceSq << 32) | (latticeIndex & 0xFFFFFFFFL));
    }

    public void finishRebuildLists() {
        if (this.rebuildListsFinished) {
            throw new IllegalStateException("Rebuild lists already finished");
        }

        this.rebuildListsFinished = true;

        var types = ChunkUpdateType.VALUES;

        for (int i = 0; i < types.length; i++) {
            var candidates = this.rebuildCandidates[i];
            int count = candidates.size();

            if (count == 0) {
                continue;
            }

            var type = types[i];
            long[] keys = candidates.elements();

            // Do not limit the queue size for rebuilds
            int limit = type == ChunkUpdateType.INITIAL_BUILD ? Math.min(count, this.targetQueueSize) : count;

            // Only use max-heap selection when we need 1/3 or less of the full list
            if (limit * 3 < count) {
                keys = this.selectSmallest(keys, count, limit);
            } else {
                Arrays.sort(keys, 0, count);
            }

            var queue = this.sortedRebuildLists.get(type);

            for (int j = 0; j < limit; j++) {
                queue.add(this.lattice.sectionAt((int) keys[j]));
            }

            if (limit < count) {
                this.rebuildQueueOverflowCounts[i] += count - limit;
                this.hasAdditionalUpdates = true;
            }

            candidates.clear();
        }
    }

    /**
     * {@return the {@code k} smallest of the first {@code count} keys, in ascending order}
     *
     * <p>Uses a bounded max-heap: once it holds {@code k} keys, a candidate larger than the heap's root is rejected
     * with a single comparison, so for the common case where most candidates are farther than the cutoff this runs
     * in roughly linear time instead of the {@code n log n} of a full sort.</p>
     * <p>Kora: in this collector's scratch array (only its first {@code k} entries are the result).</p>
     */
    private long[] selectSmallest(long[] keys, int count, int k) {
        var comparator = LongComparators.OPPOSITE_COMPARATOR;

        if (this.heapScratch.length < k) {
            this.heapScratch = new long[Math.max(k, this.heapScratch.length * 2)];
        }
        long[] heap = this.heapScratch;
        System.arraycopy(keys, 0, heap, 0, k);
        LongHeaps.makeHeap(heap, k, comparator);

        for (int i = k; i < count; i++) {
            long key = keys[i];

            if (key < heap[0]) {
                heap[0] = key;
                LongHeaps.downHeap(heap, k, 0, comparator);
            }
        }

        Arrays.sort(heap, 0, k);

        return heap;
    }

    public SortedRenderLists createRenderLists() {
        this.renderListsResult.update();
        return this.renderListsResult;
    }

    public ChunkRebuildLists getRebuildLists() {
        if (!this.rebuildListsFinished) {
            throw new IllegalStateException("finishRebuildLists() must be called on the search thread first");
        }

        return this.hasAdditionalUpdates ? this.rebuildListsResultWithAdditional : this.rebuildListsResult;
    }
}
