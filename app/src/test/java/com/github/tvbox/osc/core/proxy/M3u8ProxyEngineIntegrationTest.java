package com.github.tvbox.osc.core.proxy;

import com.github.tvbox.osc.server.M3u8ProxyEngine;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Adapter-level terminal/ownership proof for the exact engine called by RemoteServer. */
public class M3u8ProxyEngineIntegrationTest {
    @Test public void successHandsOffThenClosesDownstreamResponseCallAndPermitExactlyOnce() throws Exception {
        ScriptedTransport transport = new ScriptedTransport(Behavior.SUCCESS);
        Fixture fixture = new Fixture(transport, 1, 0, 250);
        Map<String, String> headers = new HashMap<>();
        headers.put("Range", "bytes=2-5");
        headers.put("Referer", "https://private.example/referer");
        M3u8ProxyEngine.Result result = fixture.engine.open("opaque-session", "https://upstream/seg.ts?sig=a%2Bb", headers);
        assertTrue(result.isUpstreamStream());
        assertEquals(206, result.statusCode());
        assertEquals("bytes 2-5/6", result.header("Content-Range"));
        assertEquals("video/mp2t", result.contentType());
        assertEquals(0, fixture.admission.releaseCount());
        FakeCall call = transport.calls.get(0);
        FakeResponse response = call.response;
        assertEquals("https://upstream/seg.ts?sig=a%2Bb", transport.targets.get(0));
        assertEquals(headers, transport.headers.get(0));
        assertFalse(transport.headers.get(0) == headers);
        assertArrayEquals("data".getBytes(StandardCharsets.UTF_8), readFully(result.stream()));

        result.stream().close();
        result.stream().close();
        assertEquals(1, response.body.stream.closeCount.get());
        assertEquals(1, response.closeCount.get());
        assertEquals(1, call.cancelCount.get());
        assertEquals(1L, fixture.admission.releaseCount());
        fixture.engine.close();
        assertEquals(1, response.closeCount.get());
        assertEquals(1, call.cancelCount.get());
        assertEquals(1L, fixture.admission.releaseCount());
        assertFalse(fixture.trace.joined().contains("private.example"));
        assertFalse(fixture.trace.joined().contains("sig=a%2Bb"));
    }

    @Test public void upstreamErrorTimeoutAndRuntimeFailureHaveDistinctStatusAndExactCleanup() throws Exception {
        Fixture error = new Fixture(new ScriptedTransport(Behavior.HTTP_ERROR), 1, 0, 250);
        M3u8ProxyEngine.Result errorResult = error.engine.open("s", "https://upstream/error", Collections.<String, String>emptyMap());
        assertFalse(errorResult.isUpstreamStream());
        assertEquals(503, errorResult.statusCode());
        assertEquals("upstream error", errorResult.message());
        assertTerminalCleanup(error.transport, 1, error.admission, 1);

        Fixture timeout = new Fixture(new ScriptedTransport(Behavior.TIMEOUT, Behavior.TIMEOUT), 1, 0, 250);
        M3u8ProxyEngine.Result timeoutResult = timeout.engine.open("s", "https://upstream/timeout", Collections.<String, String>emptyMap());
        assertEquals(504, timeoutResult.statusCode());
        assertEquals("upstream timeout", timeoutResult.message());
        assertTerminalCleanup(timeout.transport, 2, timeout.admission, 1);

        Fixture runtime = new Fixture(new ScriptedTransport(Behavior.RUNTIME), 1, 0, 250);
        M3u8ProxyEngine.Result runtimeResult = runtime.engine.open("s", "https://upstream/runtime", Collections.<String, String>emptyMap());
        assertEquals(502, runtimeResult.statusCode());
        assertTerminalCleanup(runtime.transport, 1, runtime.admission, 1);
        error.engine.close();
        timeout.engine.close();
        runtime.engine.close();
    }

