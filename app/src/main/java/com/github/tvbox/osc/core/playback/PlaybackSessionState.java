package com.github.tvbox.osc.core.playback;

/**
 * Pure-Java playback session state machine shared by fullscreen Activity and detail preview hosts.
 * Owns retry escalation, SwitchBudget anti-thrashing, NextEpisodePreloadCache revisioning,
 * first-frame TTFF measurement, and episode continuity triggers.
 */
public final class PlaybackSessionState {
    public enum RetryAction {
        DRAIN_SNIFFED_URL,
        RETRY_CURRENT_EPISODE,
        TRY_NEXT_PLAY_LINE,
        GIVE_UP
    }

    public static final class ProgressActions {
        public final boolean triggerNextPreload;
        public final int upNextCountdownSec;
        public final boolean triggerRollover;

        ProgressActions(boolean triggerNextPreload, int upNextCountdownSec, boolean triggerRollover) {
            this.triggerNextPreload = triggerNextPreload;
            this.upNextCountdownSec = upNextCountdownSec;
            this.triggerRollover = triggerRollover;
        }
    }

    private final SwitchBudget switchBudget;
    private final NextEpisodePreloadCache preloadCache;
    private final BufferStallPolicy bufferStallPolicy;

    private int autoRetryCount = 0;
    private long playStartedAtMs = 0L;
    private boolean firstFrameReported = false;
    private boolean nextPreloadTriggered = false;
    private boolean upNextPromptShown = false;
    private boolean rolloverRecorded = false;
    private double activeDurationSec = 0.0d;
    private boolean pendingAutoFailover = false;
    private double preFailoverDurationSec = 0.0d;

    public PlaybackSessionState() {
        this(new SwitchBudget(), new NextEpisodePreloadCache(), new BufferStallPolicy());
    }

    public PlaybackSessionState(SwitchBudget switchBudget, NextEpisodePreloadCache preloadCache) {
        this(switchBudget, preloadCache, new BufferStallPolicy());
    }

    public PlaybackSessionState(SwitchBudget switchBudget, NextEpisodePreloadCache preloadCache,
                                BufferStallPolicy bufferStallPolicy) {
        this.switchBudget = switchBudget == null ? new SwitchBudget() : switchBudget;
        this.preloadCache = preloadCache == null ? new NextEpisodePreloadCache() : preloadCache;
        this.bufferStallPolicy = bufferStallPolicy == null ? new BufferStallPolicy() : bufferStallPolicy;
    }

    public SwitchBudget switchBudget() { return switchBudget; }
    public NextEpisodePreloadCache preloadCache() { return preloadCache; }
    public BufferStallPolicy bufferStallPolicy() { return bufferStallPolicy; }

    public synchronized void onPlayStarted(long nowMs) {
        this.playStartedAtMs = nowMs;
        this.firstFrameReported = false;
        this.nextPreloadTriggered = false;
        this.upNextPromptShown = false;
        this.rolloverRecorded = false;
        this.activeDurationSec = 0.0d;
        this.bufferStallPolicy.reset(nowMs);
    }

    public synchronized void onManualEpisodeOrLineChange() {
        this.autoRetryCount = 0;
        this.pendingAutoFailover = false;
        this.preFailoverDurationSec = 0.0d;
        this.preloadCache.invalidate();
        this.switchBudget.resetForEpisode();
    }

    public synchronized void resetRetryCounter() {
        this.autoRetryCount = 0;
    }

    /**
     * Records rendered first frame once per session and returns startup TTFF in seconds
     * (or -1.0 if already reported for this session).
     */
    public synchronized double onFirstFrameRendered(long nowMs) {
        if (firstFrameReported) return -1.0d;
        firstFrameReported = true;
        if (playStartedAtMs <= 0L) return 0.0d;
        return Math.max(0.05d, (nowMs - playStartedAtMs) / 1000.0d);
    }

    public synchronized void updateActiveDurationSec(double durationSec) {
        if (durationSec > 0.0d && !Double.isNaN(durationSec)) {
            this.activeDurationSec = durationSec;
        }
    }

