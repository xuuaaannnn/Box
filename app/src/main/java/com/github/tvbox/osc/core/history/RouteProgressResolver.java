package com.github.tvbox.osc.core.history;

import com.github.tvbox.osc.core.playback.TimelineAlignmentGuard;

/**
 * Pure domain policy resolving playback resume position when re-entering the same route
 * vs. switching to a different route whose intro/credits length may differ.
 */
public final class RouteProgressResolver {
    /** Conservative safety rewind on cross-route handoff so dialogue isn't skipped. */
    public static final long CROSS_ROUTE_SAFETY_REWIND_MS = 5_000L;
    /** Ignore trivial cross-route positions under 10s so new routes start cleanly. */
    public static final long MIN_CROSS_ROUTE_HANDOFF_MS = 10_000L;

    public enum Mode {
        EXACT_ROUTE,
        CROSS_ROUTE_ALIGNED,
        CROSS_ROUTE_PROVISIONAL,
        DURATION_MISMATCH,
        NONE
    }

    public static final class ResumeDecision {
        public final long positionMs;
        public final Mode mode;

        public ResumeDecision(long positionMs, Mode mode) {
            this.positionMs = Math.max(0L, positionMs);
            this.mode = mode;
        }
    }

    private RouteProgressResolver() {}

    /**
     * Resolves the best resume position:
     * 1. Exact route progress always wins verbatim (0 drift).
     * 2. Otherwise, if a sibling route has meaningful progress on the same episode:
     *    - When both durations are known, verify alignment via {@link TimelineAlignmentGuard}:
     *      - MATCH: map proportionally and rewind by 5s for intro/cut tolerance.
     *      - MISMATCH: refuse blind jump (start at introSkipMs).
     *    - When new duration is not yet known (pre-prepare), hand off provisionally with 5s rewind.
     */
    public static ResumeDecision resolve(long exactRoutePosMs,
                                         long siblingPosMs,
                                         long siblingDurationMs,
                                         long targetDurationMs,
                                         long introSkipMs) {
        long floor = Math.max(0L, introSkipMs);
        if (exactRoutePosMs > 0L) {
            return new ResumeDecision(Math.max(exactRoutePosMs, floor), Mode.EXACT_ROUTE);
        }
        if (siblingPosMs < MIN_CROSS_ROUTE_HANDOFF_MS) {
            return new ResumeDecision(floor, Mode.NONE);
        }
        if (siblingDurationMs > 0L && targetDurationMs > 0L) {
            TimelineAlignmentGuard.Verdict verdict =
                    TimelineAlignmentGuard.evaluateDuration(siblingDurationMs, targetDurationMs);
            if (verdict == TimelineAlignmentGuard.Verdict.MISMATCH) {
                return new ResumeDecision(floor, Mode.DURATION_MISMATCH);
            }
            double ratio = Math.min(0.98d, Math.max(0.0d, (double) siblingPosMs / (double) siblingDurationMs));
            long mapped = Math.round(ratio * targetDurationMs) - CROSS_ROUTE_SAFETY_REWIND_MS;
            return new ResumeDecision(Math.max(mapped, floor), Mode.CROSS_ROUTE_ALIGNED);
        }
        long provisional = Math.max(0L, siblingPosMs - CROSS_ROUTE_SAFETY_REWIND_MS);
        return new ResumeDecision(Math.max(provisional, floor), Mode.CROSS_ROUTE_PROVISIONAL);
    }
}