    @Test public void closeCancelsBlockedCallAndReturnsStoppedWithoutSecondAttempt() throws Exception {
        ScriptedTransport transport = new ScriptedTransport(Behavior.BLOCK, Behavior.SUCCESS);
        Fixture fixture = new Fixture(transport, 1, 0, 250);
        AtomicReference<M3u8ProxyEngine.Result> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread opener = new Thread(() -> {
            try {
                result.set(fixture.engine.open("s", "https://upstream/cancel", Collections.<String, String>emptyMap()));
            } catch (Throwable error) {
                failure.set(error);
            }
        }, "proxy-engine-cancel-test");
        opener.start();
        assertTrue(transport.callsCreated.await(1, TimeUnit.SECONDS));
        assertTrue(transport.calls.get(0).executeEntered.await(1, TimeUnit.SECONDS));
        fixture.engine.close();
        opener.join(1000);
        assertFalse(opener.isAlive());
        assertNull(failure.get());
        assertEquals(503, result.get().statusCode());
        assertEquals("proxy stopped", result.get().message());
        assertEquals(1, transport.calls.size());
        assertTerminalCleanup(transport, 1, fixture.admission, 1);
    }

    @Test public void clientDisconnectClosesHandedOffOwnersAndTransportAbortIsExplicit() throws Exception {
        Fixture disconnect = new Fixture(new ScriptedTransport(Behavior.SUCCESS), 1, 0, 250);
        M3u8ProxyEngine.Result opened = disconnect.engine.open("s", "https://upstream/disconnect", Collections.<String, String>emptyMap());
        assertTrue(opened.isUpstreamStream());
        opened.stream().close(); // NanoHTTPD downstream disconnect/close before consuming the body.
        opened.stream().close();
        assertTerminalCleanup(disconnect.transport, 1, disconnect.admission, 1);
        disconnect.engine.close();

        Fixture abort = new Fixture(new ScriptedTransport(Behavior.CLIENT_ABORT, Behavior.CLIENT_ABORT), 1, 0, 250);
        M3u8ProxyEngine.Result aborted = abort.engine.open("s", "https://upstream/abort", Collections.<String, String>emptyMap());
        assertEquals(502, aborted.statusCode());
        assertTrue(aborted.clientAbort());
        assertTerminalCleanup(abort.transport, 2, abort.admission, 1);
        abort.engine.close();
    }

    @Test public void overloadAndQueueTimeoutMapTo429And503WithoutTouchingTransport() throws Exception {
        ProxyAdmissionController overloadedAdmission = new ProxyAdmissionController(1, 0);
        ProxyAdmissionController.Admission held = overloadedAdmission.acquire(0);
        ScriptedTransport noCalls = new ScriptedTransport(Behavior.SUCCESS);
        Fixture overloaded = new Fixture(noCalls, overloadedAdmission, 250);
        M3u8ProxyEngine.Result full = overloaded.engine.open("s", "https://upstream/full", Collections.<String, String>emptyMap());
        assertEquals(429, full.statusCode());
        assertEquals("proxy queue full", full.message());
        assertEquals(0, noCalls.calls.size());
        held.lease().close();
        overloaded.engine.close();

        ProxyAdmissionController timeoutAdmission = new ProxyAdmissionController(1, 1);
        ProxyAdmissionController.Admission timeoutHeld = timeoutAdmission.acquire(0);
        Fixture queueTimeout = new Fixture(new ScriptedTransport(Behavior.SUCCESS), timeoutAdmission, 5);
        M3u8ProxyEngine.Result timedOut = queueTimeout.engine.open("s", "https://upstream/queued", Collections.<String, String>emptyMap());
        assertEquals(503, timedOut.statusCode());
        assertEquals("proxy admission timeout", timedOut.message());
        assertEquals(0, queueTimeout.transport.calls.size());
        timeoutHeld.lease().close();
        queueTimeout.engine.close();
    }

