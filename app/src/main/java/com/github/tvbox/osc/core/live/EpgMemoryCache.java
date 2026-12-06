package com.github.tvbox.osc.core.live;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded LRU + TTL memory cache for Live TV EPG program lists.
 * Replaces unbounded static Hashtable storage and guarantees bounded RAM usage on low-end TVs.
 */
public final class EpgMemoryCache<V> {
    public static final int DEFAULT_MAX_ENTRIES = 64;
    public static final long DEFAULT_TTL_MS = 30L * 60L * 1000L;

    private static final class CacheEntry<V> {
        final V value;
        final long expiresAtMs;

        CacheEntry(V value, long expiresAtMs) {
            this.value = value;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final int maxEntries;
    private final long ttlMs;
    private final LinkedHashMap<String, CacheEntry<V>> cache;

    public EpgMemoryCache() {
        this(DEFAULT_MAX_ENTRIES, DEFAULT_TTL_MS);
    }

    public EpgMemoryCache(int maxEntries, long ttlMs) {
        this.maxEntries = Math.max(1, maxEntries);
        this.ttlMs = Math.max(1L, ttlMs);
        this.cache = new LinkedHashMap<String, CacheEntry<V>>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CacheEntry<V>> eldest) {
                return size() > EpgMemoryCache.this.maxEntries;
            }
        };
    }

    public synchronized V get(String key, long nowMs) {
        if (key == null) return null;
        CacheEntry<V> entry = cache.get(key);
        if (entry == null) return null;
        if (nowMs >= entry.expiresAtMs) {
            cache.remove(key);
            return null;
        }
        return entry.value;
    }

    public synchronized void put(String key, V value, long nowMs) {
        if (key == null || value == null) return;
        cache.put(key, new CacheEntry<>(value, nowMs + ttlMs));
    }

    public synchronized boolean containsFresh(String key, long nowMs) {
        return get(key, nowMs) != null;
    }

    public synchronized void clear() {
        cache.clear();
    }

    public synchronized int size() {
        return cache.size();
    }
}
