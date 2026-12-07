package com.github.tvbox.osc.core.search;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Chinese/multilingual VOD title normalization, living-room adult/trailer filtering,
 * and zero-network local keyword tokenization.
 */
public final class TitleNormalizer {
    private static final Pattern INVISIBLE = Pattern.compile("[\\u200B-\\u200F\\u202A-\\u202E\\uFEFF]");
    private static final Pattern SUFFIXES = Pattern.compile(
            "(?:\\s*[\\(\\（\\[]?\\s*(?:国语版?|粤语版?|英语版?|日语版?|韩语版?|台语版?|未删减版?|完整版|加长版|蓝光版?|高清版?|抢先版|中字|双语|HD|TC|TS|CAM|4K|1080P|720P)\\s*[\\)\\）\\]]?)+$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PUNCT_SPACE = Pattern.compile("[\\s\\p{Punct}：；，。！？、·—…“”‘’（）【】《》]+");
    private static final Pattern ADULT_SHELF = Pattern.compile(
            "(?:伦理|三级|情色|里番|福利|午夜|成人|色情|AV|女优|无码|有码|人妻|偷拍|自拍|国产传媒)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILER_HINT = Pattern.compile(
            "(?:预告片?|先导片?|花絮|特辑|彩蛋|幕后|解说版?|速看|\\bPV\\b|\\bCM\\b)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[\\s:：/\\-—_·•,，.。!！?？()（）\\[\\]【】《》]+");
    private static final Pattern PERSON_SPLIT = Pattern.compile("[,，/、;；\\s]+");
    private static final Pattern SEASON_PART = Pattern.compile("第([一二三四五六七八九十0-9]+)([季部辑期])");

    private TitleNormalizer() {}

    /** Normalizes a VOD title for deduplication and matching. */
    public static String normalize(String raw) {
        if (raw == null || raw.length() == 0) return "";
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        s = INVISIBLE.matcher(s).replaceAll("").trim();
        s = SUFFIXES.matcher(s).replaceAll("").trim();
        s = canonicalizeSeasonNumbers(s);
        s = PUNCT_SPACE.matcher(s).replaceAll("").toLowerCase(Locale.US);
        return s;
    }

    /**
     * Checks whether a candidate VOD entry is relevant to the user's search query.
     * Eliminates broken/noisy sources that ignore {@code wd} and return homepage/latest items
     * or loose plot-blurb matches while keeping exact/substring/multi-token title matches and
     * (optionally) actor/director matches.
     */
    public static boolean matchesSearchQuery(String query, String title, String actor, String director,
                                             boolean allowPersonMatch) {
        if (query == null || query.trim().length() == 0) return true;
        if (title == null || title.trim().length() == 0) return false;
        String normQuery = normalize(query);
        if (normQuery.length() == 0) return true;
        String normTitle = normalize(title);
        if (normTitle.length() == 0) return false;

        if (normTitle.contains(normQuery)) {
            return true;
        }

        // Multi-token title match (e.g. "绝命 毒师", "spider man", "权力的游戏 5")
        String cleanedQuery = INVISIBLE.matcher(Normalizer.normalize(query, Normalizer.Form.NFKC)).replaceAll("").trim();
        String[] rawTokens = TOKEN_SPLIT.split(cleanedQuery);
        List<String> tokens = new ArrayList<>();
        for (String t : rawTokens) {
            String nt = normalize(t);
            if (nt.length() > 0) tokens.add(nt);
        }
        if (tokens.size() >= 2) {
            boolean allInTitle = true;
            for (String token : tokens) {
                if (!normTitle.contains(token)) {
                    allInTitle = false;
                    break;
                }
            }
            if (allInTitle) return true;
        }

        // Actor / director match when enabled (e.g. searching "周星驰")
        if (allowPersonMatch && normQuery.length() >= 2) {
            if (matchesPersonField(normQuery, actor) || matchesPersonField(normQuery, director)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Computes relevance score for ranking search results.
     * Title exact (3.0) > title prefix (2.2) > title contains / multi-token (1.6) > person-only (0.6).
     */
    public static double titleRelevanceScore(String query, String title, String note,
                                             String actor, String director) {
        double relevance = 0.0d;
        String normQuery = normalize(query);
        String normTitle = normalize(title);
        if (normQuery.length() > 0 && normTitle.length() > 0) {
            if (normTitle.equals(normQuery)) {
                relevance = 3.0d;
            } else if (normTitle.startsWith(normQuery)) {
                relevance = 2.2d;
            } else if (normTitle.contains(normQuery)) {
                relevance = 1.6d;
            } else if (matchesSearchQuery(query, title, null, null, false)) {
                relevance = 1.4d;
            } else if (normQuery.length() >= 2
                    && (matchesPersonField(normQuery, actor) || matchesPersonField(normQuery, director))) {
                relevance = 0.6d;
            }
        }
        if (isTrailer(title, note)) {
            relevance -= 0.8d;
        }
        return relevance;
    }

    private static boolean matchesPersonField(String normQuery, String field) {
        if (field == null || field.length() == 0) return false;
        String cleaned = INVISIBLE.matcher(Normalizer.normalize(field, Normalizer.Form.NFKC)).replaceAll("").trim();
        if (cleaned.length() == 0) return false;
        String[] parts = PERSON_SPLIT.split(cleaned);
        for (String part : parts) {
            String normPart = PUNCT_SPACE.matcher(part.trim()).replaceAll("").toLowerCase(Locale.US);
            if (normPart.length() == 0) continue;
            if (normPart.equals(normQuery) || normPart.contains(normQuery)) {
                return true;
            }
        }
        return false;
    }

    private static String canonicalizeSeasonNumbers(String input) {
        Matcher m = SEASON_PART.matcher(input);
        if (!m.find()) return input;
        StringBuffer sb = new StringBuffer(input.length());
        m.reset();
        while (m.find()) {
            int num = parseSeasonNumber(m.group(1));
            if (num > 0) {
                m.appendReplacement(sb, "第" + num + m.group(2));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static int parseSeasonNumber(String token) {
        if (token == null || token.length() == 0) return -1;
        boolean allDigits = true;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c < '0' || c > '9') {
                allDigits = false;
                break;
            }
        }
        if (allDigits) {
            try {
                return Integer.parseInt(token);
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        int total = 0;
        int current = 0;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c == '十') {
                total += (current == 0 ? 1 : current) * 10;
                current = 0;
            } else {
                int d = chineseDigit(c);
                if (d < 0) return -1;
                current = d;
            }
        }
        return total + current;
    }

    private static int chineseDigit(char c) {
        switch (c) {
            case '一': return 1;
            case '二': return 2;
            case '三': return 3;
            case '四': return 4;
            case '五': return 5;
            case '六': return 6;
            case '七': return 7;
            case '八': return 8;
            case '九': return 9;
            default: return -1;
        }
    }

    /** Returns true if category or title indicates an adult shelf/work (living-room safety). */
    public static boolean isAdultContent(String typeName, String title) {
        if (typeName != null && ADULT_SHELF.matcher(typeName).find()) return true;
        if (title != null && ADULT_SHELF.matcher(title).find()) return true;
        return false;
    }

    /** Returns true if title or note looks like a trailer/teaser rather than the feature. */
    public static boolean isTrailer(String title, String note) {
        if (title != null && TRAILER_HINT.matcher(title).find()) return true;
        if (note != null && TRAILER_HINT.matcher(note).find()) return true;
        return false;
    }

    /**
     * Local zero-network fallback tokenizer replacing fragile third-party segmentation APIs.
     * Produces deduplicated search tokens (base title without season/subtitle, split chunks,
     * and the original query).
     */
    public static List<String> tokenizeLocal(String rawTitle) {
        Set<String> tokens = new LinkedHashSet<>();
        if (rawTitle == null) return new ArrayList<>();
        String cleaned = INVISIBLE.matcher(Normalizer.normalize(rawTitle, Normalizer.Form.NFKC)).replaceAll("").trim();
        if (cleaned.length() == 0) return new ArrayList<>();

        String strippedSuffix = SUFFIXES.matcher(cleaned).replaceAll("").trim();
        if (strippedSuffix.length() >= 2 && !strippedSuffix.equals(cleaned)) {
            tokens.add(strippedSuffix);
        }

        Matcher season = SEASON_PART.matcher(strippedSuffix);
        if (season.find()) {
            String base = strippedSuffix.substring(0, season.start()).trim();
            if (base.length() >= 2) tokens.add(base);
        }

        String[] parts = TOKEN_SPLIT.split(strippedSuffix);
        for (String part : parts) {
            String p = part.trim();
            if (p.length() >= 2) tokens.add(p);
        }

        if (strippedSuffix.length() >= 4 && tokens.size() <= 1) {
            tokens.add(strippedSuffix.substring(0, 2));
            tokens.add(strippedSuffix.substring(0, Math.min(4, strippedSuffix.length())));
        }

        tokens.add(cleaned);
        return new ArrayList<>(tokens);
    }
}
