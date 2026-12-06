package com.github.tvbox.osc.core.source;

/**
 * Coordinates multi-source parallel search with a bounded early-return grace window (1.2s).
 * Once any source produces results, the UI flushes within at most 1.2s instead of stalling
 * behind 1-2 slow/dead sources, while late results continue merging seamlessly.
 */
public final class EarlyReturnSearchCoordinator {
    public static final long DEFAULT_GRACE_MS = 1_200L;

    private final int totalSources;
    private final long graceMs;
    private int completedSources = 0;
    private int hitCount = 0;
    private long firstHitAtMs = -1L;
    private boolean earlyFlushed = false;

    public EarlyReturnSearchCoordinator(int totalSources) {
        this(totalSources, DEFAULT_GRACE_MS);
    }

    public EarlyReturnSearchCoordinator(int totalSources, long graceMs) {
        this.totalSources = Math.max(0, totalSources);
        this.graceMs = Math.max(0L, graceMs);
    }

    /**
     * Records a completed source response.
     *
     * @return delay in milliseconds before early flush should trigger, 0 to flush immediately,
     *         or -1 if no early flush should be scheduled yet.
     */
    public synchronized long onSourceCompleted(int itemsReturned, long nowMs) {
        completedSources++;
        if (itemsReturned > 0) {
            hitCount += itemsReturned;
            if (firstHitAtMs < 0L) {
                firstHitAtMs = nowMs;
                if (completedSources >= totalSources) {
                    earlyFlushed = true;
                    return 0L;
                }
                return graceMs;
            }
        }
        if (completedSources >= totalSources) {
            earlyFlushed = true;
            return 0L;
        }
        if (firstHitAtMs >= 0L && !earlyFlushed && (nowMs - firstHitAtMs) >= graceMs) {
            earlyFlushed = true;
            return 0L;
        }
        return -1L;
    }

    public synchronized boolean markEarlyFlushed() {
        if (earlyFlushed || hitCount <= 0) return false;
        earlyFlushed = true;
        return true;
    }

    public synchronized boolean isAllCompleted() { return completedSources >= totalSources; }
    public synchronized boolean isEarlyFlushed() { return earlyFlushed; }
    public synchronized int hitCount() { return hitCount; }
    public synchronized int completedSources() { return completedSources; }
    public synchronized int remainingSources() { return Math.max(0, totalSources - completedSources); }
}
