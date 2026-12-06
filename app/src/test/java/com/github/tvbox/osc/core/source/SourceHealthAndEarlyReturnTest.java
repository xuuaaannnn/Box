package com.github.tvbox.osc.core.source;

import org.junit.Test;

import java.io.File;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SourceHealthAndEarlyReturnTest {

    @Test
    public void sourceHealthScoresDecaysCircuitBreaksAndPersistsAtomically() throws Exception {
        SourceHealthStore store = new SourceHealthStore();
        long t0 = 1_000_000L;

        store.recordSuccess("fast", "w1", 0.8d, 1080, t0);
        store.recordSuccess("fast", "w1", 1.0d, 1080, t0 + 1000L);
        store.recordFailure("bad", "w1", t0);
        store.recordFailure("bad", "w1", t0 + 100L);
        assertFalse(store.isCircuitOpen("bad", t0 + 200L));
        store.recordFailure("bad", "w1", t0 + 300L);
        assertTrue("3 failures must open circuit", store.isCircuitOpen("bad", t0 + 1_000L));
        // Repeated checks while open must NOT extend cooldown
        assertTrue(store.isCircuitOpen("bad", t0 + 20_000L));
        assertFalse("Circuit must close after 30s cooldown", store.isCircuitOpen("bad", t0 + 30_500L));

        assertTrue(store.score("fast", "w1", t0 + 2_000L) > store.score("bad", "w1", t0 + 2_000L));

        // Healthy filtering excludes open-circuit source while keeping healthy ones
        store.recordFailure("bad", "w1", t0 + 40_000L);
        store.recordFailure("bad", "w1", t0 + 40_100L);
        store.recordFailure("bad", "w1", t0 + 40_200L);
        List<String> selected = store.selectHealthyOrFallback(Arrays.asList("bad", "fast", "neutral"), "w1", t0 + 41_000L);
        assertEquals(Arrays.asList("fast", "neutral"), selected);

        // 30-day decay moves score halfway back to neutral 0.50
        double freshScore = store.score("fast", null, t0 + 1000L);
        double decayedScore = store.score("fast", null, t0 + 1000L + 30L * 86_400_000L);
        assertEquals((freshScore + 0.50d) / 2.0d, decayedScore, 0.01d);

        // Atomic save + reload roundtrip
        File tmp = File.createTempFile("source-health-test", ".dat");
        try {
            store.saveAtomic(tmp);
            SourceHealthStore reloaded = new SourceHealthStore();
            reloaded.load(tmp);
            assertEquals(store.score("fast", "w1", t0 + 2_000L), reloaded.score("fast", "w1", t0 + 2_000L), 0.001d);
        } finally {
            tmp.delete();
        }
    }

    @Test
    public void earlyReturnCoordinatorTriggersGraceWindowAndAllCompleteFlush() {
        EarlyReturnSearchCoordinator coord = new EarlyReturnSearchCoordinator(4, 1_200L);
        assertEquals(-1L, coord.onSourceCompleted(0, 100L));
        assertEquals(1_200L, coord.onSourceCompleted(5, 200L));
        assertEquals(-1L, coord.onSourceCompleted(2, 500L));
        assertTrue(coord.markEarlyFlushed());
        assertFalse(coord.markEarlyFlushed());
        assertEquals(0L, coord.onSourceCompleted(1, 2_000L));
        assertTrue(coord.isAllCompleted());
        assertEquals(8, coord.hitCount());
    }
}
