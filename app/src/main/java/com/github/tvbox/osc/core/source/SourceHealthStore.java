package com.github.tvbox.osc.core.source;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistent decaying source health scorer and circuit breaker.
 *
 * Score dimensions:
 *  - availability (0.40): Laplace-smoothed (success + 1) / (success + failures + 2)
 *  - stability    (0.30): 1 - clamp01(stallSeconds / max(playSeconds, 60))
 *  - speed        (0.20): 1 - clamp01(startupEmaSeconds / 8)
 *  - quality      (0.10): 4K=1.0, 1080P=0.75, 720P=0.50, 480P=0.25
 *
 * Exponential 30-day half-life decays stale history smoothly back toward neutral 0.50.
 * Per-work modifier (+/-0.20 cap) demotes sources that fail on a specific title without punishing
 * them globally. 3 consecutive failures trip a 30s circuit breaker without resetting on checks.
 */
public final class SourceHealthStore {
    public static final double HALF_LIFE_DAYS = 30.0d;
    public static final double BASELINE = 0.50d;
    public static final double SLOW_STARTUP_SEC = 8.0d;
    public static final double PLAY_FLOOR_SEC = 60.0d;
    public static final double WORK_DELTA_MAX = 0.20d;
    public static final double WORK_SUCCESS_STEP = 0.05d;
    public static final double WORK_FAILURE_STEP = -0.20d;
    public static final int CIRCUIT_FAILURE_THRESHOLD = 3;
    public static final long CIRCUIT_COOLDOWN_MS = 30_000L;
    public static final int MAX_WORK_MODIFIERS = 2400;

    private static final double W_AVAILABILITY = 0.40d;
    private static final double W_STABILITY = 0.30d;
    private static final double W_SPEED = 0.20d;
    private static final double W_QUALITY = 0.10d;
    private static final double DAY_MS = 86_400_000.0d;

    public static final class Stats {
        public long successes;
        public long failures;
        public double playSeconds;
        public double stallSeconds;
        public double startupEmaSec = 2.0d;
        public double qualityScore = 0.50d;
        public long updatedAtMs;
        public int consecutiveFailures;
        public long circuitOpenUntilMs;
    }

