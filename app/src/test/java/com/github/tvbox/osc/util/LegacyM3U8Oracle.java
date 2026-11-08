package com.github.tvbox.osc.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Frozen pre-C05 prefix/finalize algorithms, test-only; never used as a production fallback. */
final class LegacyM3U8Oracle {
    private static final String DISC = "#EXT-X-DISCONTINUITY";
    private static final String INF = "#EXTINF";
    private static final String END = "#EXT-X-ENDLIST";
    private static final String KEY = "#EXT-X-KEY";
    private static final String BYTE = "#EXT-X-BYTERANGE";
    private static final String PDT = "#EXT-X-PROGRAM-DATE-TIME";
    private static final String RM_SEG = "\u0001M3U8_REMOVED_SEGMENT";
    private static final String RM_DISC = "\u0001M3U8_REMOVED_DISCONTINUITY";
    private static final String RM_TAG = "\u0001M3U8_REMOVED_TAG";

    static final class Result {
        final String content;
        final String mode;
        final int adCount;
        Result(String content, String mode, int adCount) {
            this.content = content;
            this.mode = mode;
            this.adCount = adCount;
        }
    }

    static Result purify(String resolved) {
        return purify(resolved, "\n");
    }

    static Result purify(String resolved, String outputLineSplit) {
        String[] lines = resolved.split("\\n", -1);
        LinkedHashMap<String, Integer> buckets = new LinkedHashMap<>();
        for (String line : lines) {
            String prefix = prefix(line);
            if (prefix != null) increment(buckets, prefix);
        }
        if (buckets.size() <= 1) return null;
        boolean domain = false;
        if (maxPercent(buckets) < .8d) {
            buckets = new LinkedHashMap<>();
            for (String line : lines) {
                if (!segment(line)) continue;
                String value = domain(line);
                if (value == null) return null;
                increment(buckets, value);
            }
            if (buckets.size() <= 1 || maxPercent(buckets) < .8d) return null;
            domain = true;
        }
        for (int count : buckets.values()) if (count <= 15) {
            // At least one small bucket is required.
            String dominant = dominant(buckets);
            if (dominant.length() == 0) return null;
            int countRemoved = 0;
            for (int i = 0; i < lines.length; i++) {
                if (!segment(lines[i])) continue;
                String bucket = domain ? domain(lines[i]) : prefix(lines[i]);
                if (bucket == null) continue;
                Integer bucketCount = buckets.get(bucket);
                if (bucket.equals(dominant) || (bucketCount != null && bucketCount > 15)) continue;
                if (!opening(lines, i, buckets, dominant, domain)) continue;
                markRemoved(lines, i);
                countRemoved++;
            }
            if (countRemoved == 0) return null;
            String content = finalizeContent(join(lines, "\n"), outputLineSplit);
            return content == null ? new Result(null, "invalid", countRemoved)
                    : new Result(content, domain ? "domain" : "prefix", countRemoved);
        }
        return null;
    }

    static String finalizeContent(String content, String split) {
        if (content == null || content.length() == 0) return null;
        String[] raw = content.replace("\r\n", "\n").replace('\r', '\n').split("\\n", -1);
        orphanKeys(raw);
        orphanDisc(raw);
        supersededKeys(raw);
        List<String> lines = new ArrayList<>();
        for (String line : raw) if (line.length() != 0 && !removed(line)) lines.add(line);
        return valid(lines) ? join(lines.toArray(new String[0]), split) : null;
    }

