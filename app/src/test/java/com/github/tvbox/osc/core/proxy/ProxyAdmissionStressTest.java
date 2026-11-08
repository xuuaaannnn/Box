package com.github.tvbox.osc.core.proxy;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ProxyAdmissionStressTest {
    @Test public void runningAndQueueAreBoundedAndLeaseReleasesExactlyOnce() throws Exception {
        ProxyAdmissionController controller = new ProxyAdmissionController(1, 1);
        ProxyAdmissionController.Admission first = controller.acquire(0);
        assertTrue(first.acquired());
        AtomicReference<ProxyAdmissionController.Admission> queuedResult = new AtomicReference<>();
        CountDownLatch queued = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            queued.countDown();
            queuedResult.set(controller.acquire(500));
        });
        waiter.start();
        assertTrue(queued.await(1, TimeUnit.SECONDS));
        awaitQueued(controller, 1);
        assertEquals(ProxyAdmissionController.Status.OVERLOADED, controller.acquire(0).status());
        assertEquals(1, controller.running());
        assertEquals(1, controller.queued());
        first.lease().close();
        first.lease().close();
        waiter.join(1000);
        assertFalse(waiter.isAlive());
        assertTrue(queuedResult.get().acquired());
        assertEquals(1, controller.releaseCount());
        queuedResult.get().lease().close();
        queuedResult.get().lease().close();
        assertEquals(2, controller.releaseCount());
        assertEquals(0, controller.running());
        assertEquals(0, controller.queued());
        controller.close();
        assertEquals(ProxyAdmissionController.Status.STOPPED, controller.acquire(0).status());
    }

    @Test public void queueTimeoutStopAndInterruptHaveDistinctOutcomesWithoutLeaks() throws Exception {
        ProxyAdmissionController timeoutController = new ProxyAdmissionController(1, 1);
        ProxyAdmissionController.Admission held = timeoutController.acquire(0);
        assertEquals(ProxyAdmissionController.Status.QUEUE_TIMEOUT, timeoutController.acquire(20).status());
        assertEquals(0, timeoutController.releaseCount());
        held.lease().close();
        assertEquals(1, timeoutController.releaseCount());
        timeoutController.close();

        ProxyAdmissionController stopController = new ProxyAdmissionController(1, 1);
        ProxyAdmissionController.Admission stopHeld = stopController.acquire(0);
        AtomicReference<ProxyAdmissionController.Admission> stopped = new AtomicReference<>();
        Thread stopWaiter = new Thread(() -> stopped.set(stopController.acquire(500)));
        stopWaiter.start();
        awaitQueued(stopController, 1);
        stopController.close();
        stopWaiter.join(1000);
        assertEquals(ProxyAdmissionController.Status.STOPPED, stopped.get().status());
        stopHeld.lease().close();
        assertEquals(1, stopController.releaseCount());

        ProxyAdmissionController cancelController = new ProxyAdmissionController(1, 1);
        ProxyAdmissionController.Admission cancelHeld = cancelController.acquire(0);
        AtomicReference<ProxyAdmissionController.Admission> cancelled = new AtomicReference<>();
        Thread cancelWaiter = new Thread(() -> cancelled.set(cancelController.acquire(500)));
        cancelWaiter.start();
        awaitQueued(cancelController, 1);
        cancelWaiter.interrupt();
        cancelWaiter.join(1000);
        assertEquals(ProxyAdmissionController.Status.CANCELLED, cancelled.get().status());
        cancelHeld.lease().close();
        cancelHeld.lease().close();
        assertEquals(1, cancelController.releaseCount());
        cancelController.close();
    }

    @Test public void seededReferenceModelConservesPermitsAfterEveryTransition() {
        final long seed = 0x5eed1234L;
        final int capacity = 3;
        Random random = new Random(seed);
        ProxyAdmissionController controller = new ProxyAdmissionController(capacity, 2);
        List<ProxyAdmissionController.PermitLease> active = new ArrayList<>();
        List<ProxyAdmissionController.PermitLease> retired = new ArrayList<>();
        StringBuilder trace = new StringBuilder("seed=").append(seed).append('\n');
        int expectedReleases = 0;
        int acquisitions = 0;
        int fullRejections = 0;
        try {
            for (int step = 0; step < 300; step++) {
                int command = random.nextInt(10);
                if (command < 4 || active.isEmpty() && retired.isEmpty()) {
                    ProxyAdmissionController.Admission admission = controller.acquire(0);
                    trace.append(step).append(":acquire:").append(admission.status()).append('\n');
                    if (active.size() < capacity) {
                        assertTrue(trace.toString(), admission.acquired());
                        active.add(admission.lease());
                        acquisitions++;
                    } else {
                        assertEquals(trace.toString(), ProxyAdmissionController.Status.QUEUE_TIMEOUT,
                                admission.status());
                        fullRejections++;
                    }
                } else if (!active.isEmpty() && (command < 8 || retired.isEmpty())) {
                    int index = random.nextInt(active.size());
                    ProxyAdmissionController.PermitLease lease = active.remove(index);
                    lease.close();
                    retired.add(lease);
                    expectedReleases++;
                    trace.append(step).append(":close:").append(index).append('\n');
                } else {
                    int index = random.nextInt(retired.size());
                    retired.get(index).close();
                    trace.append(step).append(":duplicateClose:").append(index).append('\n');
                }
                assertEquals(trace.toString(), active.size(), controller.running());
                assertEquals(trace.toString(), 0, controller.queued());
                assertEquals(trace.toString(), expectedReleases, controller.releaseCount());
                assertTrue(trace.toString(), controller.running() >= 0 && controller.running() <= capacity);
                assertTrue(trace.toString(), controller.releaseCount() <= acquisitions);
            }
            assertTrue(trace.toString(), acquisitions > capacity);
            assertTrue("capacity+1 transition was never exercised\n" + trace, fullRejections > 0);
        } finally {
            for (ProxyAdmissionController.PermitLease lease : active) lease.close();
            controller.close();
        }
    }

    @Test public void successErrorTimeoutCancelAndDisconnectOwnersReleaseOnePermit() {
        for (String outcome : new String[]{"success", "error", "timeout", "cancel", "client-disconnect"}) {
            ProxyAdmissionController controller = new ProxyAdmissionController(2, 2);
            ProxyAdmissionController.Admission admission = controller.acquire(0);
            AtomicInteger upstreamClosed = new AtomicInteger();
            try {
                if ("error".equals(outcome)) throw new IllegalStateException("fake upstream error");
                if ("timeout".equals(outcome)) throw new java.io.InterruptedIOException("fake timeout");
                if ("cancel".equals(outcome)) Thread.currentThread().interrupt();
                if ("client-disconnect".equals(outcome)) upstreamClosed.incrementAndGet();
            } catch (Exception expected) {
                assertFalse(expected.getMessage().isEmpty());
            } finally {
                upstreamClosed.incrementAndGet();
                admission.lease().close();
                admission.lease().close();
                Thread.interrupted();
            }
            assertEquals(outcome, 1, controller.releaseCount());
            assertTrue(outcome, upstreamClosed.get() >= 1);
            controller.close();
        }
    }

    @Test public void fourThousandRequestBurstRejectsWithoutUnboundedQueueOrPermitLeak() throws Exception {
        ProxyAdmissionController controller = new ProxyAdmissionController(1, 8);
        ProxyAdmissionController.Admission held = controller.acquire(0);
        assertTrue(held.acquired());
        int waiterCount = 8;
        CountDownLatch ready = new CountDownLatch(waiterCount);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(waiterCount);
        AtomicInteger failures = new AtomicInteger();
        AtomicReference<Throwable> uncaught = new AtomicReference<>();
        Thread[] waiters = new Thread[waiterCount];
        for (int i = 0; i < waiterCount; i++) {
            waiters[i] = new Thread(() -> {
                ready.countDown();
                try {
                    if (!start.await(1, TimeUnit.SECONDS)) throw new AssertionError("start gate timeout");
                    ProxyAdmissionController.Admission admission = controller.acquire(2000);
                    if (!admission.acquired()) {
                        failures.incrementAndGet();
                        return;
                    }
                    admission.lease().close();
                    admission.lease().close();
                } catch (Throwable error) {
                    uncaught.compareAndSet(null, error);
                } finally {
                    done.countDown();
                }
            }, "proxy-burst-waiter-" + i);
            waiters[i].start();
        }
        try {
            assertTrue(ready.await(1, TimeUnit.SECONDS));
            start.countDown();
            awaitQueued(controller, waiterCount);
            for (int request = 0; request < 4000; request++) {
                assertEquals(ProxyAdmissionController.Status.OVERLOADED, controller.acquire(0).status());
            }
            assertEquals(1, controller.running());
            assertEquals(waiterCount, controller.queued());

            held.lease().close();
            assertTrue(done.await(3, TimeUnit.SECONDS));
            for (Thread waiter : waiters) waiter.join(1000);
            assertNull(uncaught.get());
            assertEquals(0, failures.get());
            assertEquals(waiterCount + 1L, controller.releaseCount());
            assertEquals(0, controller.running());
            assertEquals(0, controller.queued());
        } finally {
            start.countDown();
            held.lease().close();
            controller.close();
            for (Thread waiter : waiters) waiter.join(2100);
        }
    }

    private static void awaitQueued(ProxyAdmissionController controller, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (controller.queued() != expected && System.nanoTime() < deadline) Thread.yield();
        assertEquals(expected, controller.queued());
    }
}
