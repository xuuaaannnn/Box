package com.github.tvbox.osc.server;

import com.github.tvbox.osc.core.proxy.ProxyAdmissionController;
import com.github.tvbox.osc.core.proxy.WarmSegmentCache;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Java-only production proxy flow used by RemoteServer. Transport and downstream adapters are
 * narrow, so terminal status and exactly-once ownership can be integration-tested without Android.
 */
public final class M3u8ProxyEngine implements AutoCloseable {
    public interface Clock { long elapsedRealtime(); }
    public interface Trace { void event(String sessionId, String event, String detail); }
    public interface Transport { TransportCall newCall(String target, Map<String, String> headers); }
    public interface TransportCall {
        TransportResponse execute() throws IOException;
        void cancel();
    }
    public interface TransportResponse extends AutoCloseable {
        int code();
        boolean isSuccessful();
        TransportBody body();
        String header(String name);
        default String finalUrl() { return null; }
        @Override void close() throws IOException;
    }
    public interface TransportBody {
        String contentType();
        long contentLength();
        InputStream byteStream();
    }

    public static final class Result {
        private final int statusCode;
        private final String message;
        private final InputStream stream;
        private final long contentLength;
        private final String contentType;
        private final Map<String, String> headers;
        private final long elapsedMs;
        private final boolean clientAbort;
        private final boolean mediaStream;
        private final String finalUrl;

        private Result(int statusCode, String message, InputStream stream, long contentLength,
                       String contentType, Map<String, String> headers, long elapsedMs,
                       boolean clientAbort, boolean mediaStream, String finalUrl) {
            this.statusCode = statusCode;
            this.message = message;
            this.stream = stream;
            this.contentLength = contentLength;
            this.contentType = contentType;
            this.headers = headers == null ? Collections.<String, String>emptyMap()
                    : Collections.unmodifiableMap(new HashMap<>(headers));
            this.elapsedMs = elapsedMs;
            this.clientAbort = clientAbort;
            this.mediaStream = mediaStream;
            this.finalUrl = finalUrl;
        }

        private static Result fixed(int statusCode, String message, long elapsedMs, boolean clientAbort) {
            return new Result(statusCode, message, new ByteArrayInputStream(new byte[0]), 0L,
                    "text/plain", Collections.<String, String>emptyMap(), elapsedMs, clientAbort, false, null);
        }

        private static Result cached(WarmSegmentCache.Entry entry, long elapsedMs, String target) {
            return new Result(200, "", new ByteArrayInputStream(entry.data), entry.data.length,
                    entry.contentType, Collections.<String, String>emptyMap(), elapsedMs, false, true, target);
        }

        public int statusCode() { return statusCode; }
        public String message() { return message; }
        public InputStream stream() { return stream; }
        public long contentLength() { return contentLength; }
        public String contentType() { return contentType; }
        public String header(String name) { return headers.get(name); }
        public long elapsedMs() { return elapsedMs; }
        public boolean clientAbort() { return clientAbort; }
        public boolean isUpstreamStream() { return mediaStream; }
        public String finalUrl() { return finalUrl; }
    }

    private final int maxAttempts;
    private final long streamBudgetMs;
    private final long admissionWaitMs;
    private final ProxyAdmissionController admission;
    private final Transport transport;
    private final Clock clock;
    private final Trace trace;
    private final WarmSegmentCache warmCache;
    private final Set<UpstreamExchange> activeExchanges = Collections.synchronizedSet(new HashSet<UpstreamExchange>());

    public M3u8ProxyEngine(int maxAttempts, long streamBudgetMs, long admissionWaitMs,
                           ProxyAdmissionController admission, Transport transport, Clock clock, Trace trace) {
        this(maxAttempts, streamBudgetMs, admissionWaitMs, admission, transport, clock, trace, null);
    }

    public M3u8ProxyEngine(int maxAttempts, long streamBudgetMs, long admissionWaitMs,
                           ProxyAdmissionController admission, Transport transport, Clock clock, Trace trace,
                           WarmSegmentCache warmCache) {
        if (maxAttempts <= 0 || streamBudgetMs < 0 || admissionWaitMs < 0
                || admission == null || transport == null || clock == null || trace == null) {
            throw new IllegalArgumentException("invalid proxy engine configuration");
        }
        this.maxAttempts = maxAttempts;
        this.streamBudgetMs = streamBudgetMs;
        this.admissionWaitMs = admissionWaitMs;
        this.admission = admission;
        this.transport = transport;
        this.clock = clock;
        this.trace = trace;
        this.warmCache = warmCache;
    }