    @Test public void closeFaultsCannotSkipCancelOrPermitAndStreamBudgetStays4500() throws Exception {
        ScriptedTransport transport = new ScriptedTransport(Behavior.SUCCESS);
        Fixture fixture = new Fixture(transport, 1, 0, 250);
        M3u8ProxyEngine.Result result = fixture.engine.open("s", "https://upstream/faults", Collections.<String, String>emptyMap());
        FakeCall call = transport.calls.get(0);
        call.response.closeFailure = new IOException("response close poison");
        call.response.body.stream.closeFailure = new IOException("downstream close poison");
        call.cancelFailure = new IllegalStateException("cancel poison");
        IOException closeFailure = null;
        try {
            result.stream().close();
        } catch (IOException expected) {
            closeFailure = expected;
        }
        assertEquals("downstream close poison", closeFailure.getMessage());
        result.stream().close();
        assertEquals(1, call.response.closeCount.get());
        assertEquals(1, call.cancelCount.get());
        assertEquals(1L, fixture.admission.releaseCount());

        Fixture budget = new Fixture(new ScriptedTransport(Behavior.SUCCESS), 1, 0, 250);
        M3u8ProxyEngine.Result streamed = budget.engine.open("s", "https://upstream/budget", Collections.<String, String>emptyMap());
        budget.clock.now = 4500;
        assertEquals(0, streamed.stream().read(new byte[1], 0, 0));
        budget.clock.now = 4501;
        try {
            streamed.stream().read();
            throw new AssertionError("4501ms must exceed the unchanged 4500ms stream budget");
        } catch (IOException expected) {
            assertEquals("upstream stream budget exceeded", expected.getMessage());
        } finally {
            streamed.stream().close();
            budget.engine.close();
            fixture.engine.close();
        }
    }

    private static void assertTerminalCleanup(ScriptedTransport transport, int expectedCalls,
                                               ProxyAdmissionController admission, long expectedReleases) {
        assertEquals(expectedCalls, transport.calls.size());
        for (FakeCall call : transport.calls) {
            assertEquals(1, call.cancelCount.get());
            if (call.response != null) assertEquals(1, call.response.closeCount.get());
        }
        assertEquals(expectedReleases, admission.releaseCount());
        assertEquals(0, admission.running());
        assertEquals(0, admission.queued());
    }

