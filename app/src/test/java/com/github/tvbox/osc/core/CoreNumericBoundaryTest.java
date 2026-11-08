package com.github.tvbox.osc.core;

import com.github.tvbox.osc.core.playback.BoundedPreparationQueue;
import com.github.tvbox.osc.core.playback.PlaybackGeneration;
import com.github.tvbox.osc.core.playback.PlaybackTriggerTimeline;
import com.github.tvbox.osc.core.resource.BoundedCloseQueue;
import com.github.tvbox.osc.core.source.FixUrlResolver;

import org.junit.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Typed Java scalar boundaries; NaN/fractional string poisons live in M3U8Test. */
public class CoreNumericBoundaryTest {
    @Test public void queueAndTimelineCapacitiesRejectZeroNegativeAndMinPoison() throws Exception {
        for (int invalid : new int[]{0, -1, Integer.MIN_VALUE}) {
            assertInvalidCapacity(invalid, () -> new BoundedCloseQueue(invalid, null));
            assertInvalidCapacity(invalid, () -> new BoundedPreparationQueue("numeric-boundary", invalid));
            assertInvalidCapacity(invalid, () -> new PlaybackTriggerTimeline(invalid));
        }
        PlaybackTriggerTimeline timeline = new PlaybackTriggerTimeline(1);
        for (long invalid : new long[]{-1L, Long.MIN_VALUE}) {
            try {
                timeline.start("session-0001", "detail-click", invalid);
                fail("negative monotonic origin accepted: " + invalid);
            } catch (IllegalArgumentException expected) {
                // Required rejection.
            }
        }
        timeline.start("session-0001", "detail-click", Long.MAX_VALUE);
        assertEquals(" trigger=detail-click sinceTriggerMs=0",
                timeline.timing("session-0001", "PLAY_INIT", Long.MAX_VALUE));
    }

    @Test public void playbackSequenceAndFixUrlDeadlinesRejectPoisonAndAcceptLongMax() {
        for (long invalid : new long[]{0L, -1L, Long.MIN_VALUE}) {
            try {
                new PlaybackGeneration("activity", invalid, "sequence-token-0001");
                fail("invalid playback sequence accepted: " + invalid);
            } catch (IllegalArgumentException expected) {
                // Required rejection.
            }
        }
        assertEquals(Long.MAX_VALUE,
                new PlaybackGeneration("activity", Long.MAX_VALUE, "sequence-token-0001").sequence());

        ExecutorService io = Executors.newSingleThreadExecutor();
        ExecutorService wait = Executors.newSingleThreadExecutor();
        ScheduledExecutorService timeout = Executors.newSingleThreadScheduledExecutor();
        try {
            for (long invalid : new long[]{0L, -1L, Long.MIN_VALUE}) {
                try {
                    new FixUrlResolver(io, wait, timeout, invalid, value -> value);
                    fail("invalid FIXURL timeout accepted: " + invalid);
                } catch (IllegalArgumentException expected) {
                    // Required rejection.
                }
            }
            FixUrlResolver largest = new FixUrlResolver(io, wait, timeout, Long.MAX_VALUE, value -> value);
            largest.close();
            largest.close();
            assertTrue(wait.isShutdown());
            assertTrue(timeout.isShutdown());
            assertFalse("borrowed I/O executor must not be closed", io.isShutdown());
        } finally {
            wait.shutdownNow();
            timeout.shutdownNow();
            io.shutdownNow();
        }
    }

    private static void assertInvalidCapacity(int invalid, Runnable constructor) {
        try {
            constructor.run();
            fail("invalid numeric capacity accepted: " + invalid);
        } catch (IllegalArgumentException expected) {
            // Required rejection; typed integral APIs cannot receive NaN or fractional values.
        }
    }
}
