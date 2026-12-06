package com.github.tvbox.osc.core.search;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Offline Pinyin-initials title search index powered by bundled search-titles.tsv
 * (format: primaryInitials \t optionalPolyphonicVariants \t ChineseTitle).
 *
 * Handles polyphonic characters via pipe-separated per-character options (e.g. "nr|r|w|z|d")
 * with zero Cartesian explosion and zero network calls.
 */
public final class PinyinInitialsIndex {
    private static final class Entry {
        final String primary;
        final String variants; // empty or pipe-separated char choices per character position
        final String title;

        Entry(String primary, String variants, String title) {
            this.primary = primary;
            this.variants = variants;
            this.title = title;
        }
    }

    private final List<Entry> entries;

    private PinyinInitialsIndex(List<Entry> entries) {
        this.entries = entries;
    }

    public static PinyinInitialsIndex load(InputStream stream) throws IOException {
        List<Entry> list = new ArrayList<>(4096);
        if (stream == null) return new PinyinInitialsIndex(list);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.length() == 0 || line.charAt(0) == '#') continue;
                int tab1 = line.indexOf('\t');
                if (tab1 <= 0) continue;
                int tab2 = line.indexOf('\t', tab1 + 1);
                if (tab2 < 0 || tab2 + 1 >= line.length()) continue;
                String primary = line.substring(0, tab1);
                String variants = line.substring(tab1 + 1, tab2);
                String title = line.substring(tab2 + 1).trim();
                if (title.length() > 0) {
                    list.add(new Entry(primary, variants, title));
                }
            }
        }
        return new PinyinInitialsIndex(list);
    }

    public int size() { return entries.size(); }

    /** Returns true if query is pure ASCII letters/digits/spaces suitable for Pinyin initials lookup. */
    public static boolean isAsciiInitialsQuery(String raw) {
        if (raw == null) return false;
        String q = raw.trim();
        if (q.length() == 0) return false;
        boolean hasAlnum = false;
        for (int i = 0; i < q.length(); i++) {
            char c = q.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                hasAlnum = true;
            } else if (c != ' ') {
                return false;
            }
        }
        return hasAlnum;
    }

    /**
     * Suggests matching Chinese titles ranked by: exact initials match -> prefix match -> substring match.
     */
    public List<String> suggest(String rawQuery, int limit) {
        if (limit <= 0 || !isAsciiInitialsQuery(rawQuery)) return new ArrayList<>();
        String query = compactAscii(rawQuery);
        if (query.length() == 0) return new ArrayList<>();

        List<String> exact = new ArrayList<>();
        List<String> prefix = new ArrayList<>();
        List<String> contains = new ArrayList<>();

        for (Entry e : entries) {
            if (e.primary.equals(query) || matchesVariantsExact(e.variants, query)) {
                exact.add(e.title);
            } else if (e.primary.startsWith(query) || matchesVariantsPrefix(e.variants, query)) {
                if (prefix.size() < limit * 2) prefix.add(e.title);
            } else if (query.length() >= 2 && (e.primary.contains(query) || matchesVariantsContains(e.variants, query))) {
                if (contains.size() < limit * 2) contains.add(e.title);
            }
            if (exact.size() >= limit) break;
        }

        Set<String> out = new LinkedHashSet<>();
        addUpTo(out, exact, limit);
        addUpTo(out, prefix, limit);
        addUpTo(out, contains, limit);
        return new ArrayList<>(out);
    }

    private static void addUpTo(Set<String> out, List<String> src, int limit) {
        for (String s : src) {
            if (out.size() >= limit) return;
            out.add(s);
        }
    }

    private static String compactAscii(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        String lower = raw.toLowerCase(Locale.US);
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.toString();
    }

    private static boolean matchesVariantsExact(String variants, String query) {
        if (variants == null || variants.length() == 0) return false;
        String[] slots = variants.split("\\|");
        if (slots.length != query.length()) return false;
        for (int i = 0; i < slots.length; i++) {
            if (slots[i].indexOf(query.charAt(i)) < 0) return false;
        }
        return true;
    }

    private static boolean matchesVariantsPrefix(String variants, String query) {
        if (variants == null || variants.length() == 0) return false;
        String[] slots = variants.split("\\|");
        if (slots.length < query.length()) return false;
        for (int i = 0; i < query.length(); i++) {
            if (slots[i].indexOf(query.charAt(i)) < 0) return false;
        }
        return true;
    }

    private static boolean matchesVariantsContains(String variants, String query) {
        if (variants == null || variants.length() == 0) return false;
        String[] slots = variants.split("\\|");
        int maxStart = slots.length - query.length();
        if (maxStart < 0) return false;
        for (int start = 0; start <= maxStart; start++) {
            boolean ok = true;
            for (int i = 0; i < query.length(); i++) {
                if (slots[start + i].indexOf(query.charAt(i)) < 0) {
                    ok = false;
                    break;
                }
            }
            if (ok) return true;
        }
        return false;
    }
}
