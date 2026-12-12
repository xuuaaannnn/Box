package com.github.tvbox.osc.util;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.core.source.SourceHealthStore;

import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Application-scoped persistent wrapper around {@link SourceHealthStore}.
 * Handles lazy disk loading and throttled asynchronous atomic flushing.
 */
public final class SourceHealthManager {
    private static final String FILE_NAME = "source-health-v1.dat";
    private static final long FLUSH_INTERVAL_MS = 30_000L;

    private static final SourceHealthStore STORE = new SourceHealthStore();
    private static final ExecutorService IO_EXECUTOR = AppExecutors.newSingle("source-health-io");
    private static volatile boolean loaded = false;
    private static volatile long lastFlushAtMs = 0L;

    private SourceHealthManager() {}

    private static void ensureLoaded() {
        if (loaded) return;
        synchronized (SourceHealthManager.class) {
            if (loaded) return;
            loaded = true;
            try {
                File f = storageFile();
                if (f != null) STORE.load(f);
            } catch (Throwable ignored) {
                // Health store degrades safely to neutral scores.
            }
        }
    }

    public static void recordSuccess(String sourceKey, String workId, double startupSeconds, int videoHeight) {
        ensureLoaded();
        long now = System.currentTimeMillis();
        STORE.recordSuccess(sourceKey, workId, startupSeconds, videoHeight, now);
        scheduleFlushIfDue(now);
    }

    public static void recordFailure(String sourceKey, String workId) {
        ensureLoaded();
        long now = System.currentTimeMillis();
        STORE.recordFailure(sourceKey, workId, now);
        scheduleFlushIfDue(now);
    }

    public static void recordPlaybackTelemetry(String sourceKey, double playDeltaSec, double stallDeltaSec) {
        ensureLoaded();
        long now = System.currentTimeMillis();
        STORE.recordPlaybackTelemetry(sourceKey, playDeltaSec, stallDeltaSec, now);
        scheduleFlushIfDue(now);
    }

    public static List<String> rankSources(List<String> keys, String workId) {
        ensureLoaded();
        return STORE.rankSources(keys, workId, System.currentTimeMillis());
    }

    public static List<String> selectHealthyOrFallback(List<String> keys, String workId) {
        ensureLoaded();
        return STORE.selectHealthyOrFallback(keys, workId, System.currentTimeMillis());
    }

    public static boolean isCircuitOpen(String sourceKey) {
        ensureLoaded();
        return STORE.isCircuitOpen(sourceKey, System.currentTimeMillis());
    }

    public static double score(String sourceKey) {
        return score(sourceKey, null);
    }

    public static double score(String sourceKey, String workId) {
        ensureLoaded();
        return STORE.score(sourceKey, workId, System.currentTimeMillis());
    }

    public static void flushNowAsync() {
        if (!STORE.isDirty()) return;
        lastFlushAtMs = System.currentTimeMillis();
        IO_EXECUTOR.execute(() -> {
            try {
                File f = storageFile();
                if (f != null) STORE.saveAtomic(f);
            } catch (Throwable ignored) {
                // Non-fatal persistence failure.
            }
        });
    }

    private static void scheduleFlushIfDue(long now) {
        if (now - lastFlushAtMs >= FLUSH_INTERVAL_MS) {
            flushNowAsync();
        }
    }

    private static File storageFile() {
        App app = App.getInstance();
        return app == null ? null : new File(app.getFilesDir(), FILE_NAME);
    }
}
