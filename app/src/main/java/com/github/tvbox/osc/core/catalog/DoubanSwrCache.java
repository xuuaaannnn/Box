package com.github.tvbox.osc.core.catalog;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Stale-While-Revalidate (SWR) memory + atomic disk cache for Douban catalog JSON pages.
 * Serves cached pages immediately on warm start and degrades gracefully when Douban
 * rate-limits or returns transient errors.
 */
public final class DoubanSwrCache {
    public static final long DEFAULT_FRESH_TTL_MS = 10L * 60L * 1000L;       // 10 min
    public static final long DEFAULT_STALE_TTL_MS = 24L * 60L * 60L * 1000L; // 24 hours
    public static final int DEFAULT_MAX_MEMORY_ENTRIES = 48;
    public static final int MAX_PAYLOAD_CHARS = 512 * 1024;

    public interface Clock { long nowMs(); }

    public enum Freshness {
        FRESH,
        STALE
    }

    public static final class CachedPage {
        public final String payload;
        public final long savedAtMs;
        public final Freshness freshness;

        CachedPage(String payload, long savedAtMs, Freshness freshness) {
            this.payload = payload;
            this.savedAtMs = savedAtMs;
            this.freshness = freshness;
        }

        public boolean isFresh() { return freshness == Freshness.FRESH; }
    }

    private static final class StoredEntry {
        final String payload;
        final long savedAtMs;

        StoredEntry(String payload, long savedAtMs) {
            this.payload = payload;
            this.savedAtMs = savedAtMs;
        }
    }

    private final File diskDir;
    private final long freshTtlMs;
    private final long staleTtlMs;
    private final int maxMemoryEntries;
    private final Clock clock;
    private final LinkedHashMap<String, StoredEntry> memory;

    public DoubanSwrCache(File diskDir, long freshTtlMs, long staleTtlMs, int maxMemoryEntries, Clock clock) {
        if (freshTtlMs < 0L || staleTtlMs < freshTtlMs || maxMemoryEntries <= 0 || clock == null) {
            throw new IllegalArgumentException("invalid SWR cache parameters");
        }
        this.diskDir = diskDir;
        this.freshTtlMs = freshTtlMs;
        this.staleTtlMs = staleTtlMs;
        this.maxMemoryEntries = maxMemoryEntries;
        this.clock = clock;
        this.memory = new LinkedHashMap<String, StoredEntry>(32, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, StoredEntry> eldest) {
                return size() > DoubanSwrCache.this.maxMemoryEntries;
            }
        };
    }

    public DoubanSwrCache(File diskDir) {
        this(diskDir, DEFAULT_FRESH_TTL_MS, DEFAULT_STALE_TTL_MS,
                DEFAULT_MAX_MEMORY_ENTRIES, System::currentTimeMillis);
    }

    public static String cacheKeyFor(String categoryId, int page, Map<String, String> query) {
        StringBuilder sb = new StringBuilder();
        sb.append(categoryId == null ? "" : categoryId).append('|').append(page);
        if (query != null && !query.isEmpty()) {
            TreeMap<String, String> sorted = new TreeMap<>(query);
            for (Map.Entry<String, String> e : sorted.entrySet()) {
                sb.append('|').append(e.getKey()).append('=').append(e.getValue() == null ? "" : e.getValue());
            }
        }
        return sha256Hex(sb.toString());
    }

    public synchronized CachedPage get(String key) {
        if (key == null || key.length() == 0) return null;
        long now = clock.nowMs();
        StoredEntry entry = memory.get(key);
        if (entry == null) {
            entry = readFromDisk(key);
            if (entry != null) memory.put(key, entry);
        }
        if (entry == null) return null;
        long age = Math.max(0L, now - entry.savedAtMs);
        if (age > staleTtlMs) {
            memory.remove(key);
            deleteFromDisk(key);
            return null;
        }
        Freshness freshness = age <= freshTtlMs ? Freshness.FRESH : Freshness.STALE;
        return new CachedPage(entry.payload, entry.savedAtMs, freshness);
    }

    public synchronized void put(String key, String payload) {
        if (key == null || key.length() == 0 || payload == null || payload.length() == 0) return;
        if (payload.length() > MAX_PAYLOAD_CHARS) return;
        long now = clock.nowMs();
        StoredEntry entry = new StoredEntry(payload, now);
        memory.put(key, entry);
        writeToDiskAtomic(key, entry);
    }

    public synchronized void clear() {
        memory.clear();
        if (diskDir != null && diskDir.isDirectory()) {
            File[] files = diskDir.listFiles();
            if (files != null) {
                for (File f : files) f.delete();
            }
        }
    }

    private File fileForKey(String key) {
        if (diskDir == null) return null;
        return new File(diskDir, key + ".swr");
    }

    private StoredEntry readFromDisk(String key) {
        File file = fileForKey(key);
        if (file == null || !file.isFile()) return null;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String tsLine = reader.readLine();
            if (tsLine == null) return null;
            long savedAt = Long.parseLong(tsLine.trim());
            StringBuilder body = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = reader.read(buf)) != -1) {
                if (body.length() + n > MAX_PAYLOAD_CHARS) return null;
                body.append(buf, 0, n);
            }
            if (body.length() == 0) return null;
            return new StoredEntry(body.toString(), savedAt);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void writeToDiskAtomic(String key, StoredEntry entry) {
        File target = fileForKey(key);
        if (target == null) return;
        try {
            if (!diskDir.exists()) diskDir.mkdirs();
            File tmp = new File(target.getPath() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp);
                 Writer writer = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
                writer.write(Long.toString(entry.savedAtMs));
                writer.write('\n');
                writer.write(entry.payload);
                writer.flush();
                fos.getFD().sync();
            }
            if (target.exists()) target.delete();
            if (!tmp.renameTo(target)) tmp.delete();
        } catch (IOException ignored) {
            // Disk cache persistence is best-effort.
        }
    }

    private void deleteFromDisk(String key) {
        File target = fileForKey(key);
        if (target != null && target.exists()) target.delete();
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(32);
            for (int i = 0; i < 16 && i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                if (v < 16) hex.append('0');
                hex.append(Integer.toHexString(v));
            }
            return hex.toString();
        } catch (Exception ignored) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
