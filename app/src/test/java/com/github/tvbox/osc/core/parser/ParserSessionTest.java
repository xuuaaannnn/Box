package com.github.tvbox.osc.core.parser;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class ParserSessionTest {
    private final ParserTransport.Clock clock = System::nanoTime;
    private final ParserTransport.ExecutorFactory executors = count ->
            Executors.newFixedThreadPool(Math.max(1, Math.min(4, count)));

    @Test public void concurrentSessionsCancelOnlyTheirOwnCallsAndFutures() throws Exception {
        ParserConfigSnapshot config = config(1);
        FakeTransport aTransport = new FakeTransport();
        FakeTransport bTransport = new FakeTransport();
        aTransport.defaultResponse = new FakeResponse(200, "a", null);
        bTransport.defaultResponse = new FakeResponse(200, "b", null);
        List<ParserTerminal<String>> aTerminals = new ArrayList<>();
        ParserSession<String> a = session("A", aTransport, config, 2000, aTerminals);
        ParserSession<String> b = session("B", bTransport, config, 2000, new ArrayList<ParserTerminal<String>>());
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Future<ParserTerminal<String>> af = callers.submit(a::execute);
            java.util.concurrent.Future<ParserTerminal<String>> bf = callers.submit(b::execute);
            assertTrue(aTransport.created.await(1, TimeUnit.SECONDS));
            assertTrue(bTransport.created.await(1, TimeUnit.SECONDS));
            a.close();
            a.close();
            assertEquals(ParserTerminal.Status.CANCELLED, af.get(1, TimeUnit.SECONDS).status());
            assertEquals(1, aTransport.call.cancelCount.get());
            assertEquals(0, bTransport.call.cancelCount.get());
            assertEquals(1, aTerminals.size());

            bTransport.release.countDown();
            ParserTerminal<String> bt = bf.get(1, TimeUnit.SECONDS);
            assertEquals(ParserTerminal.Status.SUCCEEDED, bt.status());
            assertEquals("decoded:b", bt.value());
            assertEquals(1, bTransport.defaultResponse.closeCount.get());
            assertEquals(0, a.cleanupErrors().size());
        } finally {
            aTransport.release.countDown();
            bTransport.release.countDown();
            a.close();
            b.close();
            callers.shutdownNow();
        }
    }

    @Test public void successErrorTimeoutAndCancelHaveExactlyOneTerminalAndCloseResponses() throws Exception {
        ParserConfigSnapshot config = config(2);
        FakeTransport successTransport = new FakeTransport();
        successTransport.gateExecution = false;
        successTransport.defaultResponse = new FakeResponse(200, "ok", null);
        ParserSession<String> success = session("success", successTransport, config, 1000,
                new ArrayList<ParserTerminal<String>>());
        assertEquals(ParserTerminal.Status.SUCCEEDED, success.execute().status());
        assertEquals(1, successTransport.defaultResponse.closeCount.get());

        FakeTransport readErrorTransport = new FakeTransport();
        readErrorTransport.gateExecution = false;
        readErrorTransport.defaultResponse = new FakeResponse(200, null, new IOException("read"));
        ParserSession<String> readError = session("read-error", readErrorTransport, config, 1000,
                new ArrayList<ParserTerminal<String>>());
        assertEquals(ParserTerminal.Status.ERROR, readError.execute().status());
        assertEquals(1, readErrorTransport.defaultResponse.closeCount.get());

        FakeTransport statusTransport = new FakeTransport();
        statusTransport.gateExecution = false;
        statusTransport.defaultResponse = new FakeResponse(503, "ignored", null);
        ParserSession<String> badStatus = session("bad-status", statusTransport, config, 1000,
                new ArrayList<ParserTerminal<String>>());
        assertEquals(ParserTerminal.Status.ERROR, badStatus.execute().status());
        assertEquals(1, statusTransport.defaultResponse.closeCount.get());

        FakeTransport timeoutTransport = new FakeTransport();
        timeoutTransport.defaultResponse = new FakeResponse(200, "late", null);
        ParserSession<String> timeout = session("timeout", timeoutTransport, config, 40,
                new ArrayList<ParserTerminal<String>>());
        assertEquals(ParserTerminal.Status.TIMED_OUT, timeout.execute().status());
        assertEquals(1, timeoutTransport.call.cancelCount.get());
        ParserTerminal<String> terminal = timeout.terminal();
        timeout.close();
        timeout.cancel();
        assertSame(terminal, timeout.terminal());
        timeoutTransport.release.countDown();

        FakeTransport cancelTransport = new FakeTransport();
        ParserSession<String> cancel = session("cancel-before-register", cancelTransport, config, 1000,
                new ArrayList<ParserTerminal<String>>());
        cancel.close();
        assertEquals(ParserTerminal.Status.CANCELLED, cancel.execute().status());
        assertEquals(0, cancelTransport.createdCount.get());
    }

    @Test public void configReloadRetiresOldSessionAndPublishesOneCompleteSnapshot() throws Exception {
        ParserConfigSnapshot oldConfig = config(10);
        ParserConfigStore store = new ParserConfigStore();
        store.publish(oldConfig);
        FakeTransport transport = new FakeTransport();
        transport.defaultResponse = new FakeResponse(200, "stale", null);
        List<ParserTerminal<String>> terminals = new ArrayList<>();
        ParserSession<String> old = session("old", transport, oldConfig, 2000, terminals);
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<ParserTerminal<String>> result = caller.submit(old::execute);
            assertTrue(transport.created.await(1, TimeUnit.SECONDS));
            ParserConfigSnapshot next = new ParserConfigSnapshot(11, Arrays.asList(
                    new ParserConfigSnapshot.Definition("new", 1, "https://new/", "https://new/?",
                            Collections.singletonList("flag"))));
            store.publish(next);
            assertEquals(ParserTerminal.Status.CANCELLED, result.get(1, TimeUnit.SECONDS).status());
            assertEquals(1, terminals.size());
            assertFalse(oldConfig.isActive());
            assertTrue(next.isActive());
            assertEquals(Collections.singletonList("new"), next.configs().get("flag"));
            assertEquals("https://new/?", next.selection("flag").jsonJx().get("new"));
            assertTrue(next.selection("missing").webJx().isEmpty());
            transport.release.countDown();
        } finally {
            transport.release.countDown();
            old.close();
            caller.shutdownNow();
        }
    }

    @Test public void selectionIsDetachedFromCallerAndBetweenReads() {
        List<String> flags = new ArrayList<>(Collections.singletonList("f"));
        ParserConfigSnapshot snapshot = new ParserConfigSnapshot(3, Collections.singletonList(
                new ParserConfigSnapshot.Definition("p", 1, "https://p/", "https://p/?", flags)));
        flags.clear();
        ParserConfigSnapshot.Selection first = snapshot.selection("f");
        first.jsonJx().put("hostile", "mutation");
        assertFalse(snapshot.selection("f").jsonJx().containsKey("hostile"));
        assertEquals(Collections.singletonList("p"), snapshot.configs().get("f"));
        try {
            snapshot.configs().get("f").add("hostile");
            throw new AssertionError("configs must be immutable");
        } catch (UnsupportedOperationException expected) {
            // Expected structural immutability at the public boundary.
        }
    }

    private ParserConfigSnapshot config(long revision) {
        return new ParserConfigSnapshot(revision, Collections.singletonList(
                new ParserConfigSnapshot.Definition("p", 1, "https://p/", "https://p/?",
                        Collections.singletonList("f"))));
    }

    private ParserSession<String> session(String id, FakeTransport transport, ParserConfigSnapshot config,
                                          long timeoutMs, List<ParserTerminal<String>> terminals) {
        ParserTransport.Request request = new ParserTransport.Request(id, "source", timeoutMs, config,
                Collections.singletonList(new ParserTransport.Endpoint("p", "https://p/?",
                        Collections.<String, String>emptyMap())));
        return new ParserSession<>(request, transport,
                (source, body, endpoint) -> body == null ? null : "decoded:" + body,
                executors, clock, terminals::add);
    }

    private static final class FakeTransport implements ParserTransport {
        final CountDownLatch created = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger createdCount = new AtomicInteger();
        volatile FakeResponse defaultResponse = new FakeResponse(200, "value", null);
        volatile boolean gateExecution = true;
        volatile FakeCall call;

        @Override public TransportCall newCall(Endpoint endpoint, String sourceUrl) {
            createdCount.incrementAndGet();
            call = new FakeCall(this);
            return call;
        }
    }

    private static final class FakeCall implements ParserTransport.TransportCall {
        final FakeTransport owner;
        final AtomicInteger cancelCount = new AtomicInteger();
        FakeCall(FakeTransport owner) { this.owner = owner; }

        @Override public ParserTransport.TransportResponse execute() throws IOException {
            owner.created.countDown();
            if (owner.gateExecution) {
                try {
                    if (!owner.release.await(2, TimeUnit.SECONDS)) throw new IOException("fake wait timeout");
                } catch (InterruptedException interrupted) {
                    // Deliberately ignore interruption: production cancellation must cancel the exact Call too.
                }
            }
            return owner.defaultResponse;
        }

        @Override public void cancel() { cancelCount.incrementAndGet(); }
    }

    private static final class FakeResponse implements ParserTransport.TransportResponse {
        final int status;
        final String body;
        final IOException readError;
        final AtomicInteger closeCount = new AtomicInteger();
        FakeResponse(int status, String body, IOException readError) {
            this.status = status;
            this.body = body;
            this.readError = readError;
        }
        @Override public int statusCode() { return status; }
        @Override public String readBodyUtf8() throws IOException {
            if (readError != null) throw readError;
            return body;
        }
        @Override public void close() { closeCount.incrementAndGet(); }
    }
}