    public Result open(String sessionId, String target, Map<String, String> headers) {
        if (target == null || headers == null) throw new IllegalArgumentException("proxy input == null");
        final long started = clock.elapsedRealtime();
        if (warmCache != null && !hasRangeHeader(headers)) {
            WarmSegmentCache.Entry hit = warmCache.get(target);
            if (hit != null) {
                emit(sessionId, "M3U8_PROXY_SEGMENT_WARM_HIT", "origin=local-proxy bytes=" + hit.data.length);
                return Result.cached(hit, elapsed(started), target);
            }
        }
        ProxyAdmissionController.PermitLease lease = null;
        UpstreamExchange exchange = null;
        boolean handedOff = false;
        try {
            emit(sessionId, "M3U8_PROXY_SEGMENT_START", "origin=local-proxy");
            ProxyAdmissionController.Admission permit = admission.acquire(admissionWaitMs);
            if (!permit.acquired()) return admissionFailure(sessionId, permit.status(), started);
            lease = permit.lease();
            exchange = executeUpstreamWithRetry(sessionId, target, headers, started);
            TransportResponse upstream = exchange.response();
            if (upstream == null) throw new IOException("upstream cancelled");
            TransportBody body = upstream.body();
            if (!upstream.isSuccessful()) {
                return Result.fixed(upstream.code(), "upstream error", elapsed(started), false);
            }
            if (body == null) return Result.fixed(502, "empty body", elapsed(started), false);

            Map<String, String> responseHeaders = new HashMap<>();
            copyHeader(upstream, responseHeaders, "Content-Range");
            copyHeader(upstream, responseHeaders, "Accept-Ranges");
            copyHeader(upstream, responseHeaders, "ETag");
            copyHeader(upstream, responseHeaders, "Last-Modified");
            copyHeader(upstream, responseHeaders, "Expires");
            UpstreamInputStream stream = new UpstreamInputStream(body.byteStream(), exchange, lease,
                    sessionId, streamBudgetMs, clock, trace);
            String resolvedFinalUrl = upstream.finalUrl();
            if (resolvedFinalUrl == null || resolvedFinalUrl.length() == 0) resolvedFinalUrl = target;
            Result result = new Result(upstream.code(), "", stream, body.contentLength(),
                    body.contentType(), responseHeaders, elapsed(started), false, true, resolvedFinalUrl);
            emit(sessionId, "M3U8_PROXY_SEGMENT_READY", "origin=local-proxy status=" + upstream.code()
                    + " bytes=" + body.contentLength() + " ms=" + elapsed(started));
            handedOff = true;
            return result;
        } catch (Throwable error) {
            long elapsed = elapsed(started);
            if (!admission.accepting()) {
                traceFailure(sessionId, "503", elapsed, error);
                return Result.fixed(503, "proxy stopped", elapsed, false);
            }
            if (isTimeout(error)) {
                traceFailure(sessionId, "504", elapsed, error);
                return Result.fixed(504, "upstream timeout", elapsed, false);
            }
            boolean clientAbort = isClientAbort(error);
            traceFailure(sessionId, clientAbort ? "client-abort" : "502", elapsed, error);
            return Result.fixed(502, "proxy error", elapsed, clientAbort);
        } finally {
            if (!handedOff) {
                if (exchange != null) exchange.close();
                if (lease != null) lease.close();
            }
        }
    }

    private Result admissionFailure(String sessionId, ProxyAdmissionController.Status status, long started) {
        emit(sessionId, "M3U8_PROXY_SEGMENT_ADMISSION", "origin=local-proxy status=" + status);
        if (status == ProxyAdmissionController.Status.OVERLOADED) {
            return Result.fixed(429, "proxy queue full", elapsed(started), false);
        }
        return Result.fixed(503, status == ProxyAdmissionController.Status.QUEUE_TIMEOUT
                ? "proxy admission timeout" : "proxy admission stopped", elapsed(started), false);
    }

