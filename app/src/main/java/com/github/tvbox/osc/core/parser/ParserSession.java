package com.github.tvbox.osc.core.parser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Request-owned parser lifecycle. Shared transports are allowed; Calls, futures, executor,
 * deadline and terminal delivery are never shared between sessions.
 */
public final class ParserSession<T> implements AutoCloseable {
    public interface Listener<T> {
        void onTerminal(ParserTerminal<T> terminal);
    }

    private final ParserTransport.Request request;
    private final ParserTransport transport;
    private final ParserTransport.Decoder<T> decoder;
    private final ParserTransport.ExecutorFactory executorFactory;
    private final ParserTransport.Clock clock;
    private final Listener<T> listener;
    private final AtomicReference<ParserTerminal<T>> terminal = new AtomicReference<>();
    private final Object resourceLock = new Object();
    private final Set<ParserTransport.TransportCall> calls = new LinkedHashSet<>();
    private final List<Future<T>> futures = new ArrayList<>();
    private final List<String> cleanupErrors = Collections.synchronizedList(new ArrayList<String>());
    private final long startedAtNanos;
    private ExecutorService executor;
    private boolean executeStarted;
    private boolean resourcesCleaned;

    public ParserSession(ParserTransport.Request request, ParserTransport transport,
                         ParserTransport.Decoder<T> decoder,
                         ParserTransport.ExecutorFactory executorFactory,
                         ParserTransport.Clock clock, Listener<T> listener) {
        if (request == null || transport == null || decoder == null || executorFactory == null || clock == null) {
            throw new IllegalArgumentException("parser session dependency == null");
        }
        this.request = request;
        this.transport = transport;
        this.decoder = decoder;
        this.executorFactory = executorFactory;
        this.clock = clock;
        this.listener = listener;
        this.startedAtNanos = readClock(0L);
        if (!request.config().register(this)) {
            finish(ParserTerminal.Status.CANCELLED, null, "", "CONFIG_RELOADED");
        }
    }

