package com.github.tvbox.osc.core.playback;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PlaybackPoliciesTest {

    @Test
    public void bufferPolicySelectsLowRamVsStandardTier() {
        PlaybackBufferPolicy low = PlaybackBufferPolicy.select(true, 1024L * 1024 * 1024, 128, 128L * 1024 * 1024, false);
        assertTrue(low.lowRam);
        assertEquals(10_000, low.minBufferMs);
        assertEquals(30_000, low.maxBufferMs);
        assertEquals(16 * 1024 * 1024, low.targetBufferBytes);

        PlaybackBufferPolicy std = PlaybackBufferPolicy.select(false, 4096L * 1024 * 1024, 512, 512L * 1024 * 1024, false);
        assertFalse(std.lowRam);
        assertEquals(12_000, std.minBufferMs);
        assertEquals(48_000, std.maxBufferMs);
        assertEquals(32 * 1024 * 1024, std.targetBufferBytes);

        PlaybackBufferPolicy forced = PlaybackBufferPolicy.select(false, 4096L * 1024 * 1024, 512, 512L * 1024 * 1024, true);
        assertTrue(forced.lowRam);
    }

    @Test
    public void speedPolicyDownshiftsOnDroppedFramesAndRestoresAfterCleanWindows() {
        PlaybackSpeedPolicy policy = new PlaybackSpeedPolicy();
        policy.setUserSpeed(2.0f, 0L);

        // 10s window with 180 rendered + 25 dropped (~12.2% drop) -> step down 2.0 -> 1.75
        policy.onRenderedFrames(180, 5_000L);
        PlaybackSpeedPolicy.Decision down = policy.onDroppedFrames(25, 10_001L);
        assertTrue(down.changed);
        assertTrue(down.downshifted);
        assertEquals(1.75f, down.newSpeed, 0.001f);

        // 3 consecutive clean windows restore 1.75 -> 2.0
        assertFalse(policy.onRenderedFrames(200, 20_002L).changed);
        assertFalse(policy.onRenderedFrames(200, 30_003L).changed);
        PlaybackSpeedPolicy.Decision up = policy.onRenderedFrames(200, 40_004L);
        assertTrue(up.changed);
        assertFalse(up.downshifted);
        assertEquals(2.0f, up.newSpeed, 0.001f);

        // 2 rebuffers within 45s also downshift
        assertFalse(policy.onRebuffer(50_000L).changed);
        PlaybackSpeedPolicy.Decision rebuf = policy.onRebuffer(60_000L);
        assertTrue(rebuf.changed);
        assertEquals(1.75f, rebuf.newSpeed, 0.001f);
    }

    @Test
    public void switchBudgetLimitsSwitchesEnforcesCooldownAndAllowsUserRetry() {
        SwitchBudget budget = new SwitchBudget();
        assertTrue(budget.canAutoSwitch(0L));
        budget.recordFailure("lineA", 1_000L);
        assertTrue(budget.isCoolingDown("lineA", 10_000L, false));
        assertFalse("Manual user retry must bypass cooldown", budget.isCoolingDown("lineA", 10_000L, true));
        assertFalse(budget.isCoolingDown("lineA", 302_000L, false));

        budget.recordAutoSwitch(1_000L);
        assertFalse("Min 30s interval must hold", budget.canAutoSwitch(10_000L));
        assertTrue(budget.canAutoSwitch(31_000L));
        budget.recordAutoSwitch(31_000L);
        budget.recordAutoSwitch(62_000L);
        assertFalse("Max 3 auto switches per episode", budget.canAutoSwitch(100_000L));

        // 60s healthy playback resets switch count
        budget.onHealthyPlaybackTick(100_000L);
        budget.onHealthyPlaybackTick(161_000L);
        assertEquals(0, budget.switchesThisEpisode());
        assertTrue(budget.canAutoSwitch(161_000L));
    }

    @Test
    public void bufferStallPolicyDetectsLowBufferSlopeAndHardStallWithoutFalsePositiveOnPause() {
        BufferStallPolicy policy = new BufferStallPolicy();
        policy.reset(0L);
        assertEquals(BufferStallPolicy.Verdict.HEALTHY, policy.evaluate(0L, 10.0, 3.0, false, true, true));
        assertEquals(BufferStallPolicy.Verdict.LOW_BUFFER_TAKEOVER, policy.evaluate(5_500L, 10.0, 2.5, false, true, true));
        // Paused resets stall timer
        assertEquals(BufferStallPolicy.Verdict.HEALTHY, policy.evaluate(30_000L, 10.0, 0.0, true, true, true));
        // Hard stall after 20s no playhead movement
        assertEquals(BufferStallPolicy.Verdict.HEALTHY, policy.evaluate(31_000L, 10.0, 8.0, false, false, false));
        assertEquals(BufferStallPolicy.Verdict.STALLED, policy.evaluate(52_000L, 10.0, 8.0, false, false, false));
    }

    @Test
    public void timelineAlignmentContinuityAndPreloadCacheWork() {
        assertEquals(TimelineAlignmentGuard.Verdict.COMPATIBLE, TimelineAlignmentGuard.evaluateDuration(2700.0, 2704.0));
        assertEquals(TimelineAlignmentGuard.Verdict.MISMATCH, TimelineAlignmentGuard.evaluateDuration(2700.0, 120.0));
        assertEquals(TimelineAlignmentGuard.Verdict.MISMATCH,
                TimelineAlignmentGuard.evaluateDuration(2700.0, 2700.0, Arrays.asList(300.0, 310.0, 290.0)));

        assertTrue(PlaybackContinuityRules.shouldRolloverToNextEpisode(950_000L, 1_000_000L, true));
        assertFalse(PlaybackContinuityRules.shouldRolloverToNextEpisode(900_000L, 1_000_000L, true));
        assertTrue(PlaybackContinuityRules.shouldPreloadNextEpisode(920_000L, 1_000_000L, true, false));
        assertEquals(8, PlaybackContinuityRules.upNextCountdownSeconds(992_000L, 1_000_000L, 0, true));
        assertEquals(10_000L, PlaybackContinuityRules.remoteSeekStepMs(0));
        assertEquals(20_000L, PlaybackContinuityRules.remoteSeekStepMs(5));
        assertEquals(30_000L, PlaybackContinuityRules.remoteSeekStepMs(12));

        NextEpisodePreloadCache cache = new NextEpisodePreloadCache();
        long rev = cache.currentRevision();
        String key = NextEpisodePreloadCache.key("src", "100", "m3u8", 2);
        assertTrue(cache.putIfRevisionMatches(rev, key, "https://cdn.x/ep2.m3u8", Collections.<String, String>emptyMap(), 1_000L));
        cache.invalidate();
        assertNull(cache.consume(key, 2_000L));
        assertFalse(cache.putIfRevisionMatches(rev, key, "https://cdn.x/ep2.m3u8", null, 2_000L));
        long rev2 = cache.currentRevision();
        assertTrue(cache.putIfRevisionMatches(rev2, key, "https://cdn.x/ep2.m3u8", null, 2_000L));
        assertNotNull(cache.consume(key, 3_000L));
    }
}
