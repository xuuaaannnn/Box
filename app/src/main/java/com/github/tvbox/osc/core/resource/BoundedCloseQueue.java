package com.github.tvbox.osc.core.resource;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Single-consumer bounded close queue. QUEUE_FULL never transfers or drops resource ownership. */
public final class BoundedCloseQueue implements AutoCloseable {
    public enum Status { QUEUED, QUEUE_FULL, CLOSED, REJECTED }
    private enum HandleState { WAITING, QUEUED, CLOSING, CLOSED }

    public interface CloseAction { void close() throws Exception; }
    public interface ErrorListener { void onCloseError(CloseHandle handle, Throwable error); }

    public static final class CloseHandle {
        private final CloseAction action;
        private volatile HandleState state = HandleState.WAITING;
        private volatile boolean rejected;
        private volatile Throwable error;
        private volatile Throwable diagnosticError;
        private CloseHandle(CloseAction action) { this.action = action; }
        public Status status() {
            HandleState current = state;
            return current == HandleState.CLOSED ? Status.CLOSED
                    : current == HandleState.WAITING ? (rejected ? Status.REJECTED : Status.QUEUE_FULL) : Status.QUEUED;
        }
        public Throwable error() { return error; }
        public Throwable diagnosticError() { return diagnosticError; }
        public boolean isClosed() { return state == HandleState.CLOSED; }
    }

    private static final AtomicInteger NEXT_ID = new AtomicInteger();
    private final ArrayBlockingQueue<CloseHandle> queue;
    private final ErrorListener errorListener;
    private final Thread worker;
    private final AtomicBoolean accepting = new AtomicBoolean(true);
    private final Object lifecycleLock = new Object();
    private volatile boolean shutdown;

    public BoundedCloseQueue(int capacity, ErrorListener errorListener) {
        if (capacity <= 0) throw new IllegalArgumentException("capacity <= 0");
        this.queue = new ArrayBlockingQueue<>(capacity, true);
        this.errorListener = errorListener;
        this.worker = new Thread(this::drain, "bounded-close-" + NEXT_ID.incrementAndGet());
        this.worker.setDaemon(true);
        this.worker.start();
    }

    public CloseHandle submit(CloseAction action) {
        if (action == null) throw new IllegalArgumentException("action == null");
        CloseHandle handle = new CloseHandle(action);
        if (!accepting.get()) {
            handle.state = HandleState.WAITING;
            handle.rejected = true;
            return handle;
        }
        offer(handle);
        return handle;
    }

    /** Retry the same handle; duplicate retry after acceptance/completion is a no-op. */
    public Status retry(CloseHandle handle) {
        if (handle == null) throw new IllegalArgumentException("handle == null");
        if (handle.state == HandleState.CLOSED) return Status.CLOSED;
        if (handle.state != HandleState.WAITING) return Status.QUEUED;
        if (!accepting.get()) return Status.REJECTED;
        return offer(handle) ? Status.QUEUED : Status.QUEUE_FULL;
    }

    private boolean offer(CloseHandle handle) {
        synchronized (lifecycleLock) {
            if (!accepting.get()) {
                handle.rejected = true;
                return false;
            }
            synchronized (handle) {
                if (handle.state != HandleState.WAITING) return true;
                handle.state = HandleState.QUEUED;
                if (queue.offer(handle)) {
                    handle.rejected = false;
                    return true;
                }
                handle.state = HandleState.WAITING;
                return false;
            }
        }
    }

    private void drain() {
        while (!shutdown || !queue.isEmpty()) {
            CloseHandle handle;
            try {
                handle = queue.poll(100, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                if (!shutdown) {
                    // Consume unexpected interrupts and keep draining accepted handles; shutdown remains explicit.
                    continue;
                }
                continue;
            }
            if (handle == null) continue;
            closeAccepted(handle);
        }
    }

    private void closeAccepted(CloseHandle handle) {
        if (!handle.state.equals(HandleState.QUEUED)) return;
        handle.state = HandleState.CLOSING;
        try {
            handle.action.close();
        } catch (Throwable error) {
            handle.error = error;
            if (errorListener != null) {
                try {
                    errorListener.onCloseError(handle, error);
                } catch (Throwable diagnosticFailure) {
                    // Diagnostics are not resource owners; retain their failure and keep draining.
                    handle.diagnosticError = diagnosticFailure;
                }
            }
        } finally {
            handle.state = HandleState.CLOSED;
        }
    }

    public int queuedCount() { return queue.size(); }
    public String workerName() { return worker.getName(); }
    public boolean workerAlive() { return worker.isAlive(); }

    /** Stops submissions, closes every already accepted handle in FIFO order and joins finitely. */
    @Override public void close() throws InterruptedException {
        synchronized (lifecycleLock) {
            accepting.set(false);
            shutdown = true;
        }
        if (Thread.currentThread() == worker) return;
        worker.interrupt();
        worker.join(1000);
    }
}
