package org.embeddedt.embeddium.impl.render.chunk.lists;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.util.iterator.ReversibleObjectArrayIterator;

import java.util.Set;
import java.util.function.Consumer;

public class SortedRenderLists implements ChunkRenderListIterable {
    private static final SortedRenderLists EMPTY = new SortedRenderLists(new ObjectArrayList<>());

    private final ObjectArrayList<ChunkRenderList> lists;
    private final ReferenceOpenHashSet<TerrainRenderPass> passes = new ReferenceOpenHashSet<>();
    // Kora: whether any of the passes is translucency-sorted, noted while they're collected (RenderSectionManager used
    // to stream the set each frame to find out).
    private boolean hasSortedPass;
    // Kora: made once (a bound method reference or capturing lambda is a new object each time it's evaluated).
    private final Consumer<TerrainRenderPass> addPass = pass -> {
        this.passes.add(pass);
        this.hasSortedPass |= pass.isSorted();
    };

    SortedRenderLists(ObjectArrayList<ChunkRenderList> lists) {
        this.lists = lists;
        this.update();
    }

    /**
     * Kora: recomputes the passes for the lists as they are now. The search collector keeps one of these over its own
     * list and calls this after each search, instead of a new one (and a new set of passes) per search. A region's
     * passes are a fastutil key set, whose forEach walks its arrays without an iterator.
     */
    void update() {
        this.passes.clear();
        this.hasSortedPass = false;

        for (int i = 0, n = this.lists.size(); i < n; i++) {
            this.lists.get(i).getRegion().getPasses().forEach(this.addPass);
        }
    }

    @Override
    public int getNumRegions() {
        return this.lists.size();
    }

    /** Kora: the list at an index (0 to getNumRegions() - 1), for walks that shouldn't allocate an iterator. */
    @Override
    public ChunkRenderList get(int index) {
        return this.lists.get(index);
    }

    @Override
    public ReversibleObjectArrayIterator<ChunkRenderList> iterator(boolean reverse) {
        return new ReversibleObjectArrayIterator<>(this.lists, reverse);
    }

    @Override
    public boolean hasPass(TerrainRenderPass pass) {
        return this.passes.contains(pass);
    }

    public Set<TerrainRenderPass> getPasses() {
        return this.passes;
    }

    /** Kora: whether any of {@link #getPasses()} is translucency-sorted. */
    public boolean hasSortedPass() {
        return this.hasSortedPass;
    }

    public static SortedRenderLists empty() {
        return EMPTY;
    }
}
