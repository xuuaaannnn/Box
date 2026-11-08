package com.github.tvbox.osc.core.parser;

import org.junit.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Deterministic dependency-fault probes for the request-owned parser boundary. */
public class ParserSessionDependencyFaultTest {
    @Test public void settlementClockFailureCannotEscapeWithoutTerminalOrSkipResourceCleanup() throws Exception {
        ParserConfigSnapshot config = new ParserConfigSnapshot(1, Collections.singletonList(
                new ParserConfigSnapshot.Definition("p", 1, "https://p/", "https://p/?",
                        Collections.singletonList("f"))));
        FaultClock clock = new FaultClock();
        FakeResponse response = new FakeResponse();
        FakeCall call = new FakeCall(response);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        AtomicInteger terminalCallbacks = new AtomicInteger();
        ParserTransport.Request request = new ParserTransport.Request("clock-fault", "source", 1000,
                config, Collections.singletonList(new ParserTransport.Endpoint("p", "https://p/?",
                Collections.<String, String>emptyMap())));
        ParserSession<String> session = new ParserSession<>(request,
                (endpoint, sourceUrl) -> call,
                (sourceUrl, body, endpoint) -> {
                    clock.fail = true;
                    return "decoded";
                }, count -> executor, clock, terminal -> terminalCallbacks.incrementAndGet());
        Throwable escaped = null;
        ParserTerminal<String> terminalAfterExecute;
        int callbacksAfterExecute;
        try {
            try {
                session.execute();
            } catch (Throwable error) {
                escaped = error;
            }
            terminalAfterExecute = session.terminal();
            callbacksAfterExecute = terminalCallbacks.get();

            assertNull("clock fault escaped execute; terminal=" + terminalAfterExecute
                    + ", callbacks=" + callbacksAfterExecute, escaped);
            assertNotNull("a dependency fault must still produce the sole terminal", terminalAfterExecute);
            assertEquals(1, callbacksAfterExecute);
            assertEquals(1, response.closeCount.get());
            assertTrue("request executor was not shut down", executor.isShutdown());
        } finally {
            clock.fail = false;
            session.close();
            executor.shutdownNow();
        }
    }

    private static final class FaultClock implements ParserTransport.Clock {
        volatile boolean fail;
        @Override public long nanoTime() {
            if (fail) throw new IllegalStateException("injected settlement clock fault");
            return 0L;
        }
    }

    private static final class FakeCall implements ParserTransport.TransportCall {
        private final ParserTransport.TransportResponse response;
        FakeCall(ParserTransport.TransportResponse response) { this.response = response; }
        @Override public ParserTransport.TransportResponse execute() { return response; }
        @Override public void cancel() { }
    }

    private static final class FakeResponse implements ParserTransport.TransportResponse {
        final AtomicInteger closeCount = new AtomicInteger();
        @Override public int statusCode() { return 200; }
        @Override public String readBodyUtf8() throws IOException { return "body"; }
        @Override public void close() { closeCount.incrementAndGet(); }
    }
}
