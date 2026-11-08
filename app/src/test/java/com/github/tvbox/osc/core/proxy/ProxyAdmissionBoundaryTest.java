package com.github.tvbox.osc.core.proxy;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Numeric poison, real contention and close/cancel probes for proxy admission. */
public class ProxyAdmissionBoundaryTest {
    @Test public void numericLimitsRejectPoisonAndZeroQueueIsAnExactBoundary() {
        for (int invalid : new int[]{0, -1, Integer.MIN_VALUE}) {
            try {
                new ProxyAdmissionController(invalid, 0);
                fail("invalid maxInFlight accepted: " + invalid);
            } catch (IllegalArgumentException expected) {
                // Required rejection.
            }
        }
        for (int invalid : new int[]{-1, Integer.MIN_VALUE}) {
            try {
                new ProxyAdmissionController(1, invalid);
                fail("invalid maxQueued accepted: " + invalid);
            } catch (IllegalArgumentException expected) {
                // Required rejection.
            }
        }
        ProxyAdmissionController controller = new ProxyAdmissionController(1, 0);
        for (long invalid : new long[]{-1L, Long.MIN_VALUE}) {
            try {
                controller.acquire(invalid);
                fail("negative queue wait accepted: " + invalid);
            } catch (IllegalArgumentException expected) {
                // Required rejection.
            }
        }
        ProxyAdmissionController.Admission first = controller.acquire(Long.MAX_VALUE);
        assertTrue(first.acquired());
        ProxyAdmissionController.Admission overflow = controller.acquire(0);
        assertEquals(ProxyAdmissionController.Status.OVERLOADED, overflow.status());
        assertNull(overflow.lease());
        first.lease().close();
        first.lease().close();
        assertEquals(1L, controller.releaseCount());
        controller.close();
    }

    @Test public void closeWakesAQueuedOwnerInsteadOfLeavingItUntilAnUnboundedWait() throws Exception {
        ProxyAdmissionController controller = new ProxyAdmissionController(1, 1);
        ProxyAdmissionController.Admission held = controller.acquire(0);
        assertTrue(held.acquired());
        AtomicReference<ProxyAdmissionController.Admission> result = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            started.countDown();
            result.set(controller.acquire(TimeUnit.MINUTES.toMillis(5)));
        }, "proxy-close-waiter");
        waiter.setDaemon(true);
        waiter.start();
        assertTrue(started.await(1, TimeUnit.SECONDS));
        awaitQueued(controller, 1);
        try {
            controller.close();
            controller.close();
            waiter.join(250);
            assertFalse("close must wake queued owners rather than wait five minutes", waiter.isAlive());
            assertEquals(ProxyAdmissionController.Status.STOPPED, result.get().status());
            assertEquals(0L, controller.releaseCount());
        } finally {
            waiter.interrupt();
            held.lease().close();
            held.lease().close();
            waiter.join(1000);
            controller.close();
        }
        assertEquals(1L, controller.releaseCount());
        assertEquals(0, controller.running());
        assertEquals(0, controller.queued());
    }

    @Test public void concurrentStressNeverExceedsCapsAndEveryAcquiredLeaseReleasesOnce() throws Exception {
        final int workers = 24;
        ProxyAdmissionController controller = new ProxyAdmissionController(2, 2);
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger acquired = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        AtomicInteger maxQueued = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread[] threads = new Thread[workers];
        for (int i = 0; i < workers; i++) {
            threads[i] = new Thread(() -> {
                ready.countDown();
                try {
                    assertTrue(start.await(1, TimeUnit.SECONDS));
                    ProxyAdmissionController.Admission admission = controller.acquire(30);
                    maxQueued.accumulateAndGet(controller.queued(), Math::max);
                    if (admission.acquired()) {
                        acquired.incrementAndGet();
                        maxRunning.accumulateAndGet(controller.running(), Math::max);
                        Thread.sleep(2);
                        admission.lease().close();
                        admission.lease().close();
                    }
                } catch (Throwable error) {
                    failure.compareAndSet(null, error);
                }
            }, "proxy-stress-" + i);
            threads[i].start();
        }
        assertTrue(ready.await(1, TimeUnit.SECONDS));
        start.countDown();
        for (Thread thread : threads) {
            thread.join(2000);
            assertFalse("worker did not terminate", thread.isAlive());
        }
        assertNull(failure.get());
        assertTrue("running cap exceeded: " + maxRunning.get(), maxRunning.get() <= 2);
        assertTrue("queue cap exceeded: " + maxQueued.get(), maxQueued.get() <= 2);
        assertTrue("test acquired no permits", acquired.get() > 0);
        assertEquals(acquired.get(), controller.releaseCount());
        assertEquals(0, controller.running());
        assertEquals(0, controller.queued());
        controller.close();
    }

    private static void awaitQueued(ProxyAdmissionController controller, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (controller.queued() != expected && System.nanoTime() < deadline) Thread.sleep(2);
        assertEquals(expected, controller.queued());
    }
}