    public synchronized double activeDurationSec() {
        return activeDurationSec;
    }

    public synchronized ProgressActions onProgressTick(long nowMs, long positionMs, long durationMs,
                                                       int outroSeconds, boolean hasNext) {
        if (durationMs <= 0L) return new ProgressActions(false, -1, false);
        activeDurationSec = durationMs / 1000.0d;
        switchBudget.onHealthyPlaybackTick(nowMs);

        boolean triggerPreload = false;
        if (PlaybackContinuityRules.shouldPreloadNextEpisode(positionMs, durationMs, hasNext, nextPreloadTriggered)) {
            nextPreloadTriggered = true;
            triggerPreload = true;
        }

        int upNext = -1;
        int countdown = PlaybackContinuityRules.upNextCountdownSeconds(positionMs, durationMs, outroSeconds, hasNext);
        if (countdown > 0 && !upNextPromptShown) {
            upNextPromptShown = true;
            upNext = countdown;
        }

        boolean rollover = false;
        if (!rolloverRecorded && PlaybackContinuityRules.shouldRolloverToNextEpisode(positionMs, durationMs, hasNext)) {
            rolloverRecorded = true;
            rollover = true;
        }

        return new ProgressActions(triggerPreload, upNext, rollover);
    }

    public synchronized RetryAction decideRetry(long nowMs, boolean hasSniffedCandidate, String currentPlayFlag) {
        if (hasSniffedCandidate) {
            return RetryAction.DRAIN_SNIFFED_URL;
        }
        if (autoRetryCount < 1) {
            autoRetryCount++;
            return RetryAction.RETRY_CURRENT_EPISODE;
        }
        autoRetryCount = 0;
        if (currentPlayFlag != null && currentPlayFlag.length() > 0) {
            switchBudget.recordFailure(currentPlayFlag, nowMs);
        }
        if (switchBudget.canAutoSwitch(nowMs)) {
            return RetryAction.TRY_NEXT_PLAY_LINE;
        }
        return RetryAction.GIVE_UP;
    }

    public synchronized void recordAutoLineSwitch(long nowMs) {
        if (activeDurationSec > 0.0d) {
            preFailoverDurationSec = activeDurationSec;
            pendingAutoFailover = true;
        }
        switchBudget.recordAutoSwitch(nowMs);
        preloadCache.invalidate();
    }

    /**
     * Evaluates low-buffer slope & stall status; returns true if proactive failover should trigger.
     */
    public synchronized boolean shouldProactivelyFailover(long nowMs, double positionSec,
                                                          double bufferAheadSec, boolean paused,
                                                          boolean buffering, boolean hasAlternative) {
        BufferStallPolicy.Verdict verdict = bufferStallPolicy.evaluate(
                nowMs, positionSec, bufferAheadSec, paused, buffering, hasAlternative);
        return (verdict == BufferStallPolicy.Verdict.LOW_BUFFER_TAKEOVER
                || verdict == BufferStallPolicy.Verdict.STALLED)
                && hasAlternative
                && switchBudget.canAutoSwitch(nowMs);
    }

    /**
     * Validates candidate HLS duration against pre-failover active duration using TimelineAlignmentGuard.
     * Returns false only on explicit duration mismatch during automatic failover.
     */
    public synchronized boolean acceptCandidatePlaylistDuration(double candidateDurationSec) {
        if (!pendingAutoFailover || preFailoverDurationSec <= 0.0d) {
            if (candidateDurationSec > 0.0d) activeDurationSec = candidateDurationSec;
            return true;
        }
        TimelineAlignmentGuard.Verdict verdict = TimelineAlignmentGuard.evaluateDuration(
                preFailoverDurationSec, candidateDurationSec);
        if (verdict == TimelineAlignmentGuard.Verdict.MISMATCH) {
            return false;
        }
        pendingAutoFailover = false;
        preFailoverDurationSec = 0.0d;
        if (candidateDurationSec > 0.0d) activeDurationSec = candidateDurationSec;
        return true;
    }
}
