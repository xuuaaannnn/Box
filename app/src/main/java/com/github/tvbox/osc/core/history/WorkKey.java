package com.github.tvbox.osc.core.history;

import com.github.tvbox.osc.core.search.TitleNormalizer;

import java.util.regex.Pattern;

/**
 * Canonical cross-site identity for a TV show or movie.
 *
 * Anchors watch history, favorites, cross-route progress lookup, and per-work source health
 * telemetry to a single logical work rather than a site-specific (sourceKey, vodId) pair.
 */
public final class WorkKey {
    private static final Pattern TRAILING_YEAR = Pattern.compile("(?:19|20)\\d{2}$");
    private static final Pattern TRAILING_SEASON = Pattern.compile(
            "(?:\\s*[\\(\\（\\[]?\\s*(?:第[一二三四五六七八九十百0-9]+[季部辑期]|Season\\s*\\d+|S0?\\d{1,2})\\s*[\\)\\）\\]]?)+$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern QUALITY_SUFFIX = Pattern.compile(
            "(?:\\s*[\\(\\（\\[]?\\s*(?:国语版?|粤语版?|英语版?|日语版?|韩语版?|台语版?|未删减版?|完整版|加长版|蓝光版?|高清版?|抢先版|中字|双语|HD|TC|TS|CAM|4K|1080P|720P)\\s*[\\)\\）\\]]?)+$",
            Pattern.CASE_INSENSITIVE);

    private WorkKey() {}

    public static String of(String title, String fallbackSourceKey, String fallbackVodId) {
        String cleaned = cleanTitle(title);
        String norm = TitleNormalizer.normalize(cleaned);
        if (norm.length() > 4 && TRAILING_YEAR.matcher(norm).find()) {
            norm = norm.substring(0, norm.length() - 4);
        }
        if (!norm.isEmpty()) {
            return "w:" + norm;
        }
        String src = fallbackSourceKey == null ? "" : fallbackSourceKey.trim();
        String id = fallbackVodId == null ? "" : fallbackVodId.trim();
        return "s:" + src + ":" + id;
    }

    public static String cleanTitle(String rawTitle) {
        if (rawTitle == null) return "";
        String trimmed = rawTitle.trim();
        if (trimmed.isEmpty()) return "";
        String stripped = QUALITY_SUFFIX.matcher(trimmed).replaceAll("").trim();
        return stripped.isEmpty() ? trimmed : stripped;
    }

    /**
     * Produces a site-friendly base search query by stripping trailing season/part markers
     * (e.g. "绝命毒师 第一季" -> "绝命毒师") so cross-site route probing hits SearchResultCache
     * and matches sites using different season formatting, while results are still filtered
     * strictly against the exact {@link #of(String, String, String)} work key.
     */
    public static String baseSearchQuery(String rawTitle) {
        String cleaned = cleanTitle(rawTitle);
        if (cleaned.isEmpty()) return "";
        String base = TRAILING_SEASON.matcher(cleaned).replaceAll("").trim();
        return base.length() >= 2 ? base : cleaned;
    }
}
