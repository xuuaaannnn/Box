package com.github.tvbox.osc.core.parser;

import java.util.concurrent.atomic.AtomicReference;

/** Atomically publishes parser revisions and retires only sessions owned by the old revision. */
public final class ParserConfigStore {
    private final AtomicReference<ParserConfigSnapshot> current = new AtomicReference<>();

    public ParserConfigSnapshot current() {
        ParserConfigSnapshot snapshot = current.get();
        if (snapshot == null) throw new IllegalStateException("parser config not initialized");
        return snapshot;
    }

    public ParserConfigSnapshot currentOrNull() {
        return current.get();
    }

    public ParserConfigSnapshot publish(ParserConfigSnapshot next) {
        if (next == null) throw new IllegalArgumentException("next == null");
        ParserConfigSnapshot previous = current.getAndSet(next);
        if (previous != null && previous != next) previous.retire();
        return previous;
    }
}
