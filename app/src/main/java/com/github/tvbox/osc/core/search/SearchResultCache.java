package com.github.tvbox.osc.core.search;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Bounded short-TTL cache for per-source search results plus session memory of search-unsupported
 * endpoints (e.g. CMS sites returning "暂不支持搜索" or HTTP 404/410).
 *
 * Eliminates repeated-search result fluctuation caused by MacCMS rate limits and dead endpoints
 * starving OkHttp connection pools, without ever caching transient network failures.
 */
public final class SearchResultCache<V> {
    public interface Clock {
        long nowMs();
    }

    public static final int DEFAULT_MAX_RESULTS = 512;
    public static final long DEFAULT_RESULT_TTL_MS = 120_000L;
    public static final int DEFAULT_MAX_UNSUPPORTED = 256;
    public static final long DEFAULT_UNSUPPORTED_TTL_MS = 30L * 60_000L;

    public static final class Lookup<V> {
        public final boolean hit;
        public final V value;

        private Lookup(boolean hit, V value) {
            this.hit = hit;
            this.value = value;
        }

        public static <V> Lookup<V> miss() {
            return new Lookup<>(false, null);
        }

        public static <V> Lookup<V> of(V value) {
            return new Lookup<>(true, value);
        }
    }

    private static final class CacheEntry<V> {
        final V value;
        final long expiresAtMs;

        CacheEntry(V value, long expiresAtMs) {
            this.value = value;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final long resultTtlMs;
    private final long unsupportedTtlMs;
    private final Clock clock;
    private final LinkedHashMap<String, CacheEntry<V>> results;
    private final LinkedHashMap<String, Long> unsupportedSources;

    public SearchResultCache() {
        this(DEFAULT_MAX_RESULTS, DEFAULT_RESULT_TTL_MS,
                DEFAULT_MAX_UNSUPPORTED, DEFAULT_UNSUPPORTED_TTL_MS, System::currentTimeMillis);
    }

    public SearchResultCache(final int maxResults, long resultTtlMs,
                             final int maxUnsupported, long unsupportedTtlMs, Clock clock) {
        this.resultTtlMs = Math.max(0L, resultTtlMs);
        this.unsupportedTtlMs = Math.max(0L, unsupportedTtlMs);
        this.clock = clock == null ? System::currentTimeMillis : clock;
        final int resCap = Math.max(1, maxResults);
        final int unsupCap = Math.max(1, maxUnsupported);
        this.results = new LinkedHashMap<String, CacheEntry<V>>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CacheEntry<V>> eldest) {
                return size() > resCap;
            }
        };
        this.unsupportedSources = new LinkedHashMap<String, Long>(32, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                return size() > unsupCap;
            }
        };
    }

    public synchronized Lookup<V> get(String sourceKey, String query) {
        String key = cacheKey(sourceKey, query);
        if (key == null) return Lookup.miss();
        CacheEntry<V> entry = results.get(key);
        if (entry == null) return Lookup.miss();
        if (clock.nowMs() >= entry.expiresAtMs) {
            results.remove(key);
            return Lookup.miss();
        }
        return Lookup.of(entry.value);
    }

    public synchronized void put(String sourceKey, String query, V value) {
        String key = cacheKey(sourceKey, query);
        if (key == null || resultTtlMs <= 0L) return;
        results.put(key, new CacheEntry<>(value, clock.nowMs() + resultTtlMs));
        unsupportedSources.remove(sourceKey);
    }

    public synchronized void markUnsupported(String sourceKey) {
        if (sourceKey == null || sourceKey.length() == 0 || unsupportedTtlMs <= 0L) return;
        unsupportedSources.put(sourceKey, clock.nowMs() + unsupportedTtlMs);
    }

    public synchronized boolean isUnsupported(String sourceKey) {
        if (sourceKey == null || sourceKey.length() == 0) return false;
        Long expiresAt = unsupportedSources.get(sourceKey);
        if (expiresAt == null) return false;
        if (clock.nowMs() >= expiresAt) {
            unsupportedSources.remove(sourceKey);
            return false;
        }
        return true;
    }

    /** Detects explicit MacCMS / Spider unsupported-search plain-text payloads. */
    public static boolean isUnsupportedResponsePayload(String body) {
        if (body == null) return false;
        String trimmed = body.trim();
        if (trimmed.length() == 0 || trimmed.length() > 160) return false;
        return trimmed.contains("暂不支持搜索")
                || trimmed.contains("搜索已关闭")
                || trimmed.contains("禁止搜索")
                || trimmed.contains("不支持搜索");
    }

    /** Detects transient MacCMS rate-limit responses that must NOT be cached as empty. */
    public static boolean isRateLimitedPayload(String body) {
        if (body == null) return false;
        String trimmed = body.trim();
        if (trimmed.length() == 0 || trimmed.length() > 240) return false;
        return trimmed.contains("不要频繁")
                || trimmed.contains("操作过于频繁")
                || trimmed.contains("请稍后再试")
                || trimmed.contains("搜索间隔");
    }

    public synchronized void clear() {
        results.clear();
        unsupportedSources.clear();
    }

    public synchronized int size() {
        return results.size();
    }

    private static String cacheKey(String sourceKey, String query) {
        if (sourceKey == null || sourceKey.length() == 0 || query == null) return null;
        String q = query.trim().toLowerCase(Locale.US);
        if (q.length() == 0) return null;
        return sourceKey + "\u0000" + q;
    }
}
