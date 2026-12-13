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
        default String actor(T item) { return null; }
        default String director(T item) { return null; }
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

    private static final class Bucket<T> {
        String key;
        final String normTitle;
        int knownYear;
        final List<T> items = new ArrayList<>(4);

        Bucket(String key, String normTitle, int knownYear) {
            this.key = key;
            this.normTitle = normTitle;
            this.knownYear = knownYear;
        }
    }

    private final Adapter<T> adapter;
    private final HealthLookup health;
    private final M3u8AdRuleSet adRules;
    private final boolean filterAdult;
    private final boolean allowPersonMatch;
    private final String rawQuery;
    private final Map<String, List<Bucket<T>>> bucketsByNorm = new LinkedHashMap<>();
    private final List<Bucket<T>> allBuckets = new ArrayList<>();

    public SearchAggregator(String query, Adapter<T> adapter, HealthLookup health,
                            M3u8AdRuleSet adRules, boolean filterAdult) {
        this(query, adapter, health, adRules, filterAdult, true);
    }

    public SearchAggregator(String query, Adapter<T> adapter, HealthLookup health,
                            M3u8AdRuleSet adRules, boolean filterAdult, boolean allowPersonMatch) {
        this.rawQuery = query == null ? "" : query;
        this.adapter = adapter;
        this.health = health;
        this.adRules = adRules == null ? M3u8AdRuleSet.getActive() : adRules;
        this.filterAdult = filterAdult;
        this.allowPersonMatch = allowPersonMatch;
    }

    /**
     * Adds an item if it passes adult, excluded-entry, and search-query relevance checks.
     * Merges entries whose normalized title matches unless both carry distinct valid years (> 1900),
     * preventing year=0 vs year=2008 from splitting the same work into duplicate cards.
     *
     * @return true if this item created a brand new title group, false if filtered or merged.
     */
    public synchronized boolean add(T item) {
        if (item == null) return false;
        String title = adapter.title(item);
        String type = adapter.typeName(item);
        String sourceKey = adapter.sourceKey(item);
        String vodId = adapter.vodId(item);
        String actor = adapter.actor(item);
        String director = adapter.director(item);

        if (filterAdult && TitleNormalizer.isAdultContent(type, title)) return false;
        if (adRules != null && adRules.isExcludedRecord(sourceKey, null, vodId)) return false;
        if (!TitleNormalizer.matchesSearchQuery(rawQuery, title, actor, director, allowPersonMatch)) {
            return false;
        }

        String norm = TitleNormalizer.normalize(title);
        if (norm.length() == 0) norm = title == null ? "" : title.trim();
        int year = adapter.year(item);
        int validYear = year > 1900 ? year : 0;

        List<Bucket<T>> candidates = bucketsByNorm.get(norm);
        if (candidates == null) {
            candidates = new ArrayList<>(2);
            bucketsByNorm.put(norm, candidates);
        }

        Bucket<T> target = null;
        for (Bucket<T> candidate : candidates) {
            if (validYear == 0 || candidate.knownYear == 0 || candidate.knownYear == validYear) {
                target = candidate;
                break;
            }
        }

        if (target == null) {
            String key = validYear > 0 ? (norm + "|" + validYear) : norm;
            Bucket<T> bucket = new Bucket<>(key, norm, validYear);
            bucket.items.add(item);
            candidates.add(bucket);
            allBuckets.add(bucket);
            return true;
        }

        if (target.knownYear == 0 && validYear > 0) {
            target.knownYear = validYear;
            target.key = norm + "|" + validYear;
        }
        // Avoid duplicate (sourceKey, vodId) within the same group.
        for (T existing : target.items) {
            if (safeEquals(adapter.sourceKey(existing), sourceKey)
                    && safeEquals(adapter.vodId(existing), vodId)) {
                return false;
            }
        }
        target.items.add(item);
        return false;
    }

    public synchronized List<Group<T>> rankedGroups() {
        List<Group<T>> result = new ArrayList<>(allBuckets.size());
        for (Bucket<T> bucket : allBuckets) {
            List<T> items = new ArrayList<>(bucket.items);
            Collections.sort(items, new Comparator<T>() {
                @Override
                public int compare(T a, T b) {
                    return Double.compare(itemRank(b), itemRank(a));
                }
            });
            result.add(new Group<>(bucket.key, items.get(0), Collections.unmodifiableList(items)));
        }
        Collections.sort(result, new Comparator<Group<T>>() {
            @Override
            public int compare(Group<T> a, Group<T> b) {
                return Double.compare(groupRank(b), groupRank(a));
            }
        });
        return result;
    }

    /**
     * Returns all ranked candidate items belonging to the same aggregated title group as {@code item}.
     */
    public synchronized List<T> alternativesFor(T item) {
        if (item == null) return Collections.emptyList();
        String sourceKey = adapter.sourceKey(item);
        String vodId = adapter.vodId(item);
        Bucket<T> matched = null;
        for (Bucket<T> bucket : allBuckets) {
            for (T existing : bucket.items) {
                if (safeEquals(adapter.sourceKey(existing), sourceKey)
                        && safeEquals(adapter.vodId(existing), vodId)) {
                    matched = bucket;
                    break;
                }
            }
            if (matched != null) break;
        }
        if (matched == null) {
            String title = adapter.title(item);
            String norm = TitleNormalizer.normalize(title);
            if (norm.length() == 0) norm = title == null ? "" : title.trim();
            List<Bucket<T>> candidates = bucketsByNorm.get(norm);
            if (candidates != null && !candidates.isEmpty()) {
                int validYear = adapter.year(item) > 1900 ? adapter.year(item) : 0;
                for (Bucket<T> candidate : candidates) {
                    if (validYear == 0 || candidate.knownYear == 0 || candidate.knownYear == validYear) {
                        matched = candidate;
                        break;
                    }
                }
            }
        }
        if (matched == null || matched.items.isEmpty()) {
            return Collections.singletonList(item);
        }
        List<T> items = new ArrayList<>(matched.items);
        Collections.sort(items, new Comparator<T>() {
            @Override
            public int compare(T a, T b) {
                return Double.compare(itemRank(b), itemRank(a));
            }
        });
        return Collections.unmodifiableList(items);
    }

    public synchronized void clear() {
        bucketsByNorm.clear();
        allBuckets.clear();
    }

    public synchronized int groupCount() {
        return allBuckets.size();
    }

    private double groupRank(Group<T> group) {
        double base = itemRank(group.primary);
        // Small boost for titles corroborated by multiple sources.
        return base + Math.min(0.15d, (group.sourceCount() - 1) * 0.03d);
    }

    private double itemRank(T item) {
        double relevance = TitleNormalizer.titleRelevanceScore(
                rawQuery, adapter.title(item), adapter.note(item), adapter.actor(item), adapter.director(item));
        double sourceScore = health == null ? 0.5d : health.score(adapter.sourceKey(item));
        return relevance + sourceScore;
    }

    private static boolean safeEquals(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}
