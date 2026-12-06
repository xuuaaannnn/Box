package com.github.tvbox.osc.core.playback;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PlaybackSessionStateTest {

    @Test
    public void escalatesRetryThenSwitchesLineAndTriggersContinuityOnce() {
        PlaybackSessionState state = new PlaybackSessionState();
        state.onPlayStarted(1_000L);

        // First frame reports TTFF only once per episode
        assertEquals(1.5d, state.onFirstFrameRendered(2_500L), 0.01d);
        assertEquals(-1.0d, state.onFirstFrameRendered(4_000L), 0.01d);

        // Continuity triggers: preload at 90s remaining, upNext at 10s, rollover at 95%
        PlaybackSessionState.ProgressActions a1 = state.onProgressTick(10_000L, 920_000L, 1_000_000L, 0, true);
        assertTrue(a1.triggerNextPreload);
        assertEquals(-1, a1.upNextCountdownSec);
        assertFalse(a1.triggerRollover);

        PlaybackSessionState.ProgressActions a2 = state.onProgressTick(15_000L, 992_000L, 1_000_000L, 0, true);
        assertFalse("Preload should fire once", a2.triggerNextPreload);
        assertEquals(8, a2.upNextCountdownSec);
        assertTrue(a2.triggerRollover);

        PlaybackSessionState.ProgressActions a3 = state.onProgressTick(16_000L, 993_000L, 1_000_000L, 0, true);
        assertEquals(-1, a3.upNextCountdownSec);
        assertFalse(a3.triggerRollover);

        // Retry escalation: sniffed candidate -> retry same -> try next line
        assertEquals(PlaybackSessionState.RetryAction.DRAIN_SNIFFED_URL,
                state.decideRetry(20_000L, true, "line1"));
        assertEquals(PlaybackSessionState.RetryAction.RETRY_CURRENT_EPISODE,
                state.decideRetry(21_000L, false, "line1"));
        assertEquals(PlaybackSessionState.RetryAction.TRY_NEXT_PLAY_LINE,
                state.decideRetry(22_000L, false, "line1"));
        state.recordAutoLineSwitch(22_000L);
        assertTrue(state.switchBudget().isCoolingDown("line1", 25_000L, false));

        // Immediate second auto-switch blocked by 30s min interval -> GIVE_UP after 1 retry
        assertEquals(PlaybackSessionState.RetryAction.RETRY_CURRENT_EPISODE,
                state.decideRetry(26_000L, false, "line2"));
        assertEquals(PlaybackSessionState.RetryAction.GIVE_UP,
                state.decideRetry(27_000L, false, "line2"));
    }

    @Test
    public void proactiveFailoverTriggersOnStallOrDrainingLowBufferAndRejectsMismatchedDuration() {
        PlaybackSessionState state = new PlaybackSessionState();
        state.onPlayStarted(1_000L);
        // Active episode is 2400s (40 min)
        state.onProgressTick(2_000L, 120_000L, 2_400_000L, 0, true);

        // Low buffer declining while buffering over >=5s window -> proactive failover
        assertFalse(state.shouldProactivelyFailover(3_000L, 120.0d, 4.0d, false, true, true));
        assertTrue(state.shouldProactivelyFailover(8_500L, 120.0d, 2.0d, false, true, true));

        // Record auto switch; TimelineAlignmentGuard rejects a mismatched 90s trailer playlist
        state.recordAutoLineSwitch(8_500L);
        assertFalse(state.acceptCandidatePlaylistDuration(90.0d));
        // Accepts an aligned ~2410s full episode playlist and clears pending failover check
        assertTrue(state.acceptCandidatePlaylistDuration(2_410.0d));
        // Subsequent manual/normal duration changes pass freely
        assertTrue(state.acceptCandidatePlaylistDuration(1_800.0d));
    }
}
