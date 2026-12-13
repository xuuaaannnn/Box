package com.github.tvbox.osc.core.playback;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Source-scoped HLS ad filtering rules.
 * Pure Java 8 (API 21 safe), zero Android or third-party dependencies.
 */
public final class M3u8AdRuleSet {
    public static final double DEFAULT_MAX_DROP_RATIO = 0.15d;
    public static final double DEFAULT_MAX_CONTIGUOUS_DROP_SECONDS = 90.0d;
    public static final double DEFAULT_FOREIGN_BLOCK_MAX_SECONDS = 60.0d;
    public static final double DEFAULT_FINGERPRINT_TOLERANCE = 0.04d;

    /** Reserved ad directory prefix must have 2..6 concrete path segments (never root "/"). */
    private static final Pattern VALID_AD_PATH = Pattern.compile("^/(?:[A-Za-z0-9_-]+/){2,6}$");

    public static final class SourceRule {
        public final String key;
        public final List<String> hostAliases;
        public final List<String> adPaths;
        public final List<double[]> fingerprints;
        public final Set<String> excludedRecordIds;

        public SourceRule(String key, List<String> hostAliases, List<String> adPaths,
                          List<double[]> fingerprints, Set<String> excludedRecordIds) {
            this.key = key == null ? "" : key.trim().toLowerCase(Locale.US);
            List<String> normalizedHosts = new ArrayList<>();
            if (hostAliases != null) {
                for (String alias : hostAliases) {
                    if (alias != null && alias.trim().length() > 0) {
                        normalizedHosts.add(alias.trim().toLowerCase(Locale.US));
                    }
                }
            }
            this.hostAliases = Collections.unmodifiableList(normalizedHosts);

            List<String> validPaths = new ArrayList<>();
            if (adPaths != null) {
                for (String path : adPaths) {
                    if (isValidAdPath(path)) validPaths.add(path);
                }
            }
            this.adPaths = Collections.unmodifiableList(validPaths);

            List<double[]> validFingerprints = new ArrayList<>();
            if (fingerprints != null) {
                for (double[] fp : fingerprints) {
                    if (isValidFingerprint(fp)) validFingerprints.add(Arrays.copyOf(fp, fp.length));
                }
            }
            this.fingerprints = Collections.unmodifiableList(validFingerprints);

            Set<String> excluded = new LinkedHashSet<>();
            if (excludedRecordIds != null) {
                for (String id : excludedRecordIds) {
                    if (id != null && id.trim().length() > 0) excluded.add(id.trim());
                }
            }
            this.excludedRecordIds = Collections.unmodifiableSet(excluded);
        }

        public boolean matchesSource(String sourceKey, String url) {
            String normalizedKey = sourceKey == null ? "" : sourceKey.trim().toLowerCase(Locale.US);
            if (key.length() > 0 && normalizedKey.length() > 0) {
                if (normalizedKey.equals(key) || normalizedKey.contains(key)) return true;
            }
            if (normalizedKey.length() > 0) {
                for (String alias : hostAliases) {
                    if (normalizedKey.contains(alias)) return true;
                }
            }
            if (url != null && url.length() > 0) {
                String lowerUrl = url.toLowerCase(Locale.US);
                for (String alias : hostAliases) {
                    if (lowerUrl.contains(alias)) return true;
                }
            }
            return false;
        }
    }

    private final double maxDropRatio;
    private final double maxContiguousDropSeconds;
    private final double foreignBlockMaxSeconds;
    private final double fingerprintTolerance;
    private final List<SourceRule> rules;

    private static volatile M3u8AdRuleSet activeRules = createDefault();

    public M3u8AdRuleSet(double maxDropRatio, double maxContiguousDropSeconds,
                         double foreignBlockMaxSeconds, double fingerprintTolerance,
                         List<SourceRule> rules) {
        this.maxDropRatio = clamp(maxDropRatio, 0.01d, 0.50d);
        this.maxContiguousDropSeconds = Math.max(5.0d, maxContiguousDropSeconds);
        this.foreignBlockMaxSeconds = Math.max(5.0d, foreignBlockMaxSeconds);
        this.fingerprintTolerance = clamp(fingerprintTolerance, 0.005d, 0.25d);
        this.rules = rules == null ? Collections.<SourceRule>emptyList()
                : Collections.unmodifiableList(new ArrayList<>(rules));
    }

    public static M3u8AdRuleSet getActive() {
        return activeRules;
    }

    public static void setActive(M3u8AdRuleSet ruleSet) {
        if (ruleSet != null) activeRules = ruleSet;
    }

    public static void resetToDefault() {
        activeRules = createDefault();
    }

    public double maxDropRatio() { return maxDropRatio; }
    public double maxContiguousDropSeconds() { return maxContiguousDropSeconds; }
    public double foreignBlockMaxSeconds() { return foreignBlockMaxSeconds; }
    public double fingerprintTolerance() { return fingerprintTolerance; }
    public List<SourceRule> rules() { return rules; }

