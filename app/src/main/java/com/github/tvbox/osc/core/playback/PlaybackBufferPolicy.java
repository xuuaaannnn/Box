package com.github.tvbox.osc.core.playback;

/**
 * RAM-aware ExoPlayer/Media3 LoadControl buffer policy.
 * Keeps 512MB–2GB TV boxes below OOM thresholds while maintaining fast startup and rebuffer recovery.
 */
public final class PlaybackBufferPolicy {
    public static final long LOW_RAM_TOTAL_BYTES = 2048L * 1024L * 1024L;
    public static final int LOW_RAM_MEMORY_CLASS_MB = 192;

    public final boolean lowRam;
    public final int minBufferMs;
    public final int maxBufferMs;
    public final int bufferForPlaybackMs;
    public final int bufferForPlaybackAfterRebufferMs;
    public final int targetBufferBytes;
    public final int backBufferDurationMs;

    private PlaybackBufferPolicy(boolean lowRam, int minBufferMs, int maxBufferMs,
                                 int bufferForPlaybackMs, int bufferForPlaybackAfterRebufferMs,
                                 int targetBufferBytes, int backBufferDurationMs) {
        this.lowRam = lowRam;
        this.minBufferMs = minBufferMs;
        this.maxBufferMs = maxBufferMs;
        this.bufferForPlaybackMs = bufferForPlaybackMs;
        this.bufferForPlaybackAfterRebufferMs = bufferForPlaybackAfterRebufferMs;
        this.targetBufferBytes = targetBufferBytes;
        this.backBufferDurationMs = backBufferDurationMs;
    }

    public static boolean isLowRamTier(boolean isLowRamDevice, long totalRamBytes,
                                       int memoryClassMb, long maxHeapBytes, boolean forcedLowEnd) {
        if (forcedLowEnd || isLowRamDevice) return true;
        if (totalRamBytes > 0 && totalRamBytes <= LOW_RAM_TOTAL_BYTES) return true;
        if (memoryClassMb > 0 && memoryClassMb <= LOW_RAM_MEMORY_CLASS_MB) return true;
        if (maxHeapBytes > 0 && maxHeapBytes <= LOW_RAM_MEMORY_CLASS_MB * 1024L * 1024L) return true;
        return false;
    }

    public static PlaybackBufferPolicy select(boolean isLowRamDevice, long totalRamBytes,
                                              int memoryClassMb, long maxHeapBytes, boolean forcedLowEnd) {
        boolean low = isLowRamTier(isLowRamDevice, totalRamBytes, memoryClassMb, maxHeapBytes, forcedLowEnd);
        if (low) {
            return new PlaybackBufferPolicy(
                    true,
                    10_000,
                    30_000,
                    1_000,
                    2_000,
                    16 * 1024 * 1024,
                    15_000
            );
        }
        return new PlaybackBufferPolicy(
                false,
                12_000,
                48_000,
                1_000,
                2_000,
                32 * 1024 * 1024,
                30_000
        );
    }
}
