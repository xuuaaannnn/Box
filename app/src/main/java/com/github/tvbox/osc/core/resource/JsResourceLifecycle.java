package com.github.tvbox.osc.core.resource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Timer;
import java.util.concurrent.ExecutorService;

/** Close linearization plus the exact ordering used by the QuickJS owning executor. */
public final class JsResourceLifecycle {
    private final Set<Object> calls = new HashSet<>();
    private boolean closed;

    public static final class ClosePlan {
        private final List<Object> calls;
        private ClosePlan(List<Object> calls) { this.calls = calls; }
        public List<Object> calls() { return calls; }
    }

    public synchronized boolean isClosed() { return closed; }

    /** Registration and close share one lock, so no call can be added after the snapshot. */
    public synchronized boolean register(Object call) {
        if (call == null) throw new IllegalArgumentException("call == null");
        return !closed && calls.add(call);
    }

    public synchronized void finished(Object call) { calls.remove(call); }

    public synchronized List<Object> callsSnapshot() { return new ArrayList<>(calls); }

    /** First close returns a stable exact-call snapshot; later closes return an empty plan. */
    public synchronized ClosePlan close() {
        if (closed) return new ClosePlan(Collections.emptyList());
        closed = true;
        return new ClosePlan(new ArrayList<>(calls));
    }

    /** Must run on the single thread that owns QuickJS runtime. */
    public static void closeOnOwningThread(Timer timer, ExecutorService executor, Runnable runtimeClose) {
        if (timer == null || executor == null || runtimeClose == null) {
            throw new IllegalArgumentException("timer/executor/runtimeClose == null");
        }
        Throwable failure = null;
        try {
            timer.cancel();
        } catch (Throwable error) {
            failure = error;
        }
        try {
            timer.purge();
        } catch (Throwable error) {
            if (failure == null) failure = error;
            else if (failure != error) failure.addSuppressed(error);
        }
        try {
            executor.shutdown();
        } catch (Throwable error) {
            if (failure == null) failure = error;
            else if (failure != error) failure.addSuppressed(error);
        }
        try {
            runtimeClose.run();
        } catch (Throwable error) {
            if (failure == null) failure = error;
            else if (failure != error) failure.addSuppressed(error);
        }
        if (failure instanceof RuntimeException) throw (RuntimeException) failure;
        if (failure instanceof Error) throw (Error) failure;
        if (failure != null) throw new IllegalStateException("QuickJS ordered close failed", failure);
    }
}
