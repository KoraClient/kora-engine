package org.embeddedt.embeddium.impl.render.chunk.lists;

import org.embeddedt.embeddium.impl.util.KoraFlags;

import java.util.concurrent.CompletionException;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

/**
 * Kora: the terrain search's own thread, handed one search at a time without allocating (SectionGraph). Upstream sent
 * each search through a single-thread executor as a CompletableFuture: a future and a task object a frame while the
 * camera moves, besides the executor queue's node. Here the render thread writes the task to a field and unparks the
 * search thread; the search thread runs it, publishes the result and unparks the render thread if it waits.
 * <p>
 * The fields the two threads share are volatile, and each result is written before {@code done} is set, so a thread that
 * reads {@code done} as set sees the result. A waiter notes itself before checking {@code done} again and parking, and
 * the search thread reads the waiter after setting {@code done}, so a wake-up isn't lost. Only one search is in flight:
 * the render thread joins a search before starting the next (RenderListManager).
 * <p>
 * Kora: each side spins a while before it parks ({@link KoraFlags#SEARCH_SPIN_NANOS}): the search thread for the next
 * search, the render thread for the search's end. A parked thread runs again only some tens of microseconds after it's
 * unparked; at a few thousand frames a second, once on each side a frame, that was about what the render thread waited
 * for the search (walk-16: the terrain setup 14.5% of the frame, nearly none of it running; docs/close/PHASE1.md 11).
 * A spinning thread notices the field the other side wrote at once, and its unpark only leaves a permit, which the next
 * park takes and returns from (the loop then checks again).
 */
final class SearchHandoff {
    private static final long SPIN_NANOS = KoraFlags.SEARCH_SPIN_NANOS;

    private final Thread thread;

    private volatile Supplier<?> task;
    private volatile boolean done = true;
    private volatile Thread waiter;
    private volatile boolean stopped;

    // Written by the search thread before it sets done, read by the joining thread after it sees done set.
    private Object result;
    private Throwable failure;

    SearchHandoff() {
        this.thread = new Thread(this::loop, "Celeritas chunk graph search thread");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    private void loop() {
        while (!this.stopped) {
            Supplier<?> next = this.task;

            if (next == null && SPIN_NANOS > 0) {
                next = this.spinForTask();
            }

            if (next == null) {
                LockSupport.park(this);
                continue;
            }

            this.task = null;

            try {
                this.result = next.get();
            } catch (Throwable e) {
                this.failure = e;
            }

            this.done = true;

            Thread joining = this.waiter;

            if (joining != null) {
                LockSupport.unpark(joining);
            }
        }
    }

    /** Kora: the next search, if one is handed over within the spin, else null (the loop parks). */
    private Supplier<?> spinForTask() {
        long end = System.nanoTime() + SPIN_NANOS;
        Supplier<?> next;

        while ((next = this.task) == null && !this.stopped) {
            if (System.nanoTime() - end >= 0) {
                return null;
            }

            Thread.onSpinWait();
        }

        return next;
    }

    /** Starts a search on the search thread. The last one must have been joined. */
    void submit(Supplier<?> next) {
        if (!this.done) {
            throw new IllegalStateException("A search is still running");
        }

        this.result = null;
        this.failure = null;
        this.done = false;
        this.task = next;
        LockSupport.unpark(this.thread);
    }

    /** Waits for the search {@link #submit} started and {@return its result} */
    @SuppressWarnings("unchecked")
    <T> T join() {
        if (!this.done && SPIN_NANOS > 0) {
            long end = System.nanoTime() + SPIN_NANOS;

            while (!this.done && System.nanoTime() - end < 0) {
                Thread.onSpinWait();
            }
        }

        if (!this.done) {
            this.waiter = Thread.currentThread();

            while (!this.done) {
                LockSupport.park(this);
            }

            this.waiter = null;
        }

        Throwable thrown = this.failure;

        if (thrown != null) {
            this.failure = null;
            throw new CompletionException(thrown);
        }

        T value = (T) this.result;
        this.result = null;
        return value;
    }

    /** Lets the search thread end once it's idle (the world renderer is going away). */
    void stop() {
        this.stopped = true;
        LockSupport.unpark(this.thread);
    }
}
