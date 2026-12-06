package com.github.tvbox.osc.core.playback;

/**
 * Shared playback continuity and TV remote seek rules.
 */
public final class PlaybackContinuityRules {
    public static final double FINISHED_RATIO = 0.95d;
    public static final long PRELOAD_NEXT_REMAINING_MS = 90_000L;
    public static final long UP_NEXT_REMAINING_MS = 10_000L;
    public static final long REMOTE_SEEK_COALESCE_MS = 110L;

    private PlaybackContinuityRules() {}

    /**
     * Returns true when an episode has crossed the 95% completion threshold so watch history
     * should roll over directly to the next episode at 00:00.
     */
    public static boolean shouldRolloverToNextEpisode(long positionMs, long durationMs, boolean hasNext) {
        if (!hasNext || durationMs <= 0L || positionMs <= 0L) return false;
        return (positionMs * 1.0d / durationMs) >= FINISHED_RATIO;
    }

    /**
     * Returns true when the current episode is within 90s of finishing and next-episode preload
     * should start silently in the background.
     */
    public static boolean shouldPreloadNextEpisode(long positionMs, long durationMs,
                                                   boolean hasNext, boolean alreadyPreloaded) {
        if (!hasNext || alreadyPreloaded || durationMs <= 0L || positionMs <= 0L) return false;
        long remaining = durationMs - positionMs;
        return remaining > 0L && remaining <= PRELOAD_NEXT_REMAINING_MS;
    }

    /**
     * Returns remaining seconds to show an "Up Next" prompt (<= 10s before outro/end), or -1 if not yet.
     */
    public static int upNextCountdownSeconds(long positionMs, long durationMs, int outroSeconds, boolean hasNext) {
        if (!hasNext || durationMs <= 0L || positionMs <= 0L) return -1;
        long endTargetMs = outroSeconds > 0 ? Math.max(0L, durationMs - outroSeconds * 1000L) : durationMs;
        long remainingMs = endTargetMs - positionMs;
        if (remainingMs <= 0L || remainingMs > UP_NEXT_REMAINING_MS) return -1;
        return (int) Math.ceil(remainingMs / 1000.0d);
    }

    /**
     * Computes accelerated TV remote seek step in milliseconds:
     * repeatCount < 5  -> 10s
     * repeatCount < 12 -> 20s
     * repeatCount >= 12 -> 30s
     */
    public static long remoteSeekStepMs(int repeatCount) {
        if (repeatCount >= 12) return 30_000L;
        if (repeatCount >= 5) return 20_000L;
        return 10_000L;
    }

    public static long clampSeekTarget(long targetMs, long durationMs) {
        if (durationMs <= 0L) return 0L;
        if (targetMs < 0L) return 0L;
        return Math.min(targetMs, durationMs);
    }
}
