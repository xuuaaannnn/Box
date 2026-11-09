package com.github.tvbox.osc.core.player;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class BackgroundTaskGateTest {
    @Test public void cancelInvalidatesCallbacksAndNeverReplaysQueuedWork() {
        List<ExecutorService> closed = new ArrayList<>();
        AtomicInteger runs = new AtomicInteger();
        AtomicBoolean exclusive = new AtomicBoolean();
        BackgroundTaskGate gate = new BackgroundTaskGate(DirectExecutor::new,
                executor -> {
                    executor.shutdownNow();
                    closed.add(executor);
                }, exclusive::get);

        assertTrue(gate.begin());
        long old = gate.token();
        assertTrue(old > 0);
        assertTrue(gate.execute(runs::incrementAndGet));
        assertTrue(gate.accepts(old));
        gate.cancel();

        assertFalse(gate.accepts(old));
        assertFalse(gate.execute(runs::incrementAndGet));
        assertEquals(1, runs.get());
        assertEquals(1, closed.size());

        assertTrue(gate.begin());
        long current = gate.token();
        assertNotEquals(old, current);
        assertFalse(gate.accepts(old));
        assertTrue(gate.accepts(current));
        assertEquals("cancel already closed the old executor", 1, closed.size());
    }

    @Test public void exclusivityRejectsNewBatchesAndExistingTokens() {
        AtomicBoolean exclusive = new AtomicBoolean();
        BackgroundTaskGate gate = new BackgroundTaskGate(DirectExecutor::new,
                ExecutorService::shutdownNow, exclusive::get);
        assertTrue(gate.begin());
        long token = gate.token();

        exclusive.set(true);
        assertFalse(gate.accepts(token));
        assertFalse(gate.begin());
        assertFalse(gate.execute(() -> { }));

        exclusive.set(false);
        assertTrue(gate.begin());
        assertNotEquals(token, gate.token());
    }

    @Test public void tokensAreUniqueAcrossPages() {
        BackgroundTaskGate first = new BackgroundTaskGate(DirectExecutor::new,
                ExecutorService::shutdownNow, () -> false);
        BackgroundTaskGate second = new BackgroundTaskGate(DirectExecutor::new,
                ExecutorService::shutdownNow, () -> false);
        assertTrue(first.begin());
        assertTrue(second.begin());
        assertNotEquals(first.token(), second.token());
        assertFalse(first.accepts(second.token()));
        assertFalse(second.accepts(first.token()));
        first.cancel();
        second.cancel();
    }

    @Test public void rejectedSubmissionIsReportedWithoutRunningTask() {
        AtomicInteger runs = new AtomicInteger();
        BackgroundTaskGate gate = new BackgroundTaskGate(() -> {
            DirectExecutor executor = new DirectExecutor();
            executor.shutdown();
            return executor;
        }, ExecutorService::shutdownNow, () -> false);

        assertTrue(gate.begin());
        assertFalse(gate.execute(runs::incrementAndGet));
        assertEquals(0, runs.get());
        gate.cancel();
    }

    private static final class DirectExecutor extends AbstractExecutorService {
        private boolean shutdown;

        @Override public void shutdown() { shutdown = true; }
        @Override public List<Runnable> shutdownNow() {
            shutdown = true;
            return Collections.emptyList();
        }
        @Override public boolean isShutdown() { return shutdown; }
        @Override public boolean isTerminated() { return shutdown; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return shutdown; }
        @Override public void execute(Runnable command) {
            if (shutdown) throw new java.util.concurrent.RejectedExecutionException();
            command.run();
        }
    }
}