    private final Map<String, Stats> sources = new HashMap<>();
    private final LinkedHashMap<String, Double> workModifiers =
            new LinkedHashMap<String, Double>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Double> eldest) {
                    return size() > MAX_WORK_MODIFIERS;
                }
            };
    private boolean dirty = false;

    public synchronized void recordSuccess(String sourceKey, String workId, double startupSeconds,
                                           int videoHeight, long nowMs) {
        if (sourceKey == null || sourceKey.length() == 0) return;
        Stats s = getOrCreate(sourceKey, nowMs);
        s.successes++;
        s.consecutiveFailures = 0;
        s.circuitOpenUntilMs = 0L;
        if (startupSeconds > 0.0d && !Double.isNaN(startupSeconds)) {
            s.startupEmaSec = s.successes == 1
                    ? startupSeconds
                    : (0.7d * s.startupEmaSec + 0.3d * startupSeconds);
        }
        if (videoHeight > 0) {
            s.qualityScore = qualityForHeight(videoHeight);
        }
        s.updatedAtMs = nowMs;
        adjustWorkDelta(workId, sourceKey, WORK_SUCCESS_STEP);
        dirty = true;
    }

    public synchronized void recordFailure(String sourceKey, String workId, long nowMs) {
        if (sourceKey == null || sourceKey.length() == 0) return;
        Stats s = getOrCreate(sourceKey, nowMs);
        s.failures++;
        s.consecutiveFailures++;
        if (s.consecutiveFailures >= CIRCUIT_FAILURE_THRESHOLD) {
            // Only open circuit when not already open so skipped requests never extend cooldown.
            if (nowMs >= s.circuitOpenUntilMs) {
                s.circuitOpenUntilMs = nowMs + CIRCUIT_COOLDOWN_MS;
            }
        }
        s.updatedAtMs = nowMs;
        adjustWorkDelta(workId, sourceKey, WORK_FAILURE_STEP);
        dirty = true;
    }

    public synchronized void recordPlaybackTelemetry(String sourceKey, double playDeltaSec,
                                                     double stallDeltaSec, long nowMs) {
        if (sourceKey == null || sourceKey.length() == 0) return;
        if (playDeltaSec <= 0.0d && stallDeltaSec <= 0.0d) return;
        Stats s = getOrCreate(sourceKey, nowMs);
        if (playDeltaSec > 0.0d) s.playSeconds += playDeltaSec;
        if (stallDeltaSec > 0.0d) s.stallSeconds += stallDeltaSec;
        s.updatedAtMs = nowMs;
        dirty = true;
    }

    public synchronized boolean isCircuitOpen(String sourceKey, long nowMs) {
        if (sourceKey == null || sourceKey.length() == 0) return false;
        Stats s = sources.get(sourceKey);
        if (s == null || s.circuitOpenUntilMs <= 0L) return false;
        if (nowMs >= s.circuitOpenUntilMs) {
            // Half-open recovery: clear breaker after cooldown expires.
            s.circuitOpenUntilMs = 0L;
            s.consecutiveFailures = 0;
            return false;
        }
        return true;
    }

    public synchronized double score(String sourceKey, String workId, long nowMs) {
        if (sourceKey == null || sourceKey.length() == 0) return BASELINE;
        Stats s = sources.get(sourceKey);
        double globalScore = BASELINE;
        if (s != null) {
            double availability = (s.successes + 1.0d) / (s.successes + s.failures + 2.0d);
            double stability = 1.0d - clamp01(s.stallSeconds / Math.max(s.playSeconds, PLAY_FLOOR_SEC));
            double speed = 1.0d - clamp01(s.startupEmaSec / SLOW_STARTUP_SEC);
            double quality = clamp01(s.qualityScore);
            double raw = W_AVAILABILITY * availability
                    + W_STABILITY * stability
                    + W_SPEED * speed
                    + W_QUALITY * quality;
            double ageDays = Math.max(0.0d, (nowMs - s.updatedAtMs) / DAY_MS);
            double decay = Math.pow(0.5d, ageDays / HALF_LIFE_DAYS);
            globalScore = decay * raw + (1.0d - decay) * BASELINE;
        }
        double delta = workDelta(workId, sourceKey);
        return clamp01(globalScore * (1.0d + delta));
    }

    /**
     * Sorts candidate source keys descending by health score while demoting circuit-broken keys.
     * Preserves original relative order on ties (stable sort).
     */
    public synchronized List<String> rankSources(List<String> keys, final String workId, final long nowMs) {
        if (keys == null || keys.size() <= 1) {
            return keys == null ? Collections.<String>emptyList() : new ArrayList<>(keys);
        }
        final Map<String, Double> cachedScores = new HashMap<>(keys.size());
        final Map<String, Boolean> cachedOpen = new HashMap<>(keys.size());
        for (String key : keys) {
            cachedScores.put(key, score(key, workId, nowMs));
            cachedOpen.put(key, isCircuitOpen(key, nowMs));
        }
        List<String> sorted = new ArrayList<>(keys);
        Collections.sort(sorted, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                boolean openA = Boolean.TRUE.equals(cachedOpen.get(a));
                boolean openB = Boolean.TRUE.equals(cachedOpen.get(b));
                if (openA != openB) return openA ? 1 : -1;
                double sa = cachedScores.get(a);
                double sb = cachedScores.get(b);
                return Double.compare(sb, sa);
            }
        });
        return sorted;
    }

    /**
     * Returns only sources whose circuit breaker is closed, or falls back to all sources if every
     * source is currently tripped (never leaves the user with zero searchable sources).
     */
    public synchronized List<String> selectHealthyOrFallback(List<String> keys, String workId, long nowMs) {
        List<String> ranked = rankSources(keys, workId, nowMs);
        List<String> healthy = new ArrayList<>(ranked.size());
        for (String key : ranked) {
            if (!isCircuitOpen(key, nowMs)) healthy.add(key);
        }
        return healthy.isEmpty() ? ranked : healthy;
    }

    public synchronized boolean isDirty() { return dirty; }

    public synchronized void saveAtomic(File targetFile) throws IOException {
        if (targetFile == null) return;
        File parent = targetFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(targetFile.getPath() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp);
             Writer writer = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
            writer.write("V1\n");
            for (Map.Entry<String, Stats> entry : sources.entrySet()) {
                Stats s = entry.getValue();
                writer.write("S\t" + sanitize(entry.getKey())
                        + "\t" + s.successes
                        + "\t" + s.failures
                        + "\t" + s.playSeconds
                        + "\t" + s.stallSeconds
                        + "\t" + s.startupEmaSec
                        + "\t" + s.qualityScore
                        + "\t" + s.updatedAtMs + "\n");
            }
            for (Map.Entry<String, Double> entry : workModifiers.entrySet()) {
                writer.write("W\t" + sanitize(entry.getKey()) + "\t" + entry.getValue() + "\n");
            }
            writer.flush();
            fos.getFD().sync();
        }
        if (targetFile.exists() && !targetFile.delete()) {
            // On POSIX renameTo atomically replaces target even without prior delete.
        }
        if (!tmp.renameTo(targetFile)) {
            tmp.delete();
            throw new IOException("failed to rename health store tmp file");
        }
        dirty = false;
    }

    public synchronized void load(File file) {
        if (file == null || !file.isFile()) return;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("S\t")) {
                    String[] p = line.split("\t");
                    if (p.length < 9) continue;
                    Stats s = new Stats();
                    s.successes = parseLong(p[2], 0L);
                    s.failures = parseLong(p[3], 0L);
                    s.playSeconds = parseDouble(p[4], 0.0d);
                    s.stallSeconds = parseDouble(p[5], 0.0d);
                    s.startupEmaSec = parseDouble(p[6], 2.0d);
                    s.qualityScore = parseDouble(p[7], 0.5d);
                    s.updatedAtMs = parseLong(p[8], 0L);
                    sources.put(p[1], s);
                } else if (line.startsWith("W\t")) {
                    String[] p = line.split("\t");
                    if (p.length < 3) continue;
                    double delta = parseDouble(p[2], 0.0d);
                    if (Math.abs(delta) <= WORK_DELTA_MAX) {
                        workModifiers.put(p[1], delta);
                    }
                }
            }
            dirty = false;
        } catch (Throwable ignored) {
            // Corrupt health file degrades gracefully to neutral baseline.
        }
    }

    private Stats getOrCreate(String sourceKey, long nowMs) {
        Stats s = sources.get(sourceKey);
        if (s == null) {
            s = new Stats();
            s.updatedAtMs = nowMs;
            sources.put(sourceKey, s);
        }
        return s;
    }

    private void adjustWorkDelta(String workId, String sourceKey, double step) {
        if (workId == null || workId.length() == 0) return;
        String k = workId + "|" + sourceKey;
        Double prev = workModifiers.get(k);
        double next = (prev == null ? 0.0d : prev) + step;
        next = Math.max(-WORK_DELTA_MAX, Math.min(WORK_DELTA_MAX, next));
        workModifiers.put(k, next);
    }

    private double workDelta(String workId, String sourceKey) {
        if (workId == null || workId.length() == 0) return 0.0d;
        Double v = workModifiers.get(workId + "|" + sourceKey);
        return v == null ? 0.0d : v;
    }

    private static double qualityForHeight(int height) {
        if (height >= 2160) return 1.0d;
        if (height >= 1080) return 0.75d;
        if (height >= 720) return 0.50d;
        return 0.25d;
    }

    private static double clamp01(double v) {
        if (Double.isNaN(v) || v < 0.0d) return 0.0d;
        return Math.min(1.0d, v);
    }

    private static String sanitize(String s) {
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private static long parseLong(String s, long fallback) {
        try { return Long.parseLong(s); } catch (NumberFormatException ignored) { return fallback; }
    }

    private static double parseDouble(String s, double fallback) {
        try {
            double v = Double.parseDouble(s);
            return Double.isNaN(v) || Double.isInfinite(v) ? fallback : v;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
