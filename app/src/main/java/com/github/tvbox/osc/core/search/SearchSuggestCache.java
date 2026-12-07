package com.github.tvbox.osc.core.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Zero-maintenance bounded LRU + TTL session cache and normalization helper for online
 * search-suggestion APIs (Tencent primary + iQIYI fallback + local search-history hints).
 */
public final class SearchSuggestCache {
    public interface Clock {
        long nowMs();
    }

    public static final int DEFAULT_MAX_ENTRIES = 64;
    public static final long DEFAULT_TTL_MS = 10L * 60_000L;

    private static final class CacheEntry {
        final List<String> suggestions;
        final long expiresAtMs;

        CacheEntry(List<String> suggestions, long expiresAtMs) {
            this.suggestions = suggestions;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final long ttlMs;
    private final Clock clock;
    private final LinkedHashMap<String, CacheEntry> cache;

    public SearchSuggestCache() {
        this(DEFAULT_MAX_ENTRIES, DEFAULT_TTL_MS, System::currentTimeMillis);
    }

    public SearchSuggestCache(final int maxEntries, long ttlMs, Clock clock) {
        this.ttlMs = Math.max(0L, ttlMs);
        this.clock = clock == null ? System::currentTimeMillis : clock;
        final int cap = Math.max(1, maxEntries);
        this.cache = new LinkedHashMap<String, CacheEntry>(32, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                return size() > cap;
            }
        };
    }

    public synchronized List<String> get(String rawQuery) {
        String key = normalizeKey(rawQuery);
        if (key == null) return null;
        CacheEntry entry = cache.get(key);
        if (entry == null) return null;
        if (clock.nowMs() >= entry.expiresAtMs) {
            cache.remove(key);
            return null;
        }
        return new ArrayList<>(entry.suggestions);
    }

    public synchronized void put(String rawQuery, List<String> suggestions) {
        String key = normalizeKey(rawQuery);
        if (key == null || ttlMs <= 0L || suggestions == null || suggestions.isEmpty()) return;
        List<String> clean = normalizeSuggestions(suggestions, 50);
        if (clean.isEmpty()) return;
        cache.put(key, new CacheEntry(Collections.unmodifiableList(clean), clock.nowMs() + ttlMs));
    }

    public synchronized void clear() {
        cache.clear();
    }

    public synchronized int size() {
        return cache.size();
    }

    /** Strips inline HTML highlight tags (e.g. {@code <hl>}), trims, and deduplicates preserving order. */
    public static List<String> normalizeSuggestions(List<String> raw, int limit) {
        if (limit <= 0 || raw == null || raw.isEmpty()) return new ArrayList<>();
        Set<String> out = new LinkedHashSet<>();
        for (String item : raw) {
            if (out.size() >= limit) break;
            if (item == null) continue;
            String clean = stripHighlightTags(item).trim();
            if (clean.length() > 0) out.add(clean);
        }
        return new ArrayList<>(out);
    }

    /** Matches local user search history items containing the query (case-insensitive). */
    public static List<String> matchHistory(String rawQuery, List<String> history, int limit) {
        if (limit <= 0 || history == null || history.isEmpty()) return new ArrayList<>();
        String key = normalizeKey(rawQuery);
        if (key == null) return new ArrayList<>();
        Set<String> out = new LinkedHashSet<>();
        for (String item : history) {
            if (out.size() >= limit) break;
            if (item == null) continue;
            String trimmed = item.trim();
            if (trimmed.length() == 0) continue;
            if (trimmed.toLowerCase(Locale.US).contains(key)) {
                out.add(trimmed);
            }
        }
        return new ArrayList<>(out);
    }

    /** Merges online suggestions ahead of deduplicated local history hints. */
    public static List<String> mergeSuggestions(List<String> online, List<String> historyHints, int limit) {
        if (limit <= 0) return new ArrayList<>();
        Set<String> merged = new LinkedHashSet<>();
        addCleanUpTo(merged, online, limit);
        addCleanUpTo(merged, historyHints, limit);
        return new ArrayList<>(merged);
    }

    private static void addCleanUpTo(Set<String> out, List<String> src, int limit) {
        if (src == null) return;
        for (String raw : src) {
            if (out.size() >= limit) return;
            if (raw == null) continue;
            String clean = stripHighlightTags(raw).trim();
            if (clean.length() > 0) out.add(clean);
        }
    }

    private static String normalizeKey(String raw) {
        if (raw == null) return null;
        String q = raw.trim().toLowerCase(Locale.US);
        return q.length() == 0 ? null : q;
    }

    private static String stripHighlightTags(String s) {
        if (s.indexOf('<') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        boolean inTag = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '<') {
                inTag = true;
            } else if (c == '>') {
                inTag = false;
            } else if (!inTag) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
