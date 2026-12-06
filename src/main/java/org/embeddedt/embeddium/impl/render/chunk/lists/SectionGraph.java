package org.embeddedt.embeddium.impl.render.chunk.lists;

import org.embeddedt.embeddium.impl.render.chunk.RenderSection;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.AsyncOcclusionMode;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.SectionLattice;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * State shared by every graph search of one world renderer: the {@link SectionLattice}, the single search thread,
 * and the bookkeeping that keeps lattice mutations off that thread while a search is running.
 *
 * <p>One {@link RenderListManager} per pass (terrain, and optionally shadow) submits its searches here. All searches
 * run on one single-thread executor in submission order, which is what lets the shadow search consume the root set
 * produced by the terrain search submitted just before it.
 */
public final class SectionGraph {
    private final SectionLattice lattice;

    @Nullable
    private final ExecutorService executor;

    // Kora: without a shadow pass (always, with Kora: shaders mean Sodium, and the engine steps aside), the terrain's
    // asynchronous searches go to a search thread of their own through SearchHandoff, which allocates nothing per
    // search; upstream's executor and CompletableFuture made two objects a frame while the camera moves. With a shadow
    // pass the executor stays, which runs the terrain search and the shadow search after it in order.
    @Nullable
    private final SearchHandoff handoff;

    // Number of submitted searches that have not been joined. While non-zero, structural mutations are forbidden
    // and metadata updates are deferred.
    private int inFlight;

    // Tasks deferred by submitUpdateTask() while a search is in flight. Drained on the render thread by
    // runDeferredTasks() once every search has been joined.
    private final ArrayDeque<Runnable> updateTasks = new ArrayDeque<>();

    public SectionGraph(int minSectionY, int maxSectionY, AsyncOcclusionMode asyncMode, boolean hasShadowPass, boolean rasterOcclusion,
                        int vanillaViewDistance) {
        this.lattice = new SectionLattice(minSectionY, maxSectionY, hasShadowPass, rasterOcclusion, vanillaViewDistance);

        if (asyncMode != AsyncOcclusionMode.NONE && !hasShadowPass) {
            this.executor = null;
            this.handoff = new SearchHandoff();
        } else if (asyncMode != AsyncOcclusionMode.NONE) {
            this.handoff = null;
            this.executor = Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable);
                thread.setName("Celeritas chunk graph search thread");
                thread.setDaemon(true);
                return thread;
            });
        } else {
            this.executor = null;
            this.handoff = null;
        }
    }

    /**
     * Kora: starts a search task on the search thread without allocating, when this graph has one
     * ({@link SearchHandoff}). The caller joins it with {@link #joinHandedOff()}, then pairs it with
     * {@link #onSearchJoined()}, as for {@link #submit}. {@return false when there's no such thread (submit instead)}
     */
    boolean handOff(Supplier<?> task) {
        if (this.handoff == null) {
            return false;
        }

        this.inFlight++;
        this.handoff.submit(task);
        return true;
    }

    /** Kora: waits for the search {@link #handOff} started and {@return its result} */
    <T> T joinHandedOff() {
        return this.handoff.join();
    }

    SectionLattice getLattice() {
        return this.lattice;
    }

    /**
     * Run a search task, on the search thread when {@code async} is set and an executor exists, otherwise inline.
     * The caller must pair every submission with {@link #onSearchJoined()} after joining the returned future.
     */
    <T> CompletableFuture<T> submit(Supplier<T> task, boolean async) {
        this.inFlight++;

        if (async && this.executor != null) {
            return CompletableFuture.supplyAsync(task, this.executor);
        } else {
            return CompletableFuture.completedFuture(task.get());
        }
    }

    /**
     * Kora: runs a search task inline, as {@link #submit} does without {@code async}, but without the completed
     * future it wraps the result in. The caller pairs it with {@link #onSearchJoined()} likewise.
     */
    <T> T runInline(Supplier<T> task) {
        this.inFlight++;
        return task.get();
    }

    void onSearchJoined() {
        if (this.inFlight <= 0) {
            throw new IllegalStateException("No search in flight");
        }
        this.inFlight--;
    }

    /**
     * Run deferred lattice updates if no search is in flight. Callers must have joined the searches they submitted,
     * which establishes the happens-before edge for the search thread's writes to the lattice arrays.
     */
    void runDeferredTasks() {
        if (this.inFlight > 0) {
            return;
        }

        Runnable task;

        while ((task = this.updateTasks.poll()) != null) {
            task.run();
        }
    }

    // Structural mutations to the lattice (adding/removing nodes, rewiring neighbor links)
    // are unsafe while a search holds a reference to it.
    private void assertSearchNotRunning() {
        if (this.inFlight > 0) {
            throw new IllegalStateException("Attempted to update occlusion graph during occlusion!");
        }
    }

    public void attachRenderSection(RenderSection section) {
        this.assertSearchNotRunning();
        this.lattice.attach(section);
    }

    public void detachRenderSection(RenderSection section) {
        this.assertSearchNotRunning();
        this.lattice.detach(section);
    }

    /**
     * Mirror a section's packed metadata into the lattice, immediately if no search is active and otherwise once
     * every in-flight search has been joined. {@code onGraphInputChanged} runs (at the same time as the update) when
     * the change can alter a search's output, so the owning managers can request a re-search.
     */
    public void updateSectionMetadata(int x, int y, int z, long packedMetadata, Runnable onGraphInputChanged) {
        this.submitUpdateTask(() -> {
            if (this.lattice.updateSectionMetadata(x, y, z, packedMetadata)) {
                onGraphInputChanged.run();
            }
        });
    }

    // Runs the task immediately if no search is active, otherwise defers it to
    // runDeferredTasks() to prevent concurrent writes to the lattice arrays.
    private void submitUpdateTask(Runnable runnable) {
        if (this.inFlight == 0) {
            runnable.run();
        } else {
            this.updateTasks.add(runnable);
        }
    }

    public void destroy() {
        if (this.handoff != null) {
            this.handoff.stop();
        }

        if (this.executor != null) {
            this.executor.shutdown();

            try {
                if (!this.executor.awaitTermination(10, TimeUnit.SECONDS)) {
                    throw new InterruptedException();
                }
            } catch (InterruptedException e) {
                throw new IllegalStateException("Async graph executor has somehow not shut down");
            }
        }
    }
}
