package com.github.tvbox.osc.core.source;

/** Thread-safe once-on-success runtime gate; failed initialization is never marked started. */
public final class LazyRuntime {
    public interface Initializer { void start(); }
    private boolean started;

    public synchronized void ensureStarted(Initializer initializer) {
        if (initializer == null) throw new IllegalArgumentException("initializer == null");
        if (started) return;
        initializer.start();
        started = true;
    }

    public synchronized boolean isStarted() { return started; }
}
