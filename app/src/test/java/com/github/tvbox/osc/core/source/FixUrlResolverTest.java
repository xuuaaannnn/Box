package com.github.tvbox.osc.core.source;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FixUrlResolverTest {
    @Test public void immediateSuccessAndFailureFallbackPreserveValues() throws Exception {
        ExecutorService io = Executors.newSingleThreadExecutor();
        ExecutorService wait = Executors.newSingleThreadExecutor();
        ScheduledExecutorService timeout = Executors.newSingleThreadScheduledExecutor();
        FixUrlResolver resolver = new FixUrlResolver(io, wait, timeout, 1000, value -> {
            if (value.contains("fail")) throw new IllegalStateException("load failed");
            if (value.contains("empty")) return "";
            return "fixed";
        });
        try {
            AtomicInteger immediate = new AtomicInteger();
            resolver.resolve("inline", value -> {
                assertEquals("inline", value);
                immediate.incrementAndGet();
            });
            assertEquals(1, immediate.get());
            assertEquals("fixed", singleCallback(resolver, "http://ok"));
            assertEquals("http://fail", singleCallback(resolver, "http://fail"));
            assertEquals("http://empty", singleCallback(resolver, "http://empty"));
        } finally {
            resolver.close();
            io.shutdownNow();
        }
    }

    @Test public void fiveSecondContractUsesConfiguredDeadlineAndCancelsExactIoOnce() throws Exception {
        ExecutorService io = Executors.newSingleThreadExecutor();
        ExecutorService wait = Executors.newSingleThreadExecutor();
        ScheduledExecutorService timeout = Executors.newSingleThreadScheduledExecutor();
        AtomicBoolean interrupted = new AtomicBoolean();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch loaderRelease = new CountDownLatch(1);
        FixUrlResolver resolver = new FixUrlResolver(io, wait, timeout, 30, value -> {
            started.countDown();
            try {
                if (!loaderRelease.await(2, TimeUnit.SECONDS)) throw new AssertionError("loader gate timeout");
            } catch (InterruptedException expected) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
                throw expected;
            }
            return "late";
        });
        try {
            long begin = System.nanoTime();
            assertEquals("http://slow", singleCallback(resolver, "http://slow"));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
            assertTrue("deadline not applied: " + elapsedMs, elapsedMs < 1000);
            assertTrue(started.await(1, TimeUnit.SECONDS));
            awaitTrue(interrupted);
        } finally {
            loaderRelease.countDown();
            resolver.close();
            assertFalse("borrowed I/O pool must stay open", io.isShutdown());
            io.shutdownNow();
        }
        assertTrue(wait.isShutdown());
        assertTrue(timeout.isShutdown());
    }

    @Test public void closeSuppressesLateCallbackAndLeavesBorrowedPoolOpen() throws Exception {
        ExecutorService io = Executors.newSingleThreadExecutor();
        ExecutorService wait = Executors.newSingleThreadExecutor();
        ScheduledExecutorService timeout = Executors.newSingleThreadScheduledExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch loaderRelease = new CountDownLatch(1);
        FixUrlResolver resolver = new FixUrlResolver(io, wait, timeout, 5000, value -> {
            started.countDown();
            if (!loaderRelease.await(2, TimeUnit.SECONDS)) throw new AssertionError("loader gate timeout");
            return "late";
        });
        List<String> callbacks = new ArrayList<>();
        try {
            resolver.resolve("http://slow", callbacks::add);
            assertTrue(started.await(1, TimeUnit.SECONDS));
            resolver.close();
            assertTrue(callbacks.isEmpty());
            assertFalse(io.isShutdown());
            assertTrue(wait.isShutdown());
            assertTrue(timeout.isShutdown());
            resolver.resolve("inline-after-close", callbacks::add);
            assertTrue(callbacks.isEmpty());
        } finally {
            loaderRelease.countDown();
            resolver.close();
            io.shutdownNow();
        }
    }

    @Test public void closingConcurrentResolverADoesNotCancelBOrDeliverLateA() throws Exception {
        ExecutorService sharedIo = Executors.newFixedThreadPool(2);
        ExecutorService waitA = Executors.newSingleThreadExecutor();
        ExecutorService waitB = Executors.newSingleThreadExecutor();
        ScheduledExecutorService timeoutA = Executors.newSingleThreadScheduledExecutor();
        ScheduledExecutorService timeoutB = Executors.newSingleThreadScheduledExecutor();
        CountDownLatch slowStarted = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);
        CountDownLatch slowFinished = new CountDownLatch(1);
        FixUrlResolver a = new FixUrlResolver(sharedIo, waitA, timeoutA, 5000, value -> {
            if (value.contains("slow")) {
                slowStarted.countDown();
                boolean interrupted = false;
                try {
                    while (true) {
                        try {
                            if (!releaseSlow.await(2, TimeUnit.SECONDS)) throw new AssertionError("test gate timeout");
                            break;
                        } catch (InterruptedException ignored) {
                            interrupted = true;
                        }
                    }
                    if (interrupted) Thread.currentThread().interrupt();
                    return "late-A";
                } finally {
                    slowFinished.countDown();
                }
            }
            return "fixed-B";
        });
        FixUrlResolver b = new FixUrlResolver(sharedIo, waitB, timeoutB, 5000, value -> "fixed-B");
        List<String> aCallbacks = new ArrayList<>();
        try {
            a.resolve("http://slow-A", aCallbacks::add);
            assertTrue(slowStarted.await(1, TimeUnit.SECONDS));
            a.close();
            assertEquals("fixed-B", singleCallback(b, "http://fast-B"));
            releaseSlow.countDown();
            assertTrue(slowFinished.await(1, TimeUnit.SECONDS));
            assertTrue("late A must be dropped after close", aCallbacks.isEmpty());
            assertFalse("borrowed shared I/O must remain available to B", sharedIo.isShutdown());
        } finally {
            releaseSlow.countDown();
            a.close();
            b.close();
            sharedIo.shutdownNow();
        }
    }

    private static String singleCallback(FixUrlResolver resolver, String input) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        List<String> values = new ArrayList<>();
        resolver.resolve(input, value -> {
            values.add(value);
            done.countDown();
        });
        assertTrue("callback timeout", done.await(2, TimeUnit.SECONDS));
        assertEquals(1, values.size());
        return values.get(0);
    }

    private static void awaitTrue(AtomicBoolean value) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (!value.get() && System.nanoTime() < deadline) Thread.yield();
        assertTrue(value.get());
    }
}
