package com.github.tvbox.osc.core.playback;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single-consumer bounded preparation queue with explicit stale/rejection/close delivery. */
public final class BoundedPreparationQueue implements AutoCloseable {
    public interface Active { boolean isActive(); }
    public interface Work<T> { T run() throws Exception; }
    public interface Callback<T> {
        void onReady(T value);
        void onDropped(String reason);
    }

    private final ThreadPoolExecutor executor;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Object deliveryLock = new Object();

    public BoundedPreparationQueue(final String owner, int capacity) {
        if (owner == null || owner.length() == 0 || capacity <= 0) {
            throw new IllegalArgumentException("invalid preparation queue");
        }
        executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(capacity), runnable -> new Thread(runnable, owner));
    }

    public <T> boolean submit(Active active, Work<T> work, Callback<T> callback) {
        if (active == null || work == null || callback == null) throw new IllegalArgumentException("preparation input == null");
        Task<T> task = new Task<>(active, work, callback);
        if (closed.get()) {
            task.drop("CLOSED");
            return false;
        }
        try {
            executor.execute(task);
            return true;
        } catch (RejectedExecutionException rejected) {
            task.drop(closed.get() ? "CLOSED" : "QUEUE_FULL");
            return false;
        }
    }

    public int queued() { return executor.getQueue().size(); }
    public int activeCount() { return executor.getActiveCount(); }

    private final class Task<T> implements Runnable {
        private final Active active;
        private final Work<T> work;
        private final Callback<T> callback;
        private final AtomicBoolean delivered = new AtomicBoolean();

        Task(Active active, Work<T> work, Callback<T> callback) {
            this.active = active;
            this.work = work;
            this.callback = callback;
        }

        @Override public void run() {
            if (!usable()) {
                drop(closed.get() ? "CLOSED" : "STALE");
                return;
            }
            final T value;
            try {
                value = work.run();
            } catch (Exception error) {
                drop(closed.get() ? "CLOSED" : error.getClass().getSimpleName());
                return;
            }
            if (!usable()) {
                drop(closed.get() ? "CLOSED" : "STALE");
                return;
            }
            synchronized (deliveryLock) {
                // The second check above is only preliminary. This final check, terminal CAS and
                // callback publication share close()'s linearization boundary.
                if (!usable()) {
                    drop(closed.get() ? "CLOSED" : "STALE");
                    return;
                }
                if (delivered.compareAndSet(false, true)) callback.onReady(value);
            }
        }

        private boolean usable() { return !closed.get() && active.isActive(); }

        void drop(String reason) {
            if (delivered.compareAndSet(false, true)) callback.onDropped(reason);
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        synchronized (deliveryLock) {
            List<Runnable> pending = new ArrayList<>(executor.shutdownNow());
            for (Runnable runnable : pending) {
                if (runnable instanceof BoundedPreparationQueue.Task) {
                    ((Task<?>) runnable).drop("CLOSED");
                }
            }
        }
    }
}