    private static byte[] readFully(InputStream input) throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[16];
        int read;
        while ((read = input.read(buffer)) >= 0) output.write(buffer, 0, read);
        return output.toByteArray();
    }

    private enum Behavior { SUCCESS, HTTP_ERROR, TIMEOUT, RUNTIME, BLOCK, CLIENT_ABORT }

    private static final class Fixture {
        final ProxyAdmissionController admission;
        final ScriptedTransport transport;
        final FakeClock clock = new FakeClock();
        final FakeTrace trace = new FakeTrace();
        final M3u8ProxyEngine engine;
        Fixture(ScriptedTransport transport, int inFlight, int queued, long waitMs) {
            this(transport, new ProxyAdmissionController(inFlight, queued), waitMs);
        }
        Fixture(ScriptedTransport transport, ProxyAdmissionController admission, long waitMs) {
            this.transport = transport;
            this.admission = admission;
            this.engine = new M3u8ProxyEngine(2, 4500, waitMs, admission, transport, clock, trace);
        }
    }

    private static final class FakeClock implements M3u8ProxyEngine.Clock {
        volatile long now;
        @Override public long elapsedRealtime() { return now; }
    }

    private static final class FakeTrace implements M3u8ProxyEngine.Trace {
        final List<String> events = Collections.synchronizedList(new ArrayList<String>());
        @Override public void event(String sessionId, String event, String detail) { events.add(event + " " + detail); }
        String joined() { return events.toString(); }
    }

    private static final class ScriptedTransport implements M3u8ProxyEngine.Transport {
        final Deque<Behavior> behaviors;
        final List<FakeCall> calls = Collections.synchronizedList(new ArrayList<FakeCall>());
        final List<String> targets = Collections.synchronizedList(new ArrayList<String>());
        final List<Map<String, String>> headers = Collections.synchronizedList(new ArrayList<Map<String, String>>());
        final CountDownLatch callsCreated = new CountDownLatch(1);
        ScriptedTransport(Behavior... behaviors) { this.behaviors = new ArrayDeque<>(Arrays.asList(behaviors)); }
        @Override public M3u8ProxyEngine.TransportCall newCall(String target, Map<String, String> requestHeaders) {
            if (behaviors.isEmpty()) throw new AssertionError("unexpected extra upstream attempt");
            FakeCall call = new FakeCall(behaviors.removeFirst());
            targets.add(target);
            headers.add(new HashMap<>(requestHeaders));
            calls.add(call);
            callsCreated.countDown();
            return call;
        }
    }

    private static final class FakeCall implements M3u8ProxyEngine.TransportCall {
        final Behavior behavior;
        final AtomicInteger cancelCount = new AtomicInteger();
        final CountDownLatch executeEntered = new CountDownLatch(1);
        final CountDownLatch releaseExecute = new CountDownLatch(1);
        volatile FakeResponse response;
        volatile RuntimeException cancelFailure;
        FakeCall(Behavior behavior) { this.behavior = behavior; }
        @Override public M3u8ProxyEngine.TransportResponse execute() throws IOException {
            executeEntered.countDown();
            if (behavior == Behavior.BLOCK) {
                try {
                    if (!releaseExecute.await(2, TimeUnit.SECONDS)) throw new AssertionError("cancel gate timeout");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                throw new IOException("cancelled");
            }
            if (behavior == Behavior.TIMEOUT) throw new InterruptedIOException("timeout");
            if (behavior == Behavior.RUNTIME) throw new IllegalStateException("runtime poison");
            if (behavior == Behavior.CLIENT_ABORT) throw new IOException("broken pipe");
            response = new FakeResponse(behavior == Behavior.HTTP_ERROR ? 503 : 206,
                    behavior != Behavior.HTTP_ERROR);
            return response;
        }
        @Override public void cancel() {
            cancelCount.incrementAndGet();
            releaseExecute.countDown();
            if (cancelFailure != null) throw cancelFailure;
        }
    }

    private static final class FakeResponse implements M3u8ProxyEngine.TransportResponse {
        final int code;
        final boolean successful;
        final FakeBody body = new FakeBody();
        final AtomicInteger closeCount = new AtomicInteger();
        volatile IOException closeFailure;
        FakeResponse(int code, boolean successful) { this.code = code; this.successful = successful; }
        @Override public int code() { return code; }
        @Override public boolean isSuccessful() { return successful; }
        @Override public M3u8ProxyEngine.TransportBody body() { return body; }
        @Override public String header(String name) {
            if ("Content-Range".equals(name)) return "bytes 2-5/6";
            if ("Cookie".equals(name) || "Referer".equals(name)) throw new AssertionError("sensitive response header requested");
            return null;
        }
        @Override public void close() throws IOException {
            closeCount.incrementAndGet();
            if (closeFailure != null) throw closeFailure;
        }
    }

    private static final class FakeBody implements M3u8ProxyEngine.TransportBody {
        final FakeInputStream stream = new FakeInputStream("data".getBytes(StandardCharsets.UTF_8));
        @Override public String contentType() { return "video/mp2t"; }
        @Override public long contentLength() { return 4L; }
        @Override public InputStream byteStream() { return stream; }
    }

    private static final class FakeInputStream extends ByteArrayInputStream {
        final AtomicInteger closeCount = new AtomicInteger();
        volatile IOException closeFailure;
        FakeInputStream(byte[] bytes) { super(bytes); }
        @Override public void close() throws IOException {
            closeCount.incrementAndGet();
            super.close();
            if (closeFailure != null) throw closeFailure;
        }
    }
}