    /** Blocking execution is intended for a caller-owned worker, never the Android UI thread. */
    public ParserTerminal<T> execute() {
        synchronized (resourceLock) {
            if (executeStarted) throw new IllegalStateException("execute already called");
            executeStarted = true;
        }
        ParserTerminal<T> existing = terminal.get();
        if (existing != null) return existing;
        if (request.endpoints().isEmpty()) {
            return finish(ParserTerminal.Status.ERROR, null, "NoEndpoints", "");
        }

        long deadline = saturatedAdd(startedAtNanos, TimeUnit.MILLISECONDS.toNanos(request.deadlineMs()));
        int failures = 0;
        try {
            ExecutorService created = executorFactory.create(request.endpoints().size());
            if (created == null) throw new IllegalStateException("executor factory returned null");
            synchronized (resourceLock) {
                if (terminal.get() != null) {
                    created.shutdownNow();
                    return terminal.get();
                }
                executor = created;
            }
            CompletionService<T> completion = new ExecutorCompletionService<>(created);
            for (final ParserTransport.Endpoint endpoint : request.endpoints()) {
                Future<T> future = completion.submit(new Callable<T>() {
                    @Override public T call() throws Exception {
                        return executeEndpoint(endpoint);
                    }
                });
                synchronized (resourceLock) {
                    futures.add(future);
                    if (terminal.get() != null) future.cancel(true);
                }
            }

            int completed = 0;
            while (completed < request.endpoints().size() && terminal.get() == null) {
                long remaining = deadline - clock.nanoTime();
                if (remaining <= 0L) {
                    return finish(ParserTerminal.Status.TIMED_OUT, null, "DeadlineExceeded", "");
                }
                Future<T> done;
                try {
                    done = completion.poll(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)),
                            TimeUnit.NANOSECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return finish(ParserTerminal.Status.CANCELLED, null,
                            interrupted.getClass().getSimpleName(), "INTERRUPTED");
                }
                if (done == null) continue;
                completed++;
                try {
                    T value = done.get();
                    if (value != null && request.config().isActive()) {
                        return finish(ParserTerminal.Status.SUCCEEDED, value, "", "");
                    }
                } catch (CancellationException cancelled) {
                    if (terminal.get() == null) failures++;
                } catch (ExecutionException failed) {
                    failures++;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return finish(ParserTerminal.Status.CANCELLED, null,
                            interrupted.getClass().getSimpleName(), "INTERRUPTED");
                }
            }
            if (terminal.get() != null) return terminal.get();
            return finish(failures > 0 ? ParserTerminal.Status.ERROR : ParserTerminal.Status.ERROR,
                    null, failures > 0 ? "AllEndpointsFailed" : "NoUsableResult", "");
        } catch (RuntimeException error) {
            return finish(ParserTerminal.Status.ERROR, null, error.getClass().getSimpleName(), "");
        } finally {
            cleanupResources();
        }
    }

    private T executeEndpoint(ParserTransport.Endpoint endpoint) throws Exception {
        if (terminal.get() != null || !request.config().isActive()) return null;
        ParserTransport.TransportCall call = transport.newCall(endpoint, request.sourceUrl());
        if (call == null) throw new IOException("transport returned null call");
        synchronized (resourceLock) {
            if (terminal.get() != null || !request.config().isActive()) {
                call.cancel();
                return null;
            }
            calls.add(call);
        }
        try {
            try (ParserTransport.TransportResponse response = call.execute()) {
                if (response == null) throw new IOException("transport returned null response");
                int status = response.statusCode();
                if (status < 200 || status >= 300) throw new IOException("HTTP " + status);
                String body = response.readBodyUtf8();
                if (body == null) throw new IOException("empty response body");
                T value = decoder.decode(request.sourceUrl(), body, endpoint.name());
                if (terminal.get() != null || !request.config().isActive()) return null;
                return value;
            }
        } finally {
            synchronized (resourceLock) {
                calls.remove(call);
            }
        }
    }

    public ParserTerminal<T> terminal() {
        return terminal.get();
    }

    public List<String> cleanupErrors() {
        return new ArrayList<>(cleanupErrors);
    }

    public void cancel() {
        close();
    }

    @Override public void close() {
        ParserTerminal<T> existing = terminal.get();
        if (existing == null) {
            finish(ParserTerminal.Status.CANCELLED, null, "", "CLOSED");
        } else {
            cleanupResources();
        }
    }

    private ParserTerminal<T> finish(ParserTerminal.Status status, T value, String errorClass, String dropReason) {
        // Settlement and cleanup must never depend on an observational clock remaining healthy.
        ParserTerminal<T> candidate = new ParserTerminal<>(request.requestId(), request.config().revision(),
                status, value, errorClass, startedAtNanos, readClock(startedAtNanos), dropReason);
        if (!terminal.compareAndSet(null, candidate)) return terminal.get();
        cleanupResources();
        request.config().unregister(this);
        if (listener != null) listener.onTerminal(candidate);
        return candidate;
    }

    private void cleanupResources() {
        List<ParserTransport.TransportCall> callsToCancel;
        List<Future<T>> futuresToCancel;
        ExecutorService executorToStop;
        synchronized (resourceLock) {
            if (resourcesCleaned) return;
            resourcesCleaned = true;
            callsToCancel = new ArrayList<>(calls);
            futuresToCancel = new ArrayList<>(futures);
            executorToStop = executor;
            calls.clear();
            futures.clear();
            executor = null;
        }
        for (ParserTransport.TransportCall call : callsToCancel) {
            try {
                call.cancel();
            } catch (RuntimeException error) {
                // Continue closing all request-owned resources; retain a non-sensitive diagnostic.
                cleanupErrors.add("call:" + error.getClass().getSimpleName());
            }
        }
        for (Future<T> future : futuresToCancel) {
            try {
                future.cancel(true);
            } catch (RuntimeException error) {
                cleanupErrors.add("future:" + error.getClass().getSimpleName());
            }
        }
        if (executorToStop != null) {
            try {
                executorToStop.shutdownNow();
            } catch (RuntimeException error) {
                cleanupErrors.add("executor:" + error.getClass().getSimpleName());
            }
        }
    }

    private long readClock(long fallback) {
        try {
            return clock.nanoTime();
        } catch (RuntimeException error) {
            cleanupErrors.add("clock:" + error.getClass().getSimpleName());
            return fallback;
        }
    }

    private static long saturatedAdd(long left, long right) {
        long result = left + right;
        if (((left ^ result) & (right ^ result)) < 0) return Long.MAX_VALUE;
        return result;
    }
}
