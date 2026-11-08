package com.github.tvbox.osc.core.resource;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Timer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class JsResourceLifecycleTest {
    @Test public void closeSnapshotsOnlyOwnedLiveCallsAndRejectsLateRegistration() {
        JsResourceLifecycle lifecycle = new JsResourceLifecycle();
        Object a = new Object();
        Object b = new Object();
        Object late = new Object();
        assertTrue(lifecycle.register(a));
        assertTrue(lifecycle.register(b));
        lifecycle.finished(a);
        JsResourceLifecycle.ClosePlan first = lifecycle.close();
        assertEquals(Arrays.asList(b), first.calls());
        assertTrue(lifecycle.isClosed());
        assertFalse(lifecycle.register(late));
        assertTrue(lifecycle.close().calls().isEmpty());
    }

    @Test public void timerFailureStillShutsDownExecutorAndDestroysRuntimeOnOwner() throws Exception {
        List<String> order = new ArrayList<>();
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "quickjs-owner-fault-test"));
        class FaultTimer extends Timer {
            private boolean failCancel = true;
            FaultTimer() { super("quickjs-timer-fault-test", true); }
            final IllegalStateException failure = new IllegalStateException("injected timer failure");
            @Override public void cancel() {
                order.add("timer.cancel");
                if (failCancel) throw failure;
                super.cancel();
            }
            void finish() {
                failCancel = false;
                cancel();
            }
        }
        FaultTimer timer = new FaultTimer();
        AtomicReference<Throwable> escaped = new AtomicReference<>();
        try {
            executor.submit(() -> {
                try {
                    JsResourceLifecycle.closeOnOwningThread(timer, executor, () -> {
                        order.add("executor.shutdown.before.runtime");
                        order.add("runtime.destroy");
                    });
                } catch (Throwable error) {
                    escaped.set(error);
                }
            }).get();
            assertSame(timer.failure, escaped.get());
            assertEquals(Arrays.asList("timer.cancel", "executor.shutdown.before.runtime",
                    "runtime.destroy"), order);
            assertTrue(executor.isShutdown());
        } finally {
            executor.shutdownNow();
            timer.finish();
        }
    }

    @Test public void owningThreadOrderIsTimerExecutorRuntime() throws Exception {
        List<String> order = new ArrayList<>();
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "quickjs-owner-test"));
        Timer timer = new Timer("quickjs-timer-test", true) {
            @Override public void cancel() {
                order.add("timer.cancel");
                super.cancel();
            }
            @Override public int purge() {
                order.add("timer.purge");
                return super.purge();
            }
        };
        executor.submit(() -> JsResourceLifecycle.closeOnOwningThread(timer, executor, () -> {
            order.add("executor.shutdown.before.runtime");
            assertEquals("quickjs-owner-test", Thread.currentThread().getName());
            order.add("runtime.destroy");
        })).get();
        assertEquals(Arrays.asList("timer.cancel", "timer.purge", "executor.shutdown.before.runtime", "runtime.destroy"), order);
        assertTrue(executor.isShutdown());
        assertTrue(executor.awaitTermination(1, TimeUnit.SECONDS));
        assertTrue(executor.isTerminated());
    }
}
