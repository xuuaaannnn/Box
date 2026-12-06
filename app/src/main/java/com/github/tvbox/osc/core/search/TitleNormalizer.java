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
    private static final Pattern SEASON_PART = Pattern.compile("第[一二三四五六七八九十0-9]+[季部辑期]");

    private TitleNormalizer() {}

    /** Normalizes a VOD title for deduplication and matching. */
    public static String normalize(String raw) {
        if (raw == null || raw.length() == 0) return "";
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        s = INVISIBLE.matcher(s).replaceAll("").trim();
        s = SUFFIXES.matcher(s).replaceAll("").trim();
        s = PUNCT_SPACE.matcher(s).replaceAll("").toLowerCase(Locale.US);
        return s;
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
