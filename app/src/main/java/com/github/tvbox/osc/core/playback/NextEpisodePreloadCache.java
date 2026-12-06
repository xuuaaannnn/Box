package com.github.tvbox.osc.core.playback;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Revision-guarded cache for silently preloaded next-episode playback info.
 * Manual source/line changes bump the revision so late async callbacks never leak stale URLs.
 */
public final class NextEpisodePreloadCache {
    public static final long DEFAULT_TTL_MS = 180_000L;

    public static final class Entry {
        public final String cacheKey;
        public final String playUrl;
        public final Map<String, String> headers;
        public final long expiresAtMs;
        public final long revision;

        Entry(String cacheKey, String playUrl, Map<String, String> headers, long expiresAtMs, long revision) {
            this.cacheKey = cacheKey;
            this.playUrl = playUrl;
            this.headers = headers == null ? Collections.<String, String>emptyMap()
                    : Collections.unmodifiableMap(new HashMap<>(headers));
            this.expiresAtMs = expiresAtMs;
            this.revision = revision;
        }
    }

    private long revision = 0L;
    private Entry current = null;

    public static String key(String sourceKey, String vodId, String playFlag, int playIndex) {
        return (sourceKey == null ? "" : sourceKey) + "|"
                + (vodId == null ? "" : vodId) + "|"
                + (playFlag == null ? "" : playFlag) + "|"
                + playIndex;
    }

    public synchronized long currentRevision() {
        return revision;
    }

    public synchronized long invalidate() {
        revision++;
        current = null;
        return revision;
    }

    public synchronized boolean putIfRevisionMatches(long expectedRevision, String cacheKey,
                                                     String playUrl, Map<String, String> headers,
                                                     long nowMs) {
        if (expectedRevision != revision || cacheKey == null || playUrl == null || playUrl.length() == 0) {
            return false;
        }
        current = new Entry(cacheKey, playUrl, headers, nowMs + DEFAULT_TTL_MS, expectedRevision);
        return true;
    }

    public synchronized Entry consume(String cacheKey, long nowMs) {
        if (current == null || cacheKey == null) return null;
        if (!cacheKey.equals(current.cacheKey) || nowMs > current.expiresAtMs) {
            if (nowMs > current.expiresAtMs) current = null;
            return null;
        }
        Entry hit = current;
        current = null;
        return hit;
    }

    public synchronized boolean hasFresh(String cacheKey, long nowMs) {
        return current != null && cacheKey != null
                && cacheKey.equals(current.cacheKey)
                && nowMs <= current.expiresAtMs;
    }
}
