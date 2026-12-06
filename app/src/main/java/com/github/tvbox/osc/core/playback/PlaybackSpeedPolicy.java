package com.github.tvbox.osc.core.playback;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Adaptive playback speed policy.
 * Automatically steps down high playback speeds (> 1.0x) when low-end TV decoders drop frames
 * or repeatedly rebuffer, and smoothly restores toward the user's target speed after clean windows.
 */
public final class PlaybackSpeedPolicy {
    public static final long FRAME_WINDOW_MS = 10_000L;
    public static final int MIN_WINDOW_FRAMES = 120;
    public static final int MIN_DROPPED_DELTA = 8;
    public static final double DROP_RATIO_DOWNSHIFT = 0.10d;
    public static final double DROP_RATIO_CLEAN = 0.02d;
    public static final int CLEAN_WINDOWS_TO_RESTORE = 3;
    public static final long REBUFFER_WINDOW_MS = 45_000L;
    public static final int REBUFFER_THRESHOLD = 2;

    private static final float[] SPEED_LADDER = new float[]{
            1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f, 4.0f, 5.0f
    };

    public static final class Decision {
        public final boolean changed;
        public final float newSpeed;
        public final boolean downshifted;
        public final String reason;

        private Decision(boolean changed, float newSpeed, boolean downshifted, String reason) {
            this.changed = changed;
            this.newSpeed = newSpeed;
            this.downshifted = downshifted;
            this.reason = reason;
        }

        public static Decision keep(float current) {
            return new Decision(false, current, false, "");
        }

        static Decision downshift(float next, String reason) {
            return new Decision(true, next, true, reason);
        }

        static Decision restore(float next) {
            return new Decision(true, next, false, "clean-windows");
        }
    }

    private float targetSpeed = 1.0f;
    private float currentSpeed = 1.0f;
    private long windowStartMs = -1L;
    private int renderedInWindow = 0;
    private int droppedInWindow = 0;
    private int cleanWindows = 0;
    private final Deque<Long> rebufferTimestamps = new ArrayDeque<>();

    public synchronized void setUserSpeed(float speed, long nowMs) {
        float clamped = Math.max(0.25f, Math.min(5.0f, speed));
        this.targetSpeed = clamped;
        this.currentSpeed = clamped;
        resetWindow(nowMs);
        rebufferTimestamps.clear();
        cleanWindows = 0;
    }

    public synchronized void reset(long nowMs) {
        this.currentSpeed = this.targetSpeed;
        resetWindow(nowMs);
        rebufferTimestamps.clear();
        cleanWindows = 0;
    }

    public synchronized float currentSpeed() { return currentSpeed; }
    public synchronized float targetSpeed() { return targetSpeed; }

    public synchronized Decision onRenderedFrames(int count, long nowMs) {
        if (count <= 0) return Decision.keep(currentSpeed);
        if (windowStartMs < 0L) windowStartMs = nowMs;
        renderedInWindow += count;
        return evaluateWindow(nowMs);
    }

    public synchronized Decision onDroppedFrames(int count, long nowMs) {
        if (count <= 0) return Decision.keep(currentSpeed);
        if (windowStartMs < 0L) windowStartMs = nowMs;
        droppedInWindow += count;
        return evaluateWindow(nowMs);
    }

    public synchronized Decision onRebuffer(long nowMs) {
        pruneRebuffers(nowMs);
        rebufferTimestamps.addLast(nowMs);
        if (currentSpeed > 1.01f && rebufferTimestamps.size() >= REBUFFER_THRESHOLD) {
            float stepped = stepDown(currentSpeed);
            if (stepped < currentSpeed - 0.01f) {
                currentSpeed = stepped;
                rebufferTimestamps.clear();
                cleanWindows = 0;
                resetWindow(nowMs);
                return Decision.downshift(currentSpeed, "rebuffer");
            }
        }
        return Decision.keep(currentSpeed);
    }

    private Decision evaluateWindow(long nowMs) {
        if (windowStartMs < 0L || nowMs - windowStartMs < FRAME_WINDOW_MS) {
            return Decision.keep(currentSpeed);
        }
        int total = renderedInWindow + droppedInWindow;
        int dropped = droppedInWindow;
        resetWindow(nowMs);

        if (total < MIN_WINDOW_FRAMES) {
            return Decision.keep(currentSpeed);
        }

        double ratio = dropped * 1.0d / total;
        if (currentSpeed > 1.01f && dropped >= MIN_DROPPED_DELTA && ratio >= DROP_RATIO_DOWNSHIFT) {
            float stepped = stepDown(currentSpeed);
            cleanWindows = 0;
            if (stepped < currentSpeed - 0.01f) {
                currentSpeed = stepped;
                return Decision.downshift(currentSpeed, "dropped-frames");
            }
            return Decision.keep(currentSpeed);
        }

        if (ratio <= DROP_RATIO_CLEAN && currentSpeed < targetSpeed - 0.01f) {
            cleanWindows++;
            if (cleanWindows >= CLEAN_WINDOWS_TO_RESTORE) {
                cleanWindows = 0;
                float stepped = Math.min(targetSpeed, stepUp(currentSpeed));
                if (stepped > currentSpeed + 0.01f) {
                    currentSpeed = stepped;
                    return Decision.restore(currentSpeed);
                }
            }
        } else {
            cleanWindows = 0;
        }
        return Decision.keep(currentSpeed);
    }

    private void resetWindow(long nowMs) {
        windowStartMs = nowMs;
        renderedInWindow = 0;
        droppedInWindow = 0;
    }

    private void pruneRebuffers(long nowMs) {
        while (!rebufferTimestamps.isEmpty() && nowMs - rebufferTimestamps.peekFirst() > REBUFFER_WINDOW_MS) {
            rebufferTimestamps.removeFirst();
        }
    }

    private static float stepDown(float speed) {
        for (int i = SPEED_LADDER.length - 1; i >= 0; i--) {
            if (SPEED_LADDER[i] < speed - 0.01f) return SPEED_LADDER[i];
        }
        return 1.0f;
    }

    private static float stepUp(float speed) {
        for (float step : SPEED_LADDER) {
            if (step > speed + 0.01f) return step;
        }
        return speed;
    }
}