    private UpstreamExchange executeUpstreamWithRetry(String sessionId, String target,
                                                       Map<String, String> headers, long started) throws IOException {
        IOException lastError = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            UpstreamExchange exchange = new UpstreamExchange(transport.newCall(target, headers), sessionId);
            activeExchanges.add(exchange);
            try {
                exchange.setResponse(exchange.call.execute());
                if (exchange.closed.get()) throw new IOException("proxy stopped");
                return exchange;
            } catch (IOException error) {
                lastError = error;
                exchange.close();
                emit(sessionId, "M3U8_PROXY_SEGMENT_RETRY", "origin=local-proxy attempt=" + attempt
                        + " ms=" + elapsed(started) + " err=" + error.getClass().getSimpleName());
                if (!admission.accepting()) throw error;
            } catch (RuntimeException error) {
                exchange.close();
                throw error;
            } catch (Error error) {
                exchange.close();
                throw error;
            }
        }
        throw lastError == null ? new IOException("upstream execute failed") : lastError;
    }

    private long elapsed(long started) { return clock.elapsedRealtime() - started; }

    private void emit(String sessionId, String event, String detail) {
        try {
            trace.event(sessionId, event, detail);
        } catch (RuntimeException ignored) {
            // Observational tracing cannot change admission, status, or resource ownership.
        }
    }

    private void traceFailure(String sessionId, String status, long elapsedMs, Throwable error) {
        emit(sessionId, "M3U8_PROXY_SEGMENT_FAIL", "origin=local-proxy status=" + status + " ms="
                + elapsedMs + " err=" + (error == null ? "none" : error.getClass().getSimpleName()));
    }

    private static boolean hasRangeHeader(Map<String, String> headers) {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if ("range".equalsIgnoreCase(entry.getKey())
                    && entry.getValue() != null && entry.getValue().trim().length() > 0) {
                return true;
            }
        }
        return false;
    }

    private static void copyHeader(TransportResponse upstream, Map<String, String> target, String name) {
        String value = upstream.header(name);
        if (value != null && value.length() > 0) target.put(name, value);
    }

    private static boolean isTimeout(Throwable error) {
        while (error != null) {
            if (error instanceof InterruptedIOException) return true;
            error = error.getCause();
        }
        return false;
    }

    private static boolean isClientAbort(Throwable error) {
        while (error != null) {
            String message = error.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.US);
                if (lower.contains("broken pipe") || lower.contains("connection reset")
                        || lower.contains("socket closed")) return true;
            }
            error = error.getCause();
        }
        return false;
    }

    /** Stops admission and cancels/closes every active upstream exactly once. */
    @Override public void close() {
        admission.close();
        List<UpstreamExchange> exchanges;
        synchronized (activeExchanges) {
            exchanges = new ArrayList<>(activeExchanges);
        }
        for (UpstreamExchange exchange : exchanges) {
            try {
                exchange.close();
            } catch (Throwable error) {
                emit(exchange.sessionId, "M3U8_PROXY_CLOSE_ERROR", "err=" + error.getClass().getSimpleName());
            }
        }
    }

    private final class UpstreamExchange implements AutoCloseable {
        private final TransportCall call;
        private final String sessionId;
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile TransportResponse response;

        UpstreamExchange(TransportCall call, String sessionId) {
            if (call == null) throw new IllegalArgumentException("upstream call == null");
            this.call = call;
            this.sessionId = sessionId;
        }

        synchronized void setResponse(TransportResponse response) {
            this.response = response;
            if (closed.get() && response != null) closeResponse(response, sessionId);
        }

        TransportResponse response() { return response; }

        @Override public void close() {
            if (!closed.compareAndSet(false, true)) return;
            activeExchanges.remove(this);
            TransportResponse owned = response;
            if (owned != null) closeResponse(owned, sessionId);
            try {
                call.cancel();
            } catch (Throwable error) {
                emit(sessionId, "M3U8_PROXY_CLOSE_ERROR", "err=" + error.getClass().getSimpleName());
            }
        }
    }

    private void closeResponse(TransportResponse response, String sessionId) {
        try {
            response.close();
        } catch (Throwable error) {
            // Transport failure must not skip call.cancel/lease; retain a non-sensitive diagnostic.
            emit(sessionId, "M3U8_PROXY_CLOSE_ERROR", "err=" + error.getClass().getSimpleName());
        }
    }

    /** Close budget enforcement and ownership transfer shared with NanoHTTPD's downstream stream. */
    private static final class UpstreamInputStream extends FilterInputStream {
        private final UpstreamExchange exchange;
        private final ProxyAdmissionController.PermitLease lease;
        private final String sessionId;
        private final long streamBudgetMs;
        private final Clock clock;
        private final Trace trace;
        private final long started;
        private final AtomicBoolean closed = new AtomicBoolean();
        private boolean budgetExceeded;

        UpstreamInputStream(InputStream input, UpstreamExchange exchange,
                            ProxyAdmissionController.PermitLease lease, String sessionId,
                            long streamBudgetMs, Clock clock, Trace trace) {
            super(input);
            this.exchange = exchange;
            this.lease = lease;
            this.sessionId = sessionId;
            this.streamBudgetMs = streamBudgetMs;
            this.clock = clock;
            this.trace = trace;
            this.started = clock.elapsedRealtime();
        }

        @Override public int read() throws IOException {
            checkStreamBudget();
            return super.read();
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            checkStreamBudget();
            return super.read(bytes, offset, length);
        }

        private void checkStreamBudget() throws IOException {
            if (closed.get()) throw new IOException("proxy stream closed");
            if (budgetExceeded) throw new IOException("upstream stream budget exceeded");
            if (clock.elapsedRealtime() - started > streamBudgetMs) {
                budgetExceeded = true;
                try {
                    trace.event(sessionId, "M3U8_PROXY_SEGMENT_FAIL",
                            "origin=local-proxy status=stream-budget ms=" + streamBudgetMs);
                } catch (RuntimeException ignored) {
                    // Tracing cannot suppress the real budget terminal or close chain.
                }
                throw new IOException("upstream stream budget exceeded");
            }
        }

        @Override public void close() throws IOException {
            if (!closed.compareAndSet(false, true)) return;
            IOException failure = null;
            try {
                super.close();
            } catch (IOException error) {
                failure = error;
            } finally {
                try {
                    exchange.close();
                } finally {
                    lease.close();
                }
            }
            if (failure != null) throw failure;
        }
    }
}
