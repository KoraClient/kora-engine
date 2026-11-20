package org.embeddedt.embeddium.impl.render.chunk.lists;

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
 */
final class SearchHandoff {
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
