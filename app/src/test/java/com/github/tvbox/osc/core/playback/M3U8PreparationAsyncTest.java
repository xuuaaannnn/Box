package com.github.tvbox.osc.core.playback;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class M3U8PreparationAsyncTest {
    @Test public void conversionRunsOffCallerAndQueueHasExplicitBackpressure() throws Exception {
        BoundedPreparationQueue queue = new BoundedPreparationQueue("test-m3u8", 1);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        List<String> events = Collections.synchronizedList(new ArrayList<String>());
        String caller = Thread.currentThread().getName();
        try {
            assertTrue(queue.submit(() -> true, () -> {
                started.countDown();
                release.await(2, TimeUnit.SECONDS);
                assertFalse(Thread.currentThread().getName().equals(caller));
                return "A";
            }, callback("ready-A", events, done)));
            assertTrue(started.await(1, TimeUnit.SECONDS));
            assertTrue(queue.submit(() -> true, () -> "B", callback("ready-B", events, done)));
            assertFalse(queue.submit(() -> true, () -> "C", new BoundedPreparationQueue.Callback<String>() {
                @Override public void onReady(String value) { events.add("unexpected"); }
                @Override public void onDropped(String reason) { events.add(reason); }
            }));
            assertTrue(queue.queued() <= 1);
            assertTrue(queue.activeCount() <= 1);
            release.countDown();
            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertEquals("[QUEUE_FULL, ready-A, ready-B]", events.toString());
        } finally {
            release.countDown();
            queue.close();
        }
    }

    @Test public void closeLinearizesBeforeReadyDeliveryEvenAfterFinalActiveCheck() throws Exception {
        BoundedPreparationQueue queue = new BoundedPreparationQueue("test-close-race", 1);
        CountDownLatch finalActiveCheck = new CountDownLatch(1);
        CountDownLatch closeReturned = new CountDownLatch(1);
        CountDownLatch delivered = new CountDownLatch(1);
        AtomicInteger activeCalls = new AtomicInteger();
        List<String> events = Collections.synchronizedList(new ArrayList<String>());
        BoundedPreparationQueue.Active active = () -> {
            if (activeCalls.incrementAndGet() == 2) {
                finalActiveCheck.countDown();
                boolean interrupted = false;
                while (true) {
                    try {
                        if (closeReturned.await(2, TimeUnit.SECONDS)) break;
                        throw new AssertionError("close did not return");
                    } catch (InterruptedException expected) {
                        interrupted = true; // close() interrupts running work; keep the race deterministic.
                    }
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
            return true;
        };
        try {
            assertTrue(queue.submit(active, () -> "A", new BoundedPreparationQueue.Callback<String>() {
                @Override public void onReady(String value) {
                    events.add("ready");
                    delivered.countDown();
                }
                @Override public void onDropped(String reason) {
                    events.add(reason);
                    delivered.countDown();
                }
            }));
            assertTrue(finalActiveCheck.await(1, TimeUnit.SECONDS));
            queue.close();
            closeReturned.countDown();
            assertTrue(delivered.await(2, TimeUnit.SECONDS));
            assertEquals("no ready callback may be delivered after close returns", "[CLOSED]", events.toString());
        } finally {
            closeReturned.countDown();
            queue.close();
        }
    }

    @Test public void staleResultIsDroppedInsteadOfPublished() throws Exception {
        BoundedPreparationQueue queue = new BoundedPreparationQueue("test-stale-m3u8", 1);
        AtomicBoolean active = new AtomicBoolean(true);
        CountDownLatch dropped = new CountDownLatch(1);
        List<String> events = new ArrayList<>();
        try {
            queue.submit(active::get, () -> {
                active.set(false); // A -> B while CPU conversion is running
                return "A";
            }, new BoundedPreparationQueue.Callback<String>() {
                @Override public void onReady(String value) { events.add("unexpected"); }
                @Override public void onDropped(String reason) {
                    events.add(reason);
                    dropped.countDown();
                }
            });
            assertTrue(dropped.await(2, TimeUnit.SECONDS));
            assertEquals("[STALE]", events.toString());
        } finally {
            queue.close();
        }
    }

    @Test public void closeBetweenFinalActiveCheckAndCallbackCannotDeliverReady() throws Exception {
        BoundedPreparationQueue queue = new BoundedPreparationQueue("test-close-race-m3u8", 1);
        AtomicInteger activeCalls = new AtomicInteger();
        CountDownLatch finalCheckEntered = new CountDownLatch(1);
        CountDownLatch finishFinalCheck = new CountDownLatch(1);
        CountDownLatch delivered = new CountDownLatch(1);
        List<String> events = Collections.synchronizedList(new ArrayList<String>());
        try {
            assertTrue(queue.submit(() -> {
                int call = activeCalls.incrementAndGet();
                if (call == 2) {
                    finalCheckEntered.countDown();
                    boolean interrupted = false;
                    while (true) {
                        try {
                            if (!finishFinalCheck.await(2, TimeUnit.SECONDS)) throw new AssertionError("test gate timeout");
                            break;
                        } catch (InterruptedException ignored) {
                            // Model conversion/native code that finishes despite shutdownNow interruption.
                            interrupted = true;
                        }
                    }
                    if (interrupted) Thread.currentThread().interrupt();
                }
                return true;
            }, () -> "stale-A", new BoundedPreparationQueue.Callback<String>() {
                @Override public void onReady(String value) {
                    events.add("READY");
                    delivered.countDown();
                }
                @Override public void onDropped(String reason) {
                    events.add(reason);
                    delivered.countDown();
                }
            }));
            assertTrue(finalCheckEntered.await(1, TimeUnit.SECONDS));
            queue.close();
            assertTrue(events.isEmpty());
            finishFinalCheck.countDown();
            assertTrue(delivered.await(1, TimeUnit.SECONDS));
            assertEquals("a closed queue must drop rather than invoke onReady", "[CLOSED]", events.toString());
        } finally {
            finishFinalCheck.countDown();
            queue.close();
        }
    }

    @Test public void synchronousWorkThrowHasExactlyOneErrorTerminal() throws Exception {
        BoundedPreparationQueue queue = new BoundedPreparationQueue("test-throw-m3u8", 1);
        CountDownLatch delivered = new CountDownLatch(1);
        List<String> events = new ArrayList<>();
        final IllegalStateException original = new IllegalStateException("sync-poison");
        try {
            assertTrue(queue.submit(() -> true, () -> {
                throw original;
            }, new BoundedPreparationQueue.Callback<String>() {
                @Override public void onReady(String value) { events.add("unexpected"); }
                @Override public void onDropped(String reason) {
                    events.add(reason);
                    delivered.countDown();
                }
            }));
            assertTrue(delivered.await(1, TimeUnit.SECONDS));
            assertEquals("[IllegalStateException]", events.toString());
            queue.close();
            queue.close();
            assertEquals(1, events.size());
        } finally {
            queue.close();
        }
    }

    @Test public void closeBetweenFinalActivityCheckAndCallbackCannotPublishReady() throws Exception {
        BoundedPreparationQueue queue = new BoundedPreparationQueue("test-close-race-m3u8", 1);
        AtomicBoolean active = new AtomicBoolean(true);
        AtomicInteger checks = new AtomicInteger();
        CountDownLatch finalCheckEntered = new CountDownLatch(1);
        CountDownLatch releaseFinalCheck = new CountDownLatch(1);
        CountDownLatch delivered = new CountDownLatch(1);
        List<String> events = Collections.synchronizedList(new ArrayList<String>());
        try {
            assertTrue(queue.submit(() -> {
                boolean wasActive = active.get();
                if (checks.incrementAndGet() == 2) {
                    finalCheckEntered.countDown();
                    try {
                        releaseFinalCheck.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        // close() interrupts the worker; preserve the captured pre-close value to
                        // deterministically exercise the check-then-callback settlement crack.
                        Thread.currentThread().interrupt();
                    }
                }
                return wasActive;
            }, () -> "A", new BoundedPreparationQueue.Callback<String>() {
                @Override public void onReady(String value) {
                    events.add("ready:" + value);
                    delivered.countDown();
                }
                @Override public void onDropped(String reason) {
                    events.add(reason);
                    delivered.countDown();
                }
            }));
            assertTrue(finalCheckEntered.await(1, TimeUnit.SECONDS));
            active.set(false);
            queue.close();
            releaseFinalCheck.countDown();
            assertTrue(delivered.await(2, TimeUnit.SECONDS));
            assertEquals("a closed/stale preparation must deliver CLOSED, never onReady",
                    "[CLOSED]", events.toString());
        } finally {
            releaseFinalCheck.countDown();
            queue.close();
        }
    }

    private static BoundedPreparationQueue.Callback<String> callback(String event, List<String> events,
                                                                       CountDownLatch done) {
        return new BoundedPreparationQueue.Callback<String>() {
            @Override public void onReady(String value) {
                events.add(event);
                done.countDown();
            }
            @Override public void onDropped(String reason) {
                events.add(reason);
                done.countDown();
            }
        };
    }
}
