package com.github.tvbox.osc.util;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;

import com.github.tvbox.osc.core.playback.PlaybackBufferPolicy;
import com.github.tvbox.osc.di.AppGraph;

/**
 * Device capability helper detecting low-RAM Android TV boxes (512MB–2GB RAM)
 * and exposing unified low-end buffering / animation / cache policies.
 */
public final class LowEndProfile {
    /** Rapid D-pad repeat interval below which heavy focus scale animations are skipped. */
    public static final long RAPID_FOCUS_INTERVAL_MS = 140L;

    private static volatile Boolean cachedHardwareLowRam = null;

    private LowEndProfile() {}

    public static boolean isLowEndDevice(Context context) {
        if (isForcedLowEnd()) return true;
        Boolean cached = cachedHardwareLowRam;
        if (cached != null) return cached;
        boolean low = computePolicy(context, false).lowRam;
        cachedHardwareLowRam = low;
        return low;
    }

    public static PlaybackBufferPolicy bufferPolicy(Context context) {
        return computePolicy(context, isForcedLowEnd());
    }

    public static boolean shouldSkipFocusAnimation(long nowMs, long lastFocusChangeMs) {
        return lastFocusChangeMs > 0L && (nowMs - lastFocusChangeMs) < RAPID_FOCUS_INTERVAL_MS;
    }

    private static boolean isForcedLowEnd() {
        try {
            return AppGraph.isInitialized() && AppGraph.get().settings().preference().lowEndMode;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static PlaybackBufferPolicy computePolicy(Context context, boolean forced) {
        boolean isLowRamDevice = false;
        long totalRamBytes = 0L;
        int memoryClassMb = 0;
        long maxHeapBytes = Runtime.getRuntime().maxMemory();
        if (context != null) {
            try {
                ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                        isLowRamDevice = am.isLowRamDevice();
                    }
                    memoryClassMb = am.getMemoryClass();
                    ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
                    am.getMemoryInfo(info);
                    totalRamBytes = info.totalMem;
                }
            } catch (Throwable ignored) {
                // Fallback to JVM maxMemory heuristic.
            }
        }
        return PlaybackBufferPolicy.select(isLowRamDevice, totalRamBytes, memoryClassMb, maxHeapBytes, forced);
    }
}
