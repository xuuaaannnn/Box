package com.github.tvbox.osc.core.search;

import com.github.tvbox.osc.core.playback.M3u8AdRuleSet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Multi-source search result filter, deduplicator, and relevance ranker.
 * Eliminates duplicate cards across sources, filters adult shelves and burned-in ad records,
 * and prioritizes exact title matches and healthier sources.
 */
public final class SearchAggregator<T> {
    public interface Adapter<T> {
        String sourceKey(T item);
        String vodId(T item);
        String title(T item);
        String typeName(T item);
        String note(T item);
        int year(T item);
    }

    public interface HealthLookup {
        double score(String sourceKey);
    }

    public static final class Group<T> {
        public final String groupKey;
        public final T primary;
        public final List<T> alternatives;

        Group(String groupKey, T primary, List<T> alternatives) {
            this.groupKey = groupKey;
            this.primary = primary;
            this.alternatives = alternatives;
        }

        public int sourceCount() { return alternatives.size(); }
    }

    private final Adapter<T> adapter;
    private final HealthLookup health;
    private final M3u8AdRuleSet adRules;
    private final boolean filterAdult;
    private final String normalizedQuery;
    private final Map<String, List<T>> grouped = new LinkedHashMap<>();

    public SearchAggregator(String query, Adapter<T> adapter, HealthLookup health,
                            M3u8AdRuleSet adRules, boolean filterAdult) {
        this.normalizedQuery = TitleNormalizer.normalize(query);
        this.adapter = adapter;
        this.health = health;
        this.adRules = adRules == null ? M3u8AdRuleSet.getActive() : adRules;
        this.filterAdult = filterAdult;
    }

    /**
     * Adds an item if it passes adult/excluded-record checks.
     * Returns true if this item created a brand new title group (i.e., should be appended
     * to a deduplicated feed), false if filtered out or merged into an existing group.
     */
    public synchronized boolean add(T item) {
        if (item == null) return false;
        String title = adapter.title(item);
        String type = adapter.typeName(item);
        String sourceKey = adapter.sourceKey(item);
        String vodId = adapter.vodId(item);

        if (filterAdult && TitleNormalizer.isAdultContent(type, title)) return false;
        if (adRules != null && adRules.isExcludedRecord(sourceKey, null, vodId)) return false;

        String norm = TitleNormalizer.normalize(title);
        if (norm.length() == 0) norm = title == null ? "" : title.trim();
        int year = adapter.year(item);
        String key = year > 1900 ? (norm + "|" + year) : norm;

        List<T> bucket = grouped.get(key);
        if (bucket == null) {
            bucket = new ArrayList<>(4);
            bucket.add(item);
            grouped.put(key, bucket);
            return true;
        }
        // Avoid duplicate (sourceKey, vodId) within the same group.
        for (T existing : bucket) {
            if (safeEquals(adapter.sourceKey(existing), sourceKey)
                    && safeEquals(adapter.vodId(existing), vodId)) {
                return false;
            }
        }
        bucket.add(item);
        return false;
    }

    public synchronized List<Group<T>> rankedGroups() {
        List<Group<T>> result = new ArrayList<>(grouped.size());
        for (Map.Entry<String, List<T>> entry : grouped.entrySet()) {
            List<T> items = new ArrayList<>(entry.getValue());
            Collections.sort(items, new Comparator<T>() {
                @Override
                public int compare(T a, T b) {
                    return Double.compare(itemRank(b), itemRank(a));
                }
            });
            result.add(new Group<>(entry.getKey(), items.get(0), Collections.unmodifiableList(items)));
        }
        Collections.sort(result, new Comparator<Group<T>>() {
            @Override
            public int compare(Group<T> a, Group<T> b) {
                return Double.compare(groupRank(b), groupRank(a));
            }
        });
        return result;
    }

    public synchronized void clear() {
        grouped.clear();
    }

    public synchronized int groupCount() {
        return grouped.size();
    }

    private double groupRank(Group<T> group) {
        double base = itemRank(group.primary);
        // Small boost for titles corroborated by multiple sources.
        return base + Math.min(0.15d, (group.sourceCount() - 1) * 0.03d);
    }

    private double itemRank(T item) {
        String norm = TitleNormalizer.normalize(adapter.title(item));
        double relevance = 0.0d;
        if (normalizedQuery.length() > 0) {
            if (norm.equals(normalizedQuery)) relevance = 2.0d;
            else if (norm.startsWith(normalizedQuery)) relevance = 1.2d;
            else if (norm.contains(normalizedQuery)) relevance = 0.7d;
        }
        if (TitleNormalizer.isTrailer(adapter.title(item), adapter.note(item))) {
            relevance -= 0.8d;
        }
        double sourceScore = health == null ? 0.5d : health.score(adapter.sourceKey(item));
        return relevance + sourceScore;
    }

    private static boolean safeEquals(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}
