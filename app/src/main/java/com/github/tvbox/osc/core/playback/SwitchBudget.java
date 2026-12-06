package com.github.tvbox.osc.core.playback;

import java.util.HashMap;
import java.util.Map;

/**
 * Anti-thrashing switch budget and failure cooldown policy.
 * Default calibration: max 3 auto switches/episode, >= 30s interval, 300s failed-line cooldown,
 * 60s clean playback resets episode budget; manual user retries bypass cooldown.
 */
public final class SwitchBudget {
    public static final int DEFAULT_MAX_SWITCHES_PER_EPISODE = 3;
    public static final long DEFAULT_MIN_INTERVAL_MS = 30_000L;
    public static final long DEFAULT_FAILED_COOLDOWN_MS = 300_000L;
    public static final long DEFAULT_CLEAN_RESET_MS = 60_000L;

    private final int maxSwitchesPerEpisode;
    private final long minIntervalMs;
    private final long failedCooldownMs;
    private final long cleanResetMs;

    private int switchesThisEpisode = 0;
    private long lastSwitchAtMs = -1L;
    private long cleanSinceMs = -1L;
    private final Map<String, Long> failedUntilMs = new HashMap<>();

    public SwitchBudget() {
        this(DEFAULT_MAX_SWITCHES_PER_EPISODE, DEFAULT_MIN_INTERVAL_MS,
                DEFAULT_FAILED_COOLDOWN_MS, DEFAULT_CLEAN_RESET_MS);
    }

    public SwitchBudget(int maxSwitchesPerEpisode, long minIntervalMs,
                        long failedCooldownMs, long cleanResetMs) {
        if (maxSwitchesPerEpisode <= 0 || minIntervalMs < 0 || failedCooldownMs < 0 || cleanResetMs < 0) {
            throw new IllegalArgumentException("invalid switch budget parameters");
        }
        this.maxSwitchesPerEpisode = maxSwitchesPerEpisode;
        this.minIntervalMs = minIntervalMs;
        this.failedCooldownMs = failedCooldownMs;
        this.cleanResetMs = cleanResetMs;
    }

    public synchronized void resetForEpisode() {
        switchesThisEpisode = 0;
        lastSwitchAtMs = -1L;
        cleanSinceMs = -1L;
    }

    public synchronized void recordFailure(String lineKey, long nowMs) {
        if (lineKey != null && lineKey.length() > 0) {
            failedUntilMs.put(lineKey, nowMs + failedCooldownMs);
        }
        cleanSinceMs = -1L;
    }

    public synchronized boolean isCoolingDown(String lineKey, long nowMs, boolean userRetry) {
        if (userRetry || lineKey == null || lineKey.length() == 0) return false;
        Long until = failedUntilMs.get(lineKey);
        if (until == null) return false;
        if (nowMs >= until) {
            failedUntilMs.remove(lineKey);
            return false;
        }
        return true;
    }

    public synchronized boolean canAutoSwitch(long nowMs) {
        if (switchesThisEpisode >= maxSwitchesPerEpisode) return false;
        if (lastSwitchAtMs >= 0L && (nowMs - lastSwitchAtMs) < minIntervalMs) return false;
        return true;
    }

    public synchronized void recordAutoSwitch(long nowMs) {
        switchesThisEpisode++;
        lastSwitchAtMs = nowMs;
        cleanSinceMs = -1L;
    }

    public synchronized void onHealthyPlaybackTick(long nowMs) {
        if (cleanSinceMs < 0L) {
            cleanSinceMs = nowMs;
            return;
        }
        if (switchesThisEpisode > 0 && (nowMs - cleanSinceMs) >= cleanResetMs) {
            switchesThisEpisode = 0;
            cleanSinceMs = nowMs;
        }
    }

    public synchronized int switchesThisEpisode() { return switchesThisEpisode; }
}
