package com.github.tvbox.osc.core.playback;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Playhead-progress and buffer-slope takeover verdict policy.
 * Detects frozen playback by real playhead advance (>0.05s) and triggers proactive low-buffer
 * failover only when buffering with non-positive buffer rise slope and an alternative exists.
 */
public final class BufferStallPolicy {
    public static final double PLAYING_LOW_BUFFER_SEC = 6.0d;
    public static final long PLAYING_RISE_WINDOW_MS = 5_000L;
    public static final long STALL_POSITION_MS = 20_000L;
    public static final double POSITION_EPSILON_SEC = 0.05d;

    public enum Verdict {
        HEALTHY,
        LOW_BUFFER_TAKEOVER,
        STALLED
    }

    private static final class Sample {
        final long timeMs;
        final double bufferAheadSec;

        Sample(long timeMs, double bufferAheadSec) {
            this.timeMs = timeMs;
            this.bufferAheadSec = bufferAheadSec;
        }
    }

    private final double lowBufferSec;
    private final long riseWindowMs;
    private final long stallPositionMs;

    private double lastPlayheadSec = -1.0d;
    private long lastAdvanceMs = -1L;
    private final Deque<Sample> samples = new ArrayDeque<>();

    public BufferStallPolicy() {
        this(PLAYING_LOW_BUFFER_SEC, PLAYING_RISE_WINDOW_MS, STALL_POSITION_MS);
    }

    public BufferStallPolicy(double lowBufferSec, long riseWindowMs, long stallPositionMs) {
        this.lowBufferSec = lowBufferSec;
        this.riseWindowMs = riseWindowMs;
        this.stallPositionMs = stallPositionMs;
    }

    public synchronized void reset(long nowMs) {
        lastPlayheadSec = -1.0d;
        lastAdvanceMs = nowMs;
        samples.clear();
    }

    /**
     * Evaluates current playback health.
     *
     * @param nowMs          monotonic timestamp (ms)
     * @param positionSec    current playhead position (seconds)
     * @param bufferAheadSec buffered seconds ahead of current position
     * @param paused         true when user paused playback (freezes stall clock)
     * @param buffering      true when player is currently in buffering state
     * @param hasAlternative true when another untried healthy line/source is available
     */
    public synchronized Verdict evaluate(long nowMs, double positionSec, double bufferAheadSec,
                                         boolean paused, boolean buffering, boolean hasAlternative) {
        if (paused) {
            lastAdvanceMs = nowMs;
            samples.clear();
            return Verdict.HEALTHY;
        }
        if (lastAdvanceMs < 0L) {
            lastAdvanceMs = nowMs;
            lastPlayheadSec = positionSec;
        } else if (Math.abs(positionSec - lastPlayheadSec) > POSITION_EPSILON_SEC) {
            lastPlayheadSec = positionSec;
            lastAdvanceMs = nowMs;
        }

        samples.addLast(new Sample(nowMs, Math.max(0.0d, bufferAheadSec)));
        while (samples.size() > 2 && (nowMs - samples.peekFirst().timeMs) > riseWindowMs * 2L) {
            samples.removeFirst();
        }

        if ((nowMs - lastAdvanceMs) >= stallPositionMs) {
            return Verdict.STALLED;
        }

        if (buffering && hasAlternative && bufferAheadSec < lowBufferSec && samples.size() >= 2) {
            Sample oldest = findWindowStart(nowMs);
            if (oldest != null && (nowMs - oldest.timeMs) >= riseWindowMs) {
                double riseSlope = (bufferAheadSec - oldest.bufferAheadSec) / ((nowMs - oldest.timeMs) / 1000.0d);
                if (riseSlope <= 0.0d) {
                    return Verdict.LOW_BUFFER_TAKEOVER;
                }
            }
        }
        return Verdict.HEALTHY;
    }

    private Sample findWindowStart(long nowMs) {
        Sample candidate = null;
        for (Sample s : samples) {
            if ((nowMs - s.timeMs) >= riseWindowMs) {
                candidate = s;
            } else {
                break;
            }
        }
        return candidate;
    }
}