    private static void orphanKeys(String[] lines) {
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].startsWith(KEY) || removed(lines[i])) continue;
            for (int j = i + 1; j < lines.length; j++) {
                String next = lines[j];
                if (next.length() == 0 || next.equals(RM_TAG)) continue;
                if (next.equals(RM_SEG)) {
                    lines[i] = RM_TAG;
                    break;
                }
                if (next.equals(RM_DISC) || next.equals(DISC) || next.startsWith(INF)
                        || segment(next) || next.startsWith(KEY) || next.equals(END)) break;
            }
        }
    }

    private static void supersededKeys(String[] lines) {
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].startsWith(KEY) || removed(lines[i])) continue;
            for (int j = i + 1; j < lines.length; j++) {
                String next = lines[j];
                if (next.length() == 0 || removed(next) || next.equals(DISC)) continue;
                if (next.startsWith(KEY) || next.equals(END)) {
                    lines[i] = RM_TAG;
                    break;
                }
                if (next.startsWith(INF) || segment(next)) break;
            }
        }
    }

    private static void orphanDisc(String[] lines) {
        for (int i = lines.length - 1; i >= 0; i--) {
            if (!lines[i].equals(DISC)) continue;
            String next = null;
            for (int j = i + 1; j < lines.length; j++) {
                if (lines[j].length() != 0 && !removed(lines[j])) {
                    next = lines[j];
                    break;
                }
            }
            if (next == null || next.equals(DISC) || next.equals(END)) lines[i] = RM_DISC;
        }
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].equals(DISC)) continue;
            boolean before = false;
            for (int j = i - 1; j >= 0; j--) if (segment(lines[j])) {
                before = true;
                break;
            }
            if (!before) lines[i] = RM_DISC;
        }
    }

    private static boolean valid(List<String> lines) {
        if (lines.isEmpty() || !lines.get(0).startsWith("#EXTM3U")) return false;
        int segments = 0;
        boolean pending = false;
        boolean ended = false;
        for (String line : lines) {
            if (line.length() == 0 || removed(line)) return false;
            if (line.equals(END)) {
                if (pending) return false;
                ended = true;
            } else if (line.startsWith(INF)) {
                if (pending || ended) return false;
                pending = true;
            } else if (line.charAt(0) != '#') {
                if (ended || !pending) return false;
                pending = false;
                segments++;
            }
        }
        if (segments == 0 || pending) return false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.startsWith(KEY)) {
                boolean found = false;
                for (int j = i + 1; j < lines.size(); j++) {
                    String next = lines.get(j);
                    if (next.startsWith(KEY) || next.equals(END)) break;
                    if (next.charAt(0) != '#') {
                        found = true;
                        break;
                    }
                }
                if (!found) return false;
            }
            if (line.equals(DISC)) {
                boolean before = false;
                for (int j = i - 1; j >= 0; j--) if (segment(lines.get(j))) {
                    before = true;
                    break;
                }
                if (!before) return false;
                String next = i + 1 < lines.size() ? lines.get(i + 1) : null;
                if (next == null || next.equals(DISC) || next.equals(END)) return false;
                boolean after = false;
                for (int j = i + 1; j < lines.size(); j++) {
                    String value = lines.get(j);
                    if (value.equals(END)) break;
                    if (value.charAt(0) != '#') {
                        after = true;
                        break;
                    }
                }
                if (!after) return false;
            }
        }
        return true;
    }

    private static boolean opening(String[] lines, int index, Map<String, Integer> buckets,
                                   String dominant, boolean domain) {
        for (int i = index - 1; i >= 0; i--) {
            String line = lines[i];
            if (segment(line)) {
                String bucket = domain ? domain(line) : prefix(line);
                Integer count = bucket == null ? null : buckets.get(bucket);
                boolean candidate = bucket != null && !bucket.equals(dominant) && count != null && count <= 15;
                if (!candidate) break;
            } else if (line.equals(DISC)) return true;
            else if (line.equals(END)) break;
        }
        return false;
    }

    private static void markRemoved(String[] lines, int index) {
        lines[index] = RM_SEG;
        for (int i = index - 1; i >= 0; i--) {
            String line = lines[i];
            if (line.startsWith(INF)) {
                lines[i] = RM_SEG;
                return;
            }
            if (line.startsWith(BYTE) || line.startsWith(PDT)) {
                lines[i] = RM_SEG;
                continue;
            }
            if (line.length() == 0 || removed(line)) continue;
            if (line.startsWith("#")) {
                if (line.startsWith(KEY) || line.equals(DISC) || line.startsWith("#EXT-X-MAP")) return;
                lines[i] = RM_TAG;
                continue;
            }
            return;
        }
    }

    private static String prefix(String line) {
        if (!segment(line)) return null;
        int dot = line.lastIndexOf('.');
        if (dot <= 4) return null;
        int end = dot - 4;
        return end <= 0 ? null : line.substring(0, end);
    }

    private static String domain(String line) {
        if (!segment(line)) return null;
        int scheme = line.indexOf("://");
        if (scheme <= 0 || !(line.startsWith("http://") || line.startsWith("https://"))) return null;
        int path = line.indexOf('/', scheme + 3);
        return path < 0 ? line : line.substring(0, path);
    }

    private static String dominant(Map<String, Integer> buckets) {
        int max = 0;
        String result = "";
        for (Map.Entry<String, Integer> entry : buckets.entrySet()) {
            if (entry.getValue() > max) {
                max = entry.getValue();
                result = entry.getKey();
            }
        }
        return result;
    }

    private static double maxPercent(Map<String, Integer> buckets) {
        int max = 0;
        int total = 0;
        for (int value : buckets.values()) {
            max = Math.max(max, value);
            total += value;
        }
        return total == 0 ? 0 : max * 1.0d / total;
    }

    private static void increment(Map<String, Integer> buckets, String key) {
        Integer old = buckets.get(key);
        buckets.put(key, old == null ? 1 : old + 1);
    }

    private static boolean segment(String line) {
        return line != null && line.length() > 0 && line.charAt(0) != '#' && !removed(line);
    }

    private static boolean removed(String line) {
        return line != null && (line.equals(RM_SEG) || line.equals(RM_DISC) || line.equals(RM_TAG));
    }

    private static String join(String[] lines, String split) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) result.append(split);
            result.append(lines[i]);
        }
        return result.toString();
    }
}
