package com.github.tvbox.osc.core.player;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Owns one replaceable background-task batch. Cancellation invalidates callbacks as well as
 * stopping queued work; finishing playback never replays an old batch.
 */
public final class BackgroundTaskGate {
    public interface ExecutorFactory {
        ExecutorService create();
    }

    public interface ExecutorCloser {
        void close(ExecutorService executor);
    }

    public interface ExclusiveState {
        boolean isExclusive();
    }

    private static final AtomicLong NEXT_TOKEN = new AtomicLong();

    private final ExecutorFactory executorFactory;
    private final ExecutorCloser executorCloser;
    private final ExclusiveState exclusive;
    private final AtomicLong generation = new AtomicLong();
    private ExecutorService executor;

    public BackgroundTaskGate(ExecutorFactory executorFactory,
                              ExecutorCloser executorCloser,
                              ExclusiveState exclusive) {
        if (executorFactory == null || executorCloser == null || exclusive == null) {
            throw new IllegalArgumentException("gate dependency == null");
        }
        this.executorFactory = executorFactory;
        this.executorCloser = executorCloser;
        this.exclusive = exclusive;
    }

    /** Starts a fresh batch and permanently retires the previous batch. */
    public synchronized boolean begin() {
        if (exclusive.isExclusive()) return false;
        closeExecutor();
        generation.set(0);
        ExecutorService created = executorFactory.create();
        if (created == null) throw new IllegalStateException("executorFactory returned null");
        executor = created;
        generation.set(NEXT_TOKEN.incrementAndGet());
        return true;
    }

    public synchronized boolean execute(Runnable task) {
        if (task == null) throw new IllegalArgumentException("task == null");
        if (executor == null || generation.get() == 0 || exclusive.isExclusive()) return false;
        try {
            executor.execute(task);
            return true;
        } catch (RejectedExecutionException rejected) {
            return false;
        }
    }

    public synchronized long token() {
        return generation.get();
    }

    public boolean accepts(long token) {
        return token > 0 && token == generation.get() && !exclusive.isExclusive();
    }

    public synchronized void cancel() {
        generation.set(0);
        closeExecutor();
    }

    private void closeExecutor() {
        ExecutorService old = executor;
        executor = null;
        if (old != null) executorCloser.close(old);
    }
}
