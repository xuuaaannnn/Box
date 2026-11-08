package com.github.tvbox.osc.core.player;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PreparingGuardCoreTest {
    @Test public void staleFirstFrameAndDestroyCannotRestoreANewerPreparingId() {
        List<Boolean> effects = new ArrayList<>();
        PreparingGuardCore guard = new PreparingGuardCore(effects::add);
        guard.enter("A");
        guard.switchSession("A", "B");
        guard.onRenderedFirstFrame("A");
        guard.leave("A");
        assertEquals(Arrays.asList(true), effects);
        assertTrue(guard.isPreparing("B"));
        guard.switchSession("B", "C");
        guard.leave("A");
        assertEquals(Arrays.asList(true), effects);
        guard.onRenderedFirstFrame("C");
        assertEquals(Arrays.asList(true, false), effects);
        assertEquals(0, guard.activeCount());
        guard.onRenderedFirstFrame("C");
        guard.leave("C");
        assertEquals(Arrays.asList(true, false), effects);
    }

    @Test public void lastLeaveRestoresAndDuplicateEnterDoesNotStack() {
        List<Boolean> effects = new ArrayList<>();
        PreparingGuardCore guard = new PreparingGuardCore(effects::add);
        guard.enter("A");
        guard.enter("A");
        guard.enter("B");
        guard.leave("A");
        assertEquals(Arrays.asList(true), effects);
        guard.onRenderedFirstFrame("B");
        assertEquals(Arrays.asList(true, false), effects);
    }

    @Test public void reentrantEffectCannotLeaveAppliedStateOppositeToActiveIds() {
        List<Boolean> effects = new ArrayList<>();
        PreparingGuardCore[] owner = new PreparingGuardCore[1];
        boolean[] reenter = {true};
        owner[0] = new PreparingGuardCore(pause -> {
            effects.add(pause);
            if (pause && reenter[0]) {
                reenter[0] = false;
                owner[0].onRenderedFirstFrame("A");
            }
        });
        owner[0].enter("A");
        assertEquals(Arrays.asList(true, false), effects);
        assertEquals(0, owner[0].activeCount());

        owner[0].enter("B");
        assertTrue(owner[0].isPreparing("B"));
        assertEquals("a new preparing ID must pause again after re-entrant restoration",
                Arrays.asList(true, false, true), effects);
    }

    @Test public void failedEffectIsRetriedWithoutBecomingASecondTruth() {
        AtomicInteger attempts = new AtomicInteger();
        List<Boolean> effects = new ArrayList<>();
        PreparingGuardCore guard = new PreparingGuardCore(pause -> {
            if (attempts.getAndIncrement() == 0) throw new IllegalStateException("fake effect");
            effects.add(pause);
        });
        guard.enter("A");
        assertEquals("IllegalStateException", guard.lastEffectError());
        guard.enter("A");
        assertEquals(Arrays.asList(true), effects);
        assertTrue(guard.isPreparing("A"));
        guard.onRenderedFirstFrame("A");
        assertEquals(Arrays.asList(true, false), effects);
        assertEquals("", guard.lastEffectError());
    }
}
