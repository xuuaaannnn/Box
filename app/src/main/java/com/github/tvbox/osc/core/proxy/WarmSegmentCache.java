package com.github.tvbox.osc.core.proxy;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded in-memory LRU+TTL warm cache for HLS keys and first segments.
 * Enables zero-waste reuse between preloading/probing and player segment fetches.
 */
public final class WarmSegmentCache {
    public static final int DEFAULT_MAX_BYTES = 12 * 1024 * 1024;
    public static final int LOW_RAM_MAX_BYTES = 6 * 1024 * 1024;
    public static final int MAX_ITEM_BYTES = 4 * 1024 * 1024;
    public static final long DEFAULT_TTL_MS = 180_000L;

    public interface Clock { long nowMs(); }

    public static final class Entry {
        public final byte[] data;
        public final String contentType;
        public final long expiresAtMs;

        Entry(byte[] data, String contentType, long expiresAtMs) {
            this.data = data;
            this.contentType = contentType;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final int maxBytes;
    private final int maxItemBytes;
    private final long ttlMs;
    private final Clock clock;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private int currentBytes = 0;

    public WarmSegmentCache(int maxBytes, int maxItemBytes, long ttlMs, Clock clock) {
        if (maxBytes <= 0 || maxItemBytes <= 0 || ttlMs <= 0 || clock == null) {
            throw new IllegalArgumentException("invalid warm cache config");
        }
        this.maxBytes = maxBytes;
        this.maxItemBytes = Math.min(maxItemBytes, maxBytes);
        this.ttlMs = ttlMs;
        this.clock = clock;
    }

    public WarmSegmentCache(int maxBytes) {
        this(maxBytes, MAX_ITEM_BYTES, DEFAULT_TTL_MS, System::currentTimeMillis);
    }

    public synchronized boolean put(String url, byte[] data, String contentType) {
        if (url == null || url.length() == 0 || data == null || data.length == 0) return false;
        if (data.length > maxItemBytes) return false;
        long now = clock.nowMs();
        purgeExpiredLocked(now);
        Entry prev = entries.remove(url);
        if (prev != null) currentBytes -= prev.data.length;
        while (currentBytes + data.length > maxBytes && !entries.isEmpty()) {
            Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator();
            Map.Entry<String, Entry> eldest = it.next();
            currentBytes -= eldest.getValue().data.length;
            it.remove();
        }
        if (currentBytes + data.length > maxBytes) return false;
        entries.put(url, new Entry(data, contentType, now + ttlMs));
        currentBytes += data.length;
        return true;
    }

    public synchronized Entry get(String url) {
        if (url == null || url.length() == 0) return null;
        Entry entry = entries.get(url);
        if (entry == null) return null;
        if (clock.nowMs() > entry.expiresAtMs) {
            entries.remove(url);
            currentBytes -= entry.data.length;
            return null;
        }
        return entry;
    }

    public synchronized void clear() {
        entries.clear();
        currentBytes = 0;
    }

    public synchronized int sizeBytes() { return currentBytes; }
    public synchronized int sizeEntries() { return entries.size(); }

    private void purgeExpiredLocked(long now) {
        Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Entry> item = it.next();
            if (now > item.getValue().expiresAtMs) {
                currentBytes -= item.getValue().data.length;
                it.remove();
            }
        }
    }
}
