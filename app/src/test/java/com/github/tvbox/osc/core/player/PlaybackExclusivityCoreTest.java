package com.github.tvbox.osc.core.player;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PlaybackExclusivityCoreTest {
    @Test public void readinessDoesNotReleaseAndOnlyLastTeardownResumes() {
        List<Boolean> effects = new ArrayList<>();
        PlaybackExclusivityCore core = new PlaybackExclusivityCore(effects::add);

        core.enter("a");
        core.onPlaybackReady("a");
        core.onPlaybackReady("stale");
        assertTrue(core.isExclusive());
        assertEquals(Arrays.asList(true), effects);

        core.enter("b");
        core.leave("a");
        assertTrue(core.isExclusive());
        core.onPlaybackReady("b");
        assertTrue(core.isExclusive());
        core.leave("stale");
        assertTrue(core.isExclusive());
        core.leave("b");

        assertFalse(core.isExclusive());
        assertEquals(0, core.activeCount());
        assertEquals(Arrays.asList(true, false), effects);
    }

    @Test public void switchIsAtomicAndStaleFirstFrameCannotAffectNewSession() {
        List<Boolean> effects = new ArrayList<>();
        PlaybackExclusivityCore core = new PlaybackExclusivityCore(effects::add);
        core.enter("a");
        core.switchSession("a", "b");
        core.onPlaybackReady("a");
        core.leave("a");

        assertTrue(core.isExclusive());
        assertEquals(1, core.activeCount());
        assertEquals(Arrays.asList(true), effects);

        core.leave("b");
        assertFalse(core.isExclusive());
        assertEquals(Arrays.asList(true, false), effects);
    }

    @Test public void effectFailureIsRetriedAtNextBoundaryWithoutLosingSession() {
        int[] attempts = {0};
        List<Boolean> applied = new ArrayList<>();
        PlaybackExclusivityCore core = new PlaybackExclusivityCore(exclusive -> {
            attempts[0]++;
            if (attempts[0] == 1) throw new IllegalStateException("test");
            applied.add(exclusive);
        });

        core.enter("a");
        assertTrue(core.isExclusive());
        assertEquals("IllegalStateException", core.lastEffectError());
        core.onPlaybackReady("a");
        core.switchSession("a", "b");

        assertTrue(core.isExclusive());
        assertEquals(Arrays.asList(true), applied);
        assertEquals("", core.lastEffectError());
    }
}
