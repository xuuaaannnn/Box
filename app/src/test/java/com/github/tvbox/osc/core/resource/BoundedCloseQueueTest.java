package com.github.tvbox.osc.core.resource;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class BoundedCloseQueueTest {
    @Test public void saturationKeepsOwnershipAndSingleWorkerRetriesInFifoOrder() throws Exception {
        List<String> closed = new ArrayList<>();
        java.util.Set<String> threads = new java.util.HashSet<>();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger errors = new AtomicInteger();
        BoundedCloseQueue queue = new BoundedCloseQueue(1, (handle, error) -> errors.incrementAndGet());
        try {
            BoundedCloseQueue.CloseHandle first = queue.submit(() -> {
                synchronized (threads) { threads.add(Thread.currentThread().getName()); }
                firstStarted.countDown();
                if (!releaseFirst.await(1, TimeUnit.SECONDS)) throw new IllegalStateException("test gate timeout");
                synchronized (closed) { closed.add("first"); }
            });
            assertTrue(firstStarted.await(1, TimeUnit.SECONDS));
            BoundedCloseQueue.CloseHandle second = queue.submit(() -> {
                synchronized (threads) { threads.add(Thread.currentThread().getName()); }
                synchronized (closed) { closed.add("second"); }
            });
            BoundedCloseQueue.CloseHandle third = queue.submit(() -> {
                synchronized (threads) { threads.add(Thread.currentThread().getName()); }
                synchronized (closed) { closed.add("third"); }
            });
            assertEquals(BoundedCloseQueue.Status.QUEUE_FULL, third.status());
            assertFalse(third.isClosed());
            assertEquals(1, queue.queuedCount());
            releaseFirst.countDown();
            awaitClosed(second);
            assertEquals(BoundedCloseQueue.Status.QUEUED, queue.retry(third));
            assertEquals(BoundedCloseQueue.Status.CLOSED, queue.retry(second));
            awaitClosed(third);
            awaitClosed(first);
            assertEquals(Arrays.asList("first", "second", "third"), closed);
            assertEquals(1, threads.size());
            assertEquals(0, errors.get());
        } finally {
            releaseFirst.countDown();
            queue.close();
        }
        assertFalse(queue.workerAlive());
    }

    @Test public void diagnosticFailureCannotAbandonAcceptedCloseOwners() throws Exception {
        AtomicInteger closedActions = new AtomicInteger();
        BoundedCloseQueue queue = new BoundedCloseQueue(1, (handle, error) -> {
            throw new IllegalStateException("diagnostic listener failed");
        });
        queue.submit(() -> {
            closedActions.incrementAndGet();
            throw new IllegalStateException("resource close failed");
        });
        BoundedCloseQueue.CloseHandle acceptedBehindFailure = queue.submit(closedActions::incrementAndGet);
        queue.close();
        assertEquals("every accepted owner must be closed exactly once", 2, closedActions.get());
        assertTrue(acceptedBehindFailure.isClosed());
        assertFalse(queue.workerAlive());
    }

    @Test public void closeDrainsAcceptedWorkAndRejectsNewOwnerWithoutClosingIt() throws Exception {
        AtomicInteger actionCalls = new AtomicInteger();
        BoundedCloseQueue queue = new BoundedCloseQueue(1, null);
        BoundedCloseQueue.CloseHandle accepted = queue.submit(actionCalls::incrementAndGet);
        queue.close();
        awaitClosed(accepted);
        assertEquals(1, actionCalls.get());
        BoundedCloseQueue.CloseHandle rejected = queue.submit(actionCalls::incrementAndGet);
        assertEquals(BoundedCloseQueue.Status.REJECTED, rejected.status());
        assertEquals(BoundedCloseQueue.Status.REJECTED, queue.retry(rejected));
        assertEquals(1, actionCalls.get());
    }

    @Test public void closeFailureIsObservableAndDoesNotSkipTheNextAcceptedOwner() throws Exception {
        List<String> events = new ArrayList<>();
        IllegalStateException original = new IllegalStateException("close-poison");
        BoundedCloseQueue queue = new BoundedCloseQueue(1, (handle, error) -> {
            assertSame(original, error);
            events.add("error");
        });
        try {
            BoundedCloseQueue.CloseHandle failed = queue.submit(() -> {
                events.add("first");
                throw original;
            });
            BoundedCloseQueue.CloseHandle next = queue.submit(() -> events.add("second"));
            awaitClosed(failed);
            awaitClosed(next);
            assertSame(original, failed.error());
            assertTrue(failed.isClosed());
            assertEquals(Arrays.asList("first", "error", "second"), events);
        } finally {
            queue.close();
        }
        assertFalse(queue.workerAlive());
    }

    @Test public void throwingErrorListenerCannotKillConsumerAndAbandonAcceptedClose() throws Exception {
        AtomicInteger listenerCalls = new AtomicInteger();
        AtomicInteger secondClosed = new AtomicInteger();
        BoundedCloseQueue queue = new BoundedCloseQueue(2, (handle, error) -> {
            listenerCalls.incrementAndGet();
            throw new IllegalStateException("injected error listener fault");
        });
        try {
            BoundedCloseQueue.CloseHandle first = queue.submit(() -> {
                throw new Exception("injected close failure");
            });
            BoundedCloseQueue.CloseHandle second = queue.submit(secondClosed::incrementAndGet);
            queue.close();

            assertTrue(first.isClosed());
            assertEquals(1, listenerCalls.get());
            assertTrue("accepted successor was abandoned when the error listener threw", second.isClosed());
            assertEquals(1, secondClosed.get());
            assertFalse(queue.workerAlive());
        } finally {
            queue.close();
        }
    }

    private static void awaitClosed(BoundedCloseQueue.CloseHandle handle) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!handle.isClosed() && System.nanoTime() < deadline) Thread.yield();
        assertTrue("close timed out", handle.isClosed());
    }
}