    public List<SourceRule> matchingRules(String sourceKey, String playlistUrl) {
        List<SourceRule> matched = new ArrayList<>();
        for (SourceRule rule : rules) {
            if (rule.matchesSource(sourceKey, playlistUrl)) {
                matched.add(rule);
            }
        }
        return matched;
    }

    /**
     * Checks whether a specific (sourceKey, vodId) entry is blacklisted due to hard-baked
     * burned-in video overlays that cannot be stripped at the HLS playlist layer.
     */
    public boolean isExcludedRecord(String sourceKey, String apiUrl, String vodId) {
        if (vodId == null || vodId.trim().length() == 0) return false;
        String trimmed = vodId.trim();
        for (SourceRule rule : matchingRules(sourceKey, apiUrl)) {
            if (rule.excludedRecordIds.contains(trimmed)) return true;
        }
        return false;
    }

    public static boolean isValidAdPath(String path) {
        return path != null && VALID_AD_PATH.matcher(path).matches();
    }

    public static boolean isValidFingerprint(double[] durations) {
        if (durations == null || durations.length < 4 || durations.length > 16) return false;
        for (double d : durations) {
            if (Double.isNaN(d) || Double.isInfinite(d) || d <= 0.0d || d > 60.0d) return false;
        }
        return true;
    }

    /**
     * Built-in empirically verified CMS ad rules.
     * Scoped to source keys & known CMS/CDN domain substrings rather than volatile single hosts.
     */
    public static M3u8AdRuleSet createDefault() {
        List<SourceRule> defaults = new ArrayList<>();

        defaults.add(new SourceRule(
                "bfzy",
                Arrays.asList("bfzy", "bfengbf", "baofeng"),
                Collections.singletonList("/video/adjump/"),
                Collections.<double[]>emptyList(),
                Collections.<String>emptySet()
        ));

        defaults.add(new SourceRule(
                "dyttzy",
                Arrays.asList("dyttzy", "dytt-music", "dytt"),
                Collections.<String>emptyList(),
                Arrays.asList(
                        new double[]{5.567d, 2.933d, 5.7d, 3.333d, 1.533d},
                        new double[]{6.667d, 2.133d, 3.233d, 3.733d}
                ),
                Collections.<String>emptySet()
        ));

        defaults.add(new SourceRule(
                "ffzy",
                Arrays.asList("ffzy", "ffzyread", "ffzyonline", "feifan"),
                Collections.<String>emptyList(),
                Arrays.asList(
                        new double[]{4.866667d, 3.333333d, 5.6d, 2.866667d, 2.966667d},
                        new double[]{6.033333d, 3.333333d, 5.766667d, 2.233333d}
                ),
                Collections.<String>emptySet()
        ));

        defaults.add(new SourceRule(
                "360zy",
                Arrays.asList("360zy", "360zyapi", "360zyzz", "cms_360", "guoluche"),
                Collections.<String>emptyList(),
                Collections.singletonList(
                        new double[]{5.0d, 5.0d, 5.0d, 2.567d}
                ),
                Collections.<String>emptySet()
        ));

        defaults.add(new SourceRule(
                "iqiyizy",
                Arrays.asList("iqiyizy", "iqiyizyapi", "ly166"),
                Collections.<String>emptyList(),
                Collections.singletonList(
                        new double[]{4.0d, 4.0d, 4.0d, 4.0d, 1.567d}
                ),
                Collections.<String>emptySet()
        ));

        defaults.add(new SourceRule(
                "hongniu",
                Arrays.asList("hongniu", "hnzy"),
                Collections.<String>emptyList(),
                Collections.<double[]>emptyList(),
                Collections.singleton("71759")
        ));

        return new M3u8AdRuleSet(
                DEFAULT_MAX_DROP_RATIO,
                DEFAULT_MAX_CONTIGUOUS_DROP_SECONDS,
                DEFAULT_FOREIGN_BLOCK_MAX_SECONDS,
                DEFAULT_FINGERPRINT_TOLERANCE,
                defaults
        );
    }

    /** Merges additional user/remote rules on top of the current rule set by key. */
    public M3u8AdRuleSet merge(List<SourceRule> extra) {
        if (extra == null || extra.isEmpty()) return this;
        Map<String, SourceRule> merged = new LinkedHashMap<>();
        for (SourceRule rule : rules) merged.put(rule.key, rule);
        for (SourceRule rule : extra) {
            if (rule != null && rule.key.length() > 0) merged.put(rule.key, rule);
        }
        return new M3u8AdRuleSet(maxDropRatio, maxContiguousDropSeconds,
                foreignBlockMaxSeconds, fingerprintTolerance, new ArrayList<>(merged.values()));
    }

    private static double clamp(double value, double min, double max) {
        if (Double.isNaN(value)) return min;
        return Math.max(min, Math.min(max, value));
    }
}
