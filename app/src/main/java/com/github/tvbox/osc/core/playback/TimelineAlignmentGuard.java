package com.github.tvbox.osc.core.playback;

import java.util.Collection;

/**
 * Cross-source duration alignment guard.
 * Rejects candidate lines whose total duration deviates suspiciously from the active stream
 * (e.g., trailers, wrong cuts, or mis-indexed episodes) before automatic line failover.
 */
public final class TimelineAlignmentGuard {
    public static final double RATIO_TOLERANCE = 0.01d;
    public static final double ABSOLUTE_TOLERANCE_SEC = 5.0d;
    public static final double WORK_SPREAD_FACTOR = 4.0d;

    public enum Verdict {
        COMPATIBLE,
        UNKNOWN,
        MISMATCH
    }

    private TimelineAlignmentGuard() {}

    public static Verdict evaluateDuration(double activeDurationSec, double candidateDurationSec) {
        return evaluateDuration(activeDurationSec, candidateDurationSec, null);
    }

    public static Verdict evaluateDuration(double activeDurationSec, double candidateDurationSec,
                                           Collection<Double> peerEpisodeDurationsSec) {
        if (activeDurationSec <= 0.0d || candidateDurationSec <= 0.0d) {
            return Verdict.UNKNOWN;
        }
        if (peerEpisodeDurationsSec != null && !peerEpisodeDurationsSec.isEmpty()) {
            double median = medianPositive(peerEpisodeDurationsSec);
            if (median > 0.0d) {
                if (candidateDurationSec > median * WORK_SPREAD_FACTOR
                        || candidateDurationSec * WORK_SPREAD_FACTOR < median) {
                    return Verdict.MISMATCH;
                }
            }
        }
        double absDiff = Math.abs(candidateDurationSec - activeDurationSec);
        if (absDiff <= ABSOLUTE_TOLERANCE_SEC) return Verdict.COMPATIBLE;
        double ratioDiff = absDiff / Math.max(activeDurationSec, candidateDurationSec);
        return ratioDiff <= RATIO_TOLERANCE ? Verdict.COMPATIBLE : Verdict.MISMATCH;
    }

    private static double medianPositive(Collection<Double> values) {
        double[] valid = new double[values.size()];
        int count = 0;
        for (Double v : values) {
            if (v != null && v > 0.0d && !Double.isNaN(v) && !Double.isInfinite(v)) {
                valid[count++] = v;
            }
        }
        if (count == 0) return 0.0d;
        java.util.Arrays.sort(valid, 0, count);
        int mid = count / 2;
        return (count % 2 == 1) ? valid[mid] : (valid[mid - 1] + valid[mid]) / 2.0d;
    }
}
