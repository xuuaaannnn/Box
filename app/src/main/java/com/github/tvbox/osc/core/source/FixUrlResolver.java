package com.github.tvbox.osc.core.source;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Async preserve-semantics adapter: borrowed I/O pool, owned wait/timeout executors, exact-future cancel. */
public final class FixUrlResolver implements AutoCloseable {
    public interface Loader { String load(String value) throws Exception; }
    public interface Callback { void onResolved(String value); }

    private final ExecutorService ioExecutor;
    private final ExecutorService waitExecutor;
    private final ScheduledExecutorService timeoutExecutor;
    private final long timeoutMs;
    private final Loader loader;
    private final Set<Request> requests = new HashSet<>();
    private boolean closed;

    public FixUrlResolver(ExecutorService ioExecutor, ExecutorService waitExecutor,
                          ScheduledExecutorService timeoutExecutor, long timeoutMs, Loader loader) {
        if (ioExecutor == null || waitExecutor == null || timeoutExecutor == null || loader == null || timeoutMs <= 0) {
            throw new IllegalArgumentException("invalid resolver arguments");
        }
        this.ioExecutor = ioExecutor;
        this.waitExecutor = waitExecutor;
        this.timeoutExecutor = timeoutExecutor;
        this.timeoutMs = timeoutMs;
        this.loader = loader;
    }

    public void resolve(String original, Callback callback) {
        if (original == null || callback == null) throw new IllegalArgumentException("original/callback == null");
        if (!original.startsWith("http")) {
            synchronized (this) {
                if (closed) return;
                callback.onResolved(original);
            }
            return;
        }
        Request request = new Request(original, callback);
        synchronized (this) {
            if (closed) return;
            requests.add(request);
        }
        try {
            request.setIoFuture(ioExecutor.submit(() -> loader.load(original)));
            request.setTimeout(timeoutExecutor.schedule(request::timeout, timeoutMs, TimeUnit.MILLISECONDS));
            waitExecutor.execute(request::awaitResult);
        } catch (RejectedExecutionException rejected) {
            request.cancelIo();
            request.finish(original, false);
        }
    }

    private synchronized void remove(Request request) { requests.remove(request); }

    private final class Request {
        final String original;
        final Callback callback;
        final AtomicBoolean terminal = new AtomicBoolean();
        Future<String> ioFuture;
        ScheduledFuture<?> timeoutFuture;

        Request(String original, Callback callback) {
            this.original = original;
            this.callback = callback;
        }

        synchronized void setIoFuture(Future<String> future) {
            ioFuture = future;
            if (terminal.get()) future.cancel(true);
        }

        synchronized void setTimeout(ScheduledFuture<?> future) {
            timeoutFuture = future;
            if (terminal.get()) future.cancel(false);
        }

        void cancelIo() {
            Future<String> future;
            synchronized (this) { future = ioFuture; }
            if (future != null) future.cancel(true);
        }

        void timeout() {
            cancelIo();
            finish(original, false);
        }

        void awaitResult() {
            if (terminal.get()) return;
            Future<String> future;
            synchronized (this) { future = ioFuture; }
            if (future == null) {
                finish(original, false);
                return;
            }
            try {
                String result = future.get();
                finish(result == null || result.isEmpty() ? original : result, false);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                finish(original, false);
            } catch (ExecutionException | CancellationException failure) {
                finish(original, false);
            }
        }

        void finish(String result, boolean closing) {
            if (!terminal.compareAndSet(false, true)) return;
            ScheduledFuture<?> timeout;
            Future<String> io;
            synchronized (this) {
                timeout = timeoutFuture;
                io = ioFuture;
            }
            if (timeout != null) timeout.cancel(false);
            if (closing && io != null) io.cancel(true);
            remove(this);
            synchronized (FixUrlResolver.this) {
                if (closed || closing) return;
                // Close linearizes against callback entry; no callback may begin after close returns.
                callback.onResolved(result);
            }
        }
    }

    @Override public void close() {
        Set<Request> snapshot;
        synchronized (this) {
            if (closed) return;
            closed = true;
            snapshot = new HashSet<>(requests);
        }
        for (Request request : snapshot) request.finish(request.original, true);
        waitExecutor.shutdownNow();
        timeoutExecutor.shutdownNow();
        // ioExecutor is borrowed: only this resolver's futures were cancelled above.
    }
}
