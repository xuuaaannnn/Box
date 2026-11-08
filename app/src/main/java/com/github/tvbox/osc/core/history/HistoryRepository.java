package com.github.tvbox.osc.core.history;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Ordered, UI-non-blocking history writes. The supplied executor must be single-threaded. */
public final class HistoryRepository<T> implements AutoCloseable {
    public interface Writer<T> { void write(T snapshot) throws Exception; }
    public interface Completion { void onComplete(long sequence, String errorClass); }

    private final ExecutorService writerExecutor;
    private final Writer<T> writer;
    private final AtomicBoolean closed = new AtomicBoolean();
    private long latestSequence;

    public HistoryRepository(ExecutorService writerExecutor, Writer<T> writer) {
        if (writerExecutor == null || writer == null) throw new IllegalArgumentException("history dependency == null");
        this.writerExecutor = writerExecutor;
        this.writer = writer;
    }

    /** Returns the accepted sequence, or 0 when closed/rejected. Completion is delivered exactly once. */
    public long submit(final T immutableSnapshot, final Completion completion) {
        if (immutableSnapshot == null || completion == null) throw new IllegalArgumentException("history input == null");
        final long sequence;
        synchronized (this) {
            if (closed.get()) {
                completion.onComplete(0L, "Closed");
                return 0L;
            }
            sequence = ++latestSequence;
            try {
                writerExecutor.execute(new Runnable() {
                    @Override public void run() {
                        String errorClass = "";
                        try {
                            writer.write(immutableSnapshot);
                        } catch (Exception error) {
                            // Persistence failures suppress success refresh and retain a non-sensitive class name.
                            errorClass = error.getClass().getSimpleName();
                        }
                        // Completion runs after the DAO mutation on the same ordered writer. A refresh
                        // query enqueued by it therefore observes this write (read-your-write).
                        completion.onComplete(sequence, errorClass);
                    }
                });
            } catch (RejectedExecutionException rejected) {
                completion.onComplete(0L, rejected.getClass().getSimpleName());
                return 0L;
            }
        }
        return sequence;
    }

    public synchronized long latestSequence() { return latestSequence; }

    /** Drains accepted writes in order and rejects new writes; never blocks the caller. */
    @Override public synchronized void close() {
        if (closed.compareAndSet(false, true)) writerExecutor.shutdown();
    }
}
