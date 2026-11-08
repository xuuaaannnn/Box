package com.github.tvbox.osc.core.parser;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Races that occur outside the polite already-registered-Call test path. */
public class ParserSessionAdversarialTest {
    @Test public void closeDuringTransportCallCreationCancelsOnlyTheLateCallExactlyOnce() throws Exception {
        ParserConfigSnapshot config = config();
        BlockingTransport transport = new BlockingTransport();
        List<ParserTerminal<String>> terminals = Collections.synchronizedList(new ArrayList<ParserTerminal<String>>());
        ParserSession<String> session = session("late-call", transport, config, 2000, terminals);
        ExecutorService caller = Executors.newSingleThreadExecutor();
        Future<ParserTerminal<String>> result = caller.submit(session::execute);
        try {
            assertTrue(transport.newCallEntered.await(1, TimeUnit.SECONDS));
            session.close();
            session.cancel();
            transport.returnCall.countDown();
            assertTrue(transport.call.cancelled.await(1, TimeUnit.SECONDS));
            assertEquals(ParserTerminal.Status.CANCELLED, result.get(1, TimeUnit.SECONDS).status());
            assertSame(result.get(), session.terminal());
            assertEquals(1, transport.call.cancelCount.get());
            assertEquals(0, transport.call.executeCount.get());
            assertTrue("a cancelled call must not manufacture a response", transport.responses.isEmpty());
            assertEquals(1, terminals.size());
            assertEquals(ParserTerminal.Status.CANCELLED, terminals.get(0).status());
        } finally {
            transport.returnCall.countDown();
            session.close();
            caller.shutdownNow();
        }
    }

    @Test public void decoderNullAndCloseFailureStillCloseEveryResponseAndEmitOneTerminal() {
        ParserConfigSnapshot config = config();
        BlockingTransport transport = new BlockingTransport();
        transport.gateCallCreation = false;
        transport.closeError = new IOException("close poison");
        List<ParserTerminal<String>> terminals = new ArrayList<>();
        ParserTransport.Request request = new ParserTransport.Request("decoder-null", "source", 1000, config,
                Arrays.asList(new ParserTransport.Endpoint("a", "https://a/", Collections.<String, String>emptyMap()),
                        new ParserTransport.Endpoint("b", "https://b/", Collections.<String, String>emptyMap())));
        ParserSession<String> session = new ParserSession<>(request, transport,
                (source, body, endpoint) -> null, count -> Executors.newFixedThreadPool(2),
                System::nanoTime, terminals::add);
        ParserTerminal<String> terminal = session.execute();
        assertEquals(ParserTerminal.Status.ERROR, terminal.status());
        assertEquals(2, transport.createdCount.get());
        assertEquals(2, transport.responses.size());
        for (int i = 0; i < transport.responses.size(); i++) {
            FakeResponse response = transport.responses.get(i);
            assertEquals("response=" + i + " terminal=" + terminal.status()
                    + " error=" + terminal.errorClass(), 1, response.closeCount.get());
        }
        assertEquals(1, terminals.size());
        assertSame(terminal, terminals.get(0));
        session.close();
        assertEquals(1, terminals.size());
    }

    @Test public void requestDeadlineRejectsNegativeAndZeroLongPoison() {
        ParserConfigSnapshot config = config();
        List<ParserTransport.Endpoint> endpoints = Collections.singletonList(
                new ParserTransport.Endpoint("p", "https://p/", Collections.<String, String>emptyMap()));
        for (long invalid : new long[]{0L, -1L, Long.MIN_VALUE}) {
            try {
                new ParserTransport.Request("bad-deadline", "source", invalid, config, endpoints);
                fail("invalid deadline accepted: " + invalid);
            } catch (IllegalArgumentException expected) {
                // Required rejection; Java's long API cannot receive NaN or fractional values.
            }
        }
        assertEquals(1L, new ParserTransport.Request("deadline-B", "source", 1,
                config, endpoints).deadlineMs());
        assertEquals(2L, new ParserTransport.Request("deadline-B-plus-1", "source", 2,
                config, endpoints).deadlineMs());
        ParserTransport.Request largest = new ParserTransport.Request(
                "largest-deadline", "source", Long.MAX_VALUE, config, endpoints);
        assertEquals(Long.MAX_VALUE, largest.deadlineMs());
    }

    private static ParserConfigSnapshot config() {
        return new ParserConfigSnapshot(1, Collections.singletonList(
                new ParserConfigSnapshot.Definition("p", 1, "https://p/", "https://p/?",
                        Collections.singletonList("__proto__"))));
    }

    private static ParserSession<String> session(String id, BlockingTransport transport,
                                                  ParserConfigSnapshot config, long deadline,
                                                  List<ParserTerminal<String>> terminals) {
        ParserTransport.Request request = new ParserTransport.Request(id, "source", deadline, config,
                Collections.singletonList(new ParserTransport.Endpoint("p", "https://p/",
                        Collections.<String, String>emptyMap())));
        return new ParserSession<>(request, transport, (source, body, endpoint) -> "decoded:" + body,
                count -> Executors.newSingleThreadExecutor(), System::nanoTime, terminals::add);
    }

    private static final class BlockingTransport implements ParserTransport {
        final CountDownLatch newCallEntered = new CountDownLatch(1);
        final CountDownLatch returnCall = new CountDownLatch(1);
        final AtomicInteger createdCount = new AtomicInteger();
        final List<FakeResponse> responses = Collections.synchronizedList(new ArrayList<FakeResponse>());
        volatile boolean gateCallCreation = true;
        volatile IOException closeError;
        volatile FakeCall call;

        @Override public TransportCall newCall(Endpoint endpoint, String sourceUrl) {
            createdCount.incrementAndGet();
            call = new FakeCall(this);
            newCallEntered.countDown();
            if (gateCallCreation) {
                boolean interrupted = false;
                while (true) {
                    try {
                        if (!returnCall.await(2, TimeUnit.SECONDS)) throw new AssertionError("test gate timeout");
                        break;
                    } catch (InterruptedException ignored) {
                        // Model a native/transport boundary that does not promptly honor interruption.
                        interrupted = true;
                    }
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
            return call;
        }
    }

    private static final class FakeCall implements ParserTransport.TransportCall {
        final BlockingTransport owner;
        final AtomicInteger cancelCount = new AtomicInteger();
        final AtomicInteger executeCount = new AtomicInteger();
        final CountDownLatch cancelled = new CountDownLatch(1);
        FakeCall(BlockingTransport owner) {
            this.owner = owner;
        }

        @Override public ParserTransport.TransportResponse execute() {
            executeCount.incrementAndGet();
            FakeResponse response = new FakeResponse();
            response.closeError = owner.closeError;
            owner.responses.add(response);
            return response;
        }

        @Override public void cancel() {
            cancelCount.incrementAndGet();
            cancelled.countDown();
        }
    }

    private static final class FakeResponse implements ParserTransport.TransportResponse {
        final AtomicInteger closeCount = new AtomicInteger();
        volatile IOException closeError;
        @Override public int statusCode() { return 200; }
        @Override public String readBodyUtf8() { return "body"; }
        @Override public void close() throws IOException {
            closeCount.incrementAndGet();
            if (closeError != null) throw closeError;
        }
    }
}
